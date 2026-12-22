/* Nova Light dev TX commands (fw/lib/lighttx) and the dev TX parts of the check-in (fw/lib/lightci):
 * only the owner's key, only this board, only once, only fresh, only CAN channels 1-3, never more than
 * 200 frames or 10 s; and the send plan stops and closes the channel on any error.
 * Runs under twister (native_sim) and on a PC (run_host.py). */
#include <zephyr/ztest.h>
#include <stdio.h>
#include <string.h>

#include "light_ci.h"
#include "ltx.h"
#include "novacmd.h"

static const uint8_t UID[12] = {0x7e, 0x57, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1};
static const uint32_t NOW = 1795000000u;
static uint8_t seed[32], pub[32], other_seed[32];
static bool keys_ready;

static void keys(void)
{
	if (!keys_ready) {
		memset(seed, 0x42, 32);
		memset(other_seed, 0x43, 32);
		nc_ed25519_public(pub, seed);
		keys_ready = true;
	}
}

static void put16(uint8_t *p, uint16_t v)
{
	p[0] = (uint8_t)v;
	p[1] = (uint8_t)(v >> 8);
}

static void put32(uint8_t *p, uint32_t v)
{
	for (int i = 0; i < 4; i++) {
		p[i] = (uint8_t)(v >> (8 * i));
	}
}

struct rec_in {
	uint8_t ch, flags, len;
	uint32_t id;
	uint16_t repeat, period;
};

struct blob {
	uint8_t b[LTX_MAX_BLOB + 64];
	size_t len;
};

/* Writes the header and records (no signature). Returns the body length. */
static size_t body(uint8_t *b, uint8_t kind, uint8_t preset, uint32_t counter, uint32_t issued, uint32_t expires,
		   const struct rec_in *r, uint8_t nrec, const uint8_t *for_uid)
{
	size_t off = LTX_HDR;

	memset(b, 0, LTX_HDR);
	put32(b, LTX_MAGIC);
	b[4] = LTX_VER;
	b[5] = kind;
	b[6] = preset;
	b[7] = nrec;
	memcpy(b + 8, for_uid, 12);
	put32(b + 20, counter);
	put32(b + 24, issued);
	put32(b + 28, expires);
	for (uint8_t i = 0; i < nrec; i++) {
		b[off] = r[i].ch;
		b[off + 1] = r[i].flags;
		b[off + 2] = r[i].len;
		b[off + 3] = 0;
		put32(b + off + 4, r[i].id);
		put16(b + off + 8, r[i].repeat);
		put16(b + off + 10, r[i].period);
		for (uint8_t k = 0; k < r[i].len; k++) {
			b[off + 12 + k] = (uint8_t)(0x10 + k);
		}
		off += 12u + r[i].len;
	}
	put16(b + 32, (uint16_t)off);
	return off;
}

static void sign(struct blob *x, size_t body_len, const uint8_t *with_seed)
{
	uint8_t msg[LTX_PREFIX_LEN + LTX_MAX_BODY + 64];

	memcpy(msg, LTX_PREFIX, LTX_PREFIX_LEN);
	memcpy(msg + LTX_PREFIX_LEN, x->b, body_len);
	nc_ed25519_sign(x->b + body_len, with_seed, msg, LTX_PREFIX_LEN + body_len);
	x->len = body_len + 64u;
}

static void make(struct blob *x, uint8_t kind, uint8_t preset, uint32_t counter, const struct rec_in *r, uint8_t nrec)
{
	keys();
	sign(x, body(x->b, kind, preset, counter, NOW, NOW + 300u, r, nrec, UID), seed);
}

static int verify(const struct blob *x, uint32_t last, struct ltx_cmd *c)
{
	return ltx_verify(x->b, x->len, pub, UID, NOW, last, c);
}

static const struct rec_in R1 = {.ch = 1, .flags = 0, .len = 8, .id = 0x123, .repeat = 3, .period = 100};

ZTEST(lighttx, test_valid_raw)
{
	struct blob x;
	struct ltx_cmd c;

	make(&x, LTX_RAW, 0, 5, &R1, 1);
	zassert_equal(x.len, 40u + 12u + 8u + 64u);
	zassert_equal(verify(&x, 4, &c), LTX_OK);
	zassert_equal(c.kind, LTX_RAW);
	zassert_equal(c.counter, 5u);
	zassert_equal(c.nrec, 1);
	zassert_equal(c.rec[0].ch, 1);
	zassert_equal(c.rec[0].id, 0x123u);
	zassert_equal(c.rec[0].repeat, 3);
	zassert_equal(c.rec[0].period_ms, 100);
	zassert_equal(c.rec[0].data[0], 0x10);
	zassert_equal(c.rec[0].data[7], 0x17);
	zassert_equal(ltx_peek_counter(x.b, x.len), 5u);
}

ZTEST(lighttx, test_rfc8032_vector)
{
	/* the board's verifier is plain RFC 8032 Ed25519 (section 7.1, test 1: empty message) */
	static const char *sk_hex = "9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60";
	static const char *pk_hex = "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a";
	static const char *sig_hex = "e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e065224901555fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b";
	uint8_t sk[32], pk[32], sig[64];

	zassert_true(ltx_parse_pubkey(sk_hex, sk));
	zassert_true(ltx_parse_pubkey(pk_hex, pk));
	for (int i = 0; i < 64; i++) {
		unsigned int v;

		sscanf(sig_hex + 2 * i, "%2x", &v);
		sig[i] = (uint8_t)v;
	}
	zassert_equal(nc_ed25519_check(sig, pk, (const uint8_t *)"", 0), 0);
	sig[0] ^= 1;
	zassert_true(nc_ed25519_check(sig, pk, (const uint8_t *)"", 0) != 0);
}

ZTEST(lighttx, test_server_vectors)
{
	/* The blobs the server's tests sign (Fisker-Ocean-Apps hardware/test/devtx.test.ts, Node / noble /
	 * the admin page's fallback): seed 01..20, uid 0102..0c, issued 1800000000, expires +300. The board
	 * must accept exactly these bytes, and refuse them with one bit changed. */
	static const char *pub_hex = "79b5562e8fe654f94078b112e8a98ba7901f853ae695bed7e0e3910bad049664";
	static const char *vec[3] = {
		/* kind 1 raw, counter 1: ch 1, std 0x123, classic, 00..77, repeat 3, period 100 */
		"4e565458010100010102030405060708090a0b0c0100000000d2496b2cd3496b3c0000000000000001000800230100"
		"0003006400001122334455667729ec232a5322f9884fe240df0c4d15c7a0d0c12fa26c91fa86741674f7f47bd61d70"
		"86a94199dad9c608bce13be6979231c7a03c67f6c80e94b42342b179b30d",
		/* kind 3 set unlock, counter 2: ch 3, ext 0x1abcde0, FD+BRS, 12 bytes */
		"4e565458010302010102030405060708090a0b0c0200000000d2496b2cd3496b40000000000000000307" "0c00e0cdab01"
		"01000000000102030405060708090a0bd3d90620f4abff8deff21a2f70ff0cbd2873f30d17f4f9c14082383e1a09ba"
		"7a7fdab5c8b8f6ca6ea5871d916c8da81b41be13f1b718904828388f749992e808",
		/* kind 2 run lock, counter 3 */
		"4e565458010201000102030405060708090a0b0c0300000000d2496b2cd3496b2800000000000000e253478c6e5185"
		"f31a2dbc8648b8fafb4a8200f331a2a056988a7d7d4a8faf56f5c34cbdebfa66f67255e68236c5d7dd28d66f9ca87c"
		"3a398cd42be9961c8c00",
	};
	static const uint8_t kinds[3] = {LTX_RAW, LTX_SET_PRESET, LTX_RUN_PRESET};
	uint8_t vpub[32], vseed[32], derived[32], vuid[12], b[LTX_MAX_BLOB];
	struct ltx_cmd c;

	for (int i = 0; i < 32; i++) {
		vseed[i] = (uint8_t)(i + 1);
	}
	for (int i = 0; i < 12; i++) {
		vuid[i] = (uint8_t)(i + 1);
	}
	zassert_true(ltx_parse_pubkey(pub_hex, vpub));
	nc_ed25519_public(derived, vseed);
	zassert_mem_equal(derived, vpub, 32);
	for (int k = 0; k < 3; k++) {
		const size_t n = strlen(vec[k]) / 2u;

		zassert_true(n <= sizeof(b));
		for (size_t i = 0; i < n; i++) {
			unsigned int v;

			sscanf(vec[k] + 2 * i, "%2x", &v);
			b[i] = (uint8_t)v;
		}
		zassert_equal(ltx_verify(b, n, vpub, vuid, 1800000100u, 0, &c), LTX_OK);
		zassert_equal(c.kind, kinds[k]);
		zassert_equal(c.counter, (uint32_t)(k + 1));
		if (k == 0) {
			zassert_equal(c.rec[0].ch, 1);
			zassert_equal(c.rec[0].id, 0x123u);
			zassert_equal(c.rec[0].len, 8);
			zassert_equal(c.rec[0].repeat, 3);
			zassert_equal(c.rec[0].period_ms, 100);
			zassert_equal(c.rec[0].data[7], 0x77);
		} else if (k == 1) {
			zassert_equal(c.preset, LTX_PRESET_UNLOCK);
			zassert_equal(c.rec[0].ch, 3);
			zassert_equal(c.rec[0].flags, LTX_F_EXT | LTX_F_FD | LTX_F_BRS);
			zassert_equal(c.rec[0].id, 0x1abcde0u);
			zassert_equal(c.rec[0].len, 12);
		} else {
			zassert_equal(c.preset, LTX_PRESET_LOCK);
			zassert_equal(c.nrec, 0);
		}
		b[21] ^= 1;
		zassert_equal(ltx_verify(b, n, vpub, vuid, 1800000100u, 0, &c), LTX_E_SIG);
	}
}

ZTEST(lighttx, test_signature)
{
	struct blob x;
	struct ltx_cmd c;
	uint8_t other_pub[32];

	make(&x, LTX_RAW, 0, 5, &R1, 1);
	x.b[45] ^= 1; /* a data byte */
	zassert_equal(verify(&x, 0, &c), LTX_E_SIG);
	make(&x, LTX_RAW, 0, 5, &R1, 1);
	x.b[x.len - 1] ^= 0x80; /* the signature */
	zassert_equal(verify(&x, 0, &c), LTX_E_SIG);
	/* signed by another key */
	sign(&x, body(x.b, LTX_RAW, 0, 5, NOW, NOW + 300u, &R1, 1, UID), other_seed);
	zassert_equal(verify(&x, 0, &c), LTX_E_SIG);
	/* the other key's own public key does accept it: the check really is per key */
	nc_ed25519_public(other_pub, other_seed);
	zassert_equal(ltx_verify(x.b, x.len, other_pub, UID, NOW, 0, &c), LTX_OK);
	/* signed without the domain prefix (e.g. a novacmd-style signature over the body alone) */
	make(&x, LTX_RAW, 0, 5, &R1, 1);
	nc_ed25519_sign(x.b + x.len - 64, seed, x.b, x.len - 64);
	zassert_equal(verify(&x, 0, &c), LTX_E_SIG);
}

ZTEST(lighttx, test_framing)
{
	struct blob x;
	struct ltx_cmd c;
	size_t n;

	make(&x, LTX_RAW, 0, 5, &R1, 1);
	zassert_equal(ltx_verify(x.b, 0, pub, UID, NOW, 0, &c), LTX_E_FORMAT);
	zassert_equal(ltx_verify(x.b, 103, pub, UID, NOW, 0, &c), LTX_E_FORMAT);
	zassert_equal(ltx_verify(x.b, x.len - 1, pub, UID, NOW, 0, &c), LTX_E_FORMAT); /* body_len mismatch */
	zassert_equal(ltx_verify(x.b, LTX_MAX_BLOB + 1, pub, UID, NOW, 0, &c), LTX_E_FORMAT);
	x.b[0] ^= 1;
	zassert_equal(verify(&x, 0, &c), LTX_E_FORMAT);
	make(&x, LTX_RAW, 0, 5, &R1, 1);
	x.b[4] = 2; /* version */
	zassert_equal(verify(&x, 0, &c), LTX_E_FORMAT);
	/* the reserved header bytes must be zero (signed, so this is the owner's mistake, not a forgery) */
	keys();
	n = body(x.b, LTX_RAW, 0, 5, NOW, NOW + 300u, &R1, 1, UID);
	x.b[36] = 1;
	sign(&x, n, seed);
	zassert_equal(verify(&x, 0, &c), LTX_E_FORMAT);
	/* a record whose length runs past the body, and trailing bytes after the last record */
	n = body(x.b, LTX_RAW, 0, 5, NOW, NOW + 300u, &R1, 1, UID);
	x.b[42] = 9; /* len 9 > the 8 bytes present */
	sign(&x, n, seed);
	zassert_equal(verify(&x, 0, &c), LTX_E_FORMAT);
	n = body(x.b, LTX_RAW, 0, 5, NOW, NOW + 300u, &R1, 1, UID);
	x.b[n] = 0;
	put16(x.b + 32, (uint16_t)(n + 4));
	sign(&x, n + 4, seed);
	zassert_equal(verify(&x, 0, &c), LTX_E_FORMAT);
	n = body(x.b, LTX_RAW, 0, 5, NOW, NOW + 300u, &R1, 1, UID);
	x.b[43] = 1; /* the record's reserved byte */
	sign(&x, n, seed);
	zassert_equal(verify(&x, 0, &c), LTX_E_FORMAT);
}

ZTEST(lighttx, test_uid_counter_clock)
{
	struct blob x;
	struct ltx_cmd c;
	uint8_t other[12];

	memcpy(other, UID, 12);
	other[11] ^= 1;
	keys();
	sign(&x, body(x.b, LTX_RAW, 0, 5, NOW, NOW + 300u, &R1, 1, other), seed);
	zassert_equal(verify(&x, 0, &c), LTX_E_UID);
	make(&x, LTX_RAW, 0, 5, &R1, 1);
	zassert_equal(verify(&x, 5, &c), LTX_E_STALE);
	zassert_equal(verify(&x, 6, &c), LTX_E_STALE);
	zassert_equal(verify(&x, 4, &c), LTX_OK);
	/* clock */
	zassert_equal(ltx_verify(x.b, x.len, pub, UID, 0, 0, &c), LTX_E_CLOCK);          /* unknown */
	zassert_equal(ltx_verify(x.b, x.len, pub, UID, NOW + 301u, 0, &c), LTX_E_CLOCK); /* expired */
	zassert_equal(ltx_verify(x.b, x.len, pub, UID, NOW + 300u, 0, &c), LTX_OK);      /* last second */
	zassert_equal(ltx_verify(x.b, x.len, pub, UID, NOW - 60u, 0, &c), LTX_OK);       /* board 60 s behind */
	zassert_equal(ltx_verify(x.b, x.len, pub, UID, NOW - 61u, 0, &c), LTX_E_CLOCK);  /* from the future */
	sign(&x, body(x.b, LTX_RAW, 0, 5, NOW, NOW + 3601u, &R1, 1, UID), seed);
	zassert_equal(verify(&x, 0, &c), LTX_E_CLOCK); /* valid for too long */
	sign(&x, body(x.b, LTX_RAW, 0, 5, NOW, NOW + 3600u, &R1, 1, UID), seed);
	zassert_equal(verify(&x, 0, &c), LTX_OK);
	sign(&x, body(x.b, LTX_RAW, 0, 5, NOW, NOW - 1u, &R1, 1, UID), seed);
	zassert_equal(verify(&x, 0, &c), LTX_E_CLOCK); /* expires before issued */
}

ZTEST(lighttx, test_kinds)
{
	struct blob x;
	struct ltx_cmd c;

	make(&x, LTX_RAW, LTX_PRESET_LOCK, 5, &R1, 1);
	zassert_equal(verify(&x, 0, &c), LTX_E_FORMAT);
	make(&x, LTX_RAW, 0, 5, &R1, 0);
	zassert_equal(verify(&x, 0, &c), LTX_E_FORMAT);
	make(&x, LTX_RUN_PRESET, LTX_PRESET_UNLOCK, 5, NULL, 0);
	zassert_equal(verify(&x, 0, &c), LTX_OK);
	zassert_equal(c.preset, LTX_PRESET_UNLOCK);
	make(&x, LTX_RUN_PRESET, LTX_PRESET_UNLOCK, 5, &R1, 1);
	zassert_equal(verify(&x, 0, &c), LTX_E_FORMAT);
	make(&x, LTX_RUN_PRESET, 3, 5, NULL, 0);
	zassert_equal(verify(&x, 0, &c), LTX_E_FORMAT);
	make(&x, LTX_SET_PRESET, LTX_PRESET_LOCK, 5, &R1, 1);
	zassert_equal(verify(&x, 0, &c), LTX_OK);
	make(&x, LTX_SET_PRESET, 0, 5, &R1, 1);
	zassert_equal(verify(&x, 0, &c), LTX_E_FORMAT);
	make(&x, LTX_SET_PRESET, LTX_PRESET_LOCK, 5, NULL, 0);
	zassert_equal(verify(&x, 0, &c), LTX_E_FORMAT);
	make(&x, 4, 0, 5, &R1, 1);
	zassert_equal(verify(&x, 0, &c), LTX_E_FORMAT);
	make(&x, 0, 0, 5, &R1, 1);
	zassert_equal(verify(&x, 0, &c), LTX_E_FORMAT);
}

ZTEST(lighttx, test_channels)
{
	struct blob x;
	struct ltx_cmd c;
	struct rec_in r[2] = {R1, R1};

	for (uint8_t ch = 0; ch <= 5; ch++) {
		r[1].ch = ch;
		make(&x, LTX_RAW, 0, 5, r, 2);
		zassert_equal(verify(&x, 0, &c), (ch >= 1 && ch <= 3) ? LTX_OK : LTX_E_CHANNEL);
		make(&x, LTX_SET_PRESET, LTX_PRESET_LOCK, 5, r, 2);
		zassert_equal(verify(&x, 0, &c), (ch >= 1 && ch <= 3) ? LTX_OK : LTX_E_CHANNEL);
	}
}

ZTEST(lighttx, test_lengths_and_ids)
{
	struct blob x;
	struct ltx_cmd c;
	struct rec_in r = R1;
	static const uint8_t fd_ok[] = {0, 1, 8, 12, 16, 20, 24, 32, 48, 64};
	static const uint8_t fd_bad[] = {9, 10, 11, 13, 33, 63};

	r.len = 9;
	make(&x, LTX_RAW, 0, 5, &r, 1);
	zassert_equal(verify(&x, 0, &c), LTX_E_FORMAT); /* classic > 8 */
	r.flags = LTX_F_FD;
	for (size_t i = 0; i < sizeof(fd_ok); i++) {
		r.len = fd_ok[i];
		make(&x, LTX_RAW, 0, 5, &r, 1);
		zassert_equal(verify(&x, 0, &c), LTX_OK);
	}
	for (size_t i = 0; i < sizeof(fd_bad); i++) {
		r.len = fd_bad[i];
		make(&x, LTX_RAW, 0, 5, &r, 1);
		zassert_equal(verify(&x, 0, &c), LTX_E_FORMAT);
	}
	r.len = 8;
	r.flags = LTX_F_BRS; /* BRS without FD */
	make(&x, LTX_RAW, 0, 5, &r, 1);
	zassert_equal(verify(&x, 0, &c), LTX_E_FORMAT);
	r.flags = LTX_F_FD | LTX_F_BRS;
	make(&x, LTX_RAW, 0, 5, &r, 1);
	zassert_equal(verify(&x, 0, &c), LTX_OK);
	r.flags = 0x08; /* unknown flag */
	make(&x, LTX_RAW, 0, 5, &r, 1);
	zassert_equal(verify(&x, 0, &c), LTX_E_FORMAT);
	r.flags = 0;
	r.id = 0x6FF;
	make(&x, LTX_RAW, 0, 5, &r, 1);
	zassert_equal(verify(&x, 0, &c), LTX_OK);
	r.id = 0x800;
	make(&x, LTX_RAW, 0, 5, &r, 1);
	zassert_equal(verify(&x, 0, &c), LTX_E_FORMAT);
	r.flags = LTX_F_EXT;
	make(&x, LTX_RAW, 0, 5, &r, 1);
	zassert_equal(verify(&x, 0, &c), LTX_OK);
	r.id = 0x1FFFFFFF;
	make(&x, LTX_RAW, 0, 5, &r, 1);
	zassert_equal(verify(&x, 0, &c), LTX_OK);
	r.id = 0x20000000;
	make(&x, LTX_RAW, 0, 5, &r, 1);
	zassert_equal(verify(&x, 0, &c), LTX_E_FORMAT);
}

/* Diagnostic requests (UDS / OBD) can clear codes, reset an ECU or start its programming mode: refused in
 * a raw command, in a preset to store and in a stored preset. */
ZTEST(lighttx, test_diagnostic_ids_refused)
{
	struct blob x;
	struct ltx_cmd c;
	struct rec_in r = R1;
	static const uint32_t std_bad[] = {0x700, 0x7DF, 0x7E0, 0x7FF};
	static const uint32_t ext_bad[] = {0x18DA0000, 0x18DAF110, 0x18DB33F1, 0x18DBFFFF};
	static const uint32_t ext_ok[] = {0x7DF, 0x18D9FFFF, 0x18DC0000, 0x1ABCDE0};

	r.flags = 0;
	for (size_t i = 0; i < sizeof(std_bad) / sizeof(std_bad[0]); i++) {
		r.id = std_bad[i];
		make(&x, LTX_RAW, 0, 5, &r, 1);
		zassert_equal(verify(&x, 0, &c), LTX_E_FORMAT);
	}
	r.flags = LTX_F_EXT;
	for (size_t i = 0; i < sizeof(ext_bad) / sizeof(ext_bad[0]); i++) {
		r.id = ext_bad[i];
		make(&x, LTX_SET_PRESET, LTX_PRESET_LOCK, 5, &r, 1);
		zassert_equal(verify(&x, 0, &c), LTX_E_FORMAT);
	}
	for (size_t i = 0; i < sizeof(ext_ok) / sizeof(ext_ok[0]); i++) {
		r.id = ext_ok[i];
		make(&x, LTX_RAW, 0, 5, &r, 1);
		zassert_equal(verify(&x, 0, &c), LTX_OK);
	}
	/* a preset stored by an older build: refused when it runs */
	c.rec[0].id = 0x7E0;
	c.rec[0].flags = 0;
	zassert_equal(ltx_check_recs(c.rec, c.nrec), LTX_E_FORMAT);
}

ZTEST(lighttx, test_caps)
{
	struct blob x;
	struct ltx_cmd c;
	struct rec_in r[8];

	for (int i = 0; i < 8; i++) {
		r[i] = R1;
		r[i].period = 0;
	}
	r[0].repeat = 200;
	make(&x, LTX_RAW, 0, 5, r, 1);
	zassert_equal(verify(&x, 0, &c), LTX_OK);
	r[0].repeat = 201;
	make(&x, LTX_RAW, 0, 5, r, 1);
	zassert_equal(verify(&x, 0, &c), LTX_E_CAP);
	r[0].repeat = 0;
	make(&x, LTX_RAW, 0, 5, r, 1);
	zassert_equal(verify(&x, 0, &c), LTX_E_CAP);
	r[0].repeat = 100; /* 100 + 101 frames: the whole command is refused, never truncated */
	r[1].repeat = 101;
	make(&x, LTX_RAW, 0, 5, r, 2);
	zassert_equal(verify(&x, 0, &c), LTX_E_CAP);
	make(&x, LTX_SET_PRESET, LTX_PRESET_LOCK, 5, r, 2);
	zassert_equal(verify(&x, 0, &c), LTX_E_CAP);
	r[1].repeat = 100;
	r[0].period = 50; /* 100 x 50 + 100 x 50 = 10000 ms: the limit */
	r[1].period = 50;
	make(&x, LTX_RAW, 0, 5, r, 2);
	zassert_equal(verify(&x, 0, &c), LTX_OK);
	r[1].period = 51;
	make(&x, LTX_RAW, 0, 5, r, 2);
	zassert_equal(verify(&x, 0, &c), LTX_E_CAP);
	r[0].repeat = 1;
	r[0].period = 10001;
	make(&x, LTX_RAW, 0, 5, r, 1);
	zassert_equal(verify(&x, 0, &c), LTX_E_CAP);
	/* the largest command: 8 FD records of 64 bytes = 712 bytes */
	for (int i = 0; i < 8; i++) {
		r[i] = (struct rec_in){.ch = (uint8_t)(1 + i % 3), .flags = LTX_F_FD | LTX_F_BRS, .len = 64, .id = 0x100u + (uint32_t)i,
				       .repeat = 25, .period = 0};
	}
	make(&x, LTX_RAW, 0, 5, r, 8);
	zassert_equal(x.len, (size_t)LTX_MAX_BLOB);
	zassert_equal(verify(&x, 0, &c), LTX_OK);
}

ZTEST(lighttx, test_presets)
{
	struct blob x;
	struct ltx_cmd c, run;
	uint8_t p[LTX_PRESET_MAX];
	struct rec_in r[2] = {R1, R1};
	size_t n;

	r[1].ch = 2;
	r[1].len = 2;
	make(&x, LTX_SET_PRESET, LTX_PRESET_UNLOCK, 9, r, 2);
	zassert_equal(verify(&x, 0, &c), LTX_OK);
	n = ltx_preset_encode(&c, p, sizeof(p));
	zassert_equal(n, 1u + 12u + 8u + 12u + 2u);
	zassert_equal(p[0], 2);
	memset(&run, 0, sizeof(run));
	zassert_equal(ltx_preset_decode(p, n, &run), LTX_OK);
	zassert_equal(run.nrec, 2);
	zassert_equal(run.rec[1].ch, 2);
	zassert_equal(run.rec[1].len, 2);
	zassert_equal(run.rec[0].id, 0x123u);
	zassert_equal(ltx_check_recs(run.rec, run.nrec), LTX_OK);
	zassert_equal(ltx_preset_decode(p, 0, &run), LTX_E_PRESET_EMPTY);
	p[0] = 0;
	zassert_equal(ltx_preset_decode(p, n, &run), LTX_E_PRESET_EMPTY);
	p[0] = 3; /* more records than stored */
	zassert_equal(ltx_preset_decode(p, n, &run), LTX_E_FORMAT);
	/* only SET_PRESET commands are stored */
	make(&x, LTX_RAW, 0, 5, r, 2);
	zassert_equal(verify(&x, 0, &c), LTX_OK);
	zassert_equal(ltx_preset_encode(&c, p, sizeof(p)), 0u);
}

ZTEST(lighttx, test_pubkey)
{
	uint8_t k[32];

	zassert_true(ltx_parse_pubkey("00112233445566778899aabbccddeeff00112233445566778899AABBCCDDEEFF", k));
	zassert_equal(k[0], 0x00);
	zassert_equal(k[5], 0x55);
	zassert_equal(k[31], 0xFF);
	zassert_false(ltx_parse_pubkey("", k));
	zassert_false(ltx_parse_pubkey("00112233445566778899aabbccddeeff00112233445566778899aabbccddeef", k));
	zassert_false(ltx_parse_pubkey("00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff0", k));
	zassert_false(ltx_parse_pubkey("g0112233445566778899aabbccddeeff00112233445566778899aabbccddeeff", k));
	zassert_false(ltx_parse_pubkey(NULL, k));
}

/* ---- the send plan, against a fake board ---- */

struct fake {
	uint32_t ms;
	int events[64][4]; /* op (1 begin, 2 send, 3 end, 4 sleep), ch/id, len, ms */
	int n;
	int fail_send_at;  /* this send (0-based) fails with fail_code */
	int fail_code;
	int sends;
	int open;          /* the open channel (0 = none) */
	int max_open;      /* channels open at the same time */
	uint32_t send_ms;  /* each send takes this long */
	int end_code;
	int bad;           /* calls out of order (checked by the tests: no zassert in non-void helpers) */
};

static void ev(struct fake *f, int op, int a, int b)
{
	if (f->n < 64) {
		f->events[f->n][0] = op;
		f->events[f->n][1] = a;
		f->events[f->n][2] = b;
		f->events[f->n][3] = (int)f->ms;
		f->n++;
	}
}

static int f_begin(void *ctx, uint8_t ch, struct ltx_result *res)
{
	struct fake *f = ctx;

	(void)res;
	f->bad += f->open != 0;
	f->open = ch;
	ev(f, 1, ch, 0);
	return LTX_OK;
}

static int f_send(void *ctx, const struct ltx_rec *r, struct ltx_result *res)
{
	struct fake *f = ctx;

	f->bad += f->open != r->ch; /* only ever on the open channel */
	ev(f, 2, (int)r->id, r->len);
	f->ms += f->send_ms;
	if (f->sends++ == f->fail_send_at) {
		if (f->fail_code == LTX_E_BUSOFF) {
			res->flags |= LTX_RF_BUSOFF;
			res->tec = 255;
		}
		return f->fail_code;
	}
	return LTX_OK;
}

static int f_end(void *ctx, uint8_t ch, struct ltx_result *res)
{
	struct fake *f = ctx;

	(void)res;
	f->bad += f->open != ch;
	f->open = 0;
	ev(f, 3, ch, 0);
	return f->end_code;
}

static void f_sleep(void *ctx, uint32_t ms)
{
	struct fake *f = ctx;

	ev(f, 4, (int)ms, 0);
	f->ms += ms;
}

static uint32_t f_now(void *ctx)
{
	return ((struct fake *)ctx)->ms;
}

static void fake_init(struct fake *f, struct ltx_ops *ops)
{
	memset(f, 0, sizeof(*f));
	f->fail_send_at = -1;
	*ops = (struct ltx_ops){f_begin, f_send, f_end, f_sleep, f_now, f};
}

static void cmd_of(struct ltx_cmd *c, const struct rec_in *r, uint8_t nrec)
{
	struct blob x;

	make(&x, LTX_RAW, 0, 7, r, nrec);
	zassert_equal(verify(&x, 0, c), LTX_OK);
}

ZTEST(lighttx, test_run_order)
{
	struct fake f;
	struct ltx_ops ops;
	struct ltx_cmd c;
	struct ltx_result res = {0};
	struct rec_in r[3] = {
		{.ch = 1, .flags = 0, .len = 8, .id = 0x10, .repeat = 2, .period = 100},
		{.ch = 1, .flags = LTX_F_FD, .len = 12, .id = 0x11, .repeat = 1, .period = 0},
		{.ch = 3, .flags = 0, .len = 1, .id = 0x30, .repeat = 3, .period = 20},
	};

	cmd_of(&c, r, 3);
	fake_init(&f, &ops);
	zassert_equal(ltx_run(&c, &ops, &res), LTX_OK);
	zassert_equal(res.code, LTX_OK);
	zassert_equal(res.sent, 6);
	zassert_equal(res.flags & LTX_RF_ABORTED, 0);
	/* begin ch1 (classic and FD records in the same window), 0x10, sleep 100, 0x10, 0x11, end ch1,
	 * begin ch3, 0x30, sleep 20, 0x30, sleep 20, 0x30, end ch3 */
	static const int want[][3] = {{1, 1, 0}, {2, 0x10, 8}, {4, 100, 0}, {2, 0x10, 8}, {2, 0x11, 12}, {3, 1, 0},
				      {1, 3, 0}, {2, 0x30, 1}, {4, 20, 0},  {2, 0x30, 1}, {4, 20, 0},   {2, 0x30, 1},
				      {3, 3, 0}};
	zassert_equal(f.n, (int)(sizeof(want) / sizeof(want[0])));
	for (int i = 0; i < f.n && i < (int)(sizeof(want) / sizeof(want[0])); i++) {
		zassert_equal(f.events[i][0], want[i][0]);
		zassert_equal(f.events[i][1], want[i][1]);
		zassert_equal(f.events[i][2], want[i][2]);
	}
	zassert_equal(f.open, 0);
	zassert_equal(f.bad, 0);
}

ZTEST(lighttx, test_run_abort)
{
	struct fake f;
	struct ltx_ops ops;
	struct ltx_cmd c;
	struct ltx_result res = {0};
	struct rec_in r[2] = {
		{.ch = 2, .flags = 0, .len = 8, .id = 0x20, .repeat = 5, .period = 10},
		{.ch = 1, .flags = 0, .len = 8, .id = 0x21, .repeat = 5, .period = 10},
	};

	/* bus-off on the 3rd frame: stop at once, close the channel, nothing on channel 1 */
	cmd_of(&c, r, 2);
	fake_init(&f, &ops);
	f.fail_send_at = 2;
	f.fail_code = LTX_E_BUSOFF;
	zassert_equal(ltx_run(&c, &ops, &res), LTX_E_BUSOFF);
	zassert_equal(res.code, LTX_E_BUSOFF);
	zassert_equal(res.sent, 2);
	zassert_true(res.flags & LTX_RF_ABORTED);
	zassert_true(res.flags & LTX_RF_BUSOFF);
	zassert_equal(res.tec, 255);
	zassert_equal(f.events[f.n - 1][0], 3); /* the last thing done: end */
	zassert_equal(f.open, 0);
	for (int i = 0; i < f.n; i++) {
		zassert_false(f.events[i][0] == 1 && f.events[i][1] == 1);
	}
	/* TEC high and timeout codes are passed through the same way */
	fake_init(&f, &ops);
	f.fail_send_at = 0;
	f.fail_code = LTX_E_TEC;
	memset(&res, 0, sizeof(res));
	zassert_equal(ltx_run(&c, &ops, &res), LTX_E_TEC);
	zassert_equal(res.sent, 0);
	zassert_equal(f.open, 0);
	fake_init(&f, &ops);
	f.fail_send_at = 7;
	f.fail_code = LTX_E_TIMEOUT;
	memset(&res, 0, sizeof(res));
	zassert_equal(ltx_run(&c, &ops, &res), LTX_E_TIMEOUT);
	zassert_equal(res.sent, 7);
	/* the channel can't be closed cleanly: a fault wins over the run's own code */
	fake_init(&f, &ops);
	f.fail_send_at = 1;
	f.fail_code = LTX_E_TEC;
	f.end_code = LTX_E_FAULT;
	memset(&res, 0, sizeof(res));
	zassert_equal(ltx_run(&c, &ops, &res), LTX_E_FAULT);
	/* ... and a clean run whose last close fails is a fault too */
	fake_init(&f, &ops);
	f.end_code = LTX_E_FAULT;
	memset(&res, 0, sizeof(res));
	zassert_equal(ltx_run(&c, &ops, &res), LTX_E_FAULT);
	zassert_true(res.flags & LTX_RF_ABORTED);
	zassert_equal(f.bad, 0);
}

ZTEST(lighttx, test_run_time_limit)
{
	struct fake f;
	struct ltx_ops ops;
	struct ltx_cmd c;
	struct ltx_result res = {0};
	struct rec_in r = {.ch = 1, .flags = 0, .len = 8, .id = 0x40, .repeat = 200, .period = 0};

	/* 200 frames with no period are within the caps, but slow sends (60 ms each) hit the hard 10 s limit */
	cmd_of(&c, &r, 1);
	fake_init(&f, &ops);
	f.send_ms = 60;
	zassert_equal(ltx_run(&c, &ops, &res), LTX_E_TIMEOUT);
	zassert_true(res.sent < 200);
	zassert_true(f.ms <= 10000u + 60u);
	zassert_true(res.flags & LTX_RF_ABORTED);
	zassert_equal(f.open, 0);
	/* a command over the caps is refused by ltx_run too (e.g. a damaged preset), without opening anything */
	c.rec[0].repeat = 201;
	fake_init(&f, &ops);
	memset(&res, 0, sizeof(res));
	zassert_equal(ltx_run(&c, &ops, &res), LTX_E_CAP);
	zassert_equal(f.n, 0);
	c.rec[0].repeat = 1;
	c.rec[0].ch = 4;
	zassert_equal(ltx_run(&c, &ops, &res), LTX_E_CHANNEL);
	zassert_equal(f.n, 0);
}

/* ---- check-in JSON (dev TX parts of lightci) ---- */

ZTEST(lighttx, test_ci_append)
{
	char b[512];
	const char *base = "{\"uid\":\"x\",\"kind\":\"light\"}";
	struct light_ci_tx t = {.last = 41, .lkb = 1234, .nres = 2};
	size_t n;

	t.res[0] = (struct light_ci_tx_res){.counter = 40, .code = 0, .sent = 3, .tec = 1, .rec = 2, .flags = 0};
	t.res[1] = (struct light_ci_tx_res){.counter = 41, .code = 8, .sent = 1, .tec = 255, .rec = 0, .flags = 5};
	strcpy(b, base);
	n = light_ci_tx_append(b, sizeof(b), strlen(b), &t);
	zassert_equal(n, strlen(b));
	zassert_equal(strcmp(b, "{\"uid\":\"x\",\"kind\":\"light\",\"txb\":1,\"tx\":{\"last\":41,\"lkb\":1234,"
				"\"res\":[[40,0,3,1,2,0],[41,8,1,255,0,5]]}}"),
		      0);
	/* no results */
	t.nres = 0;
	strcpy(b, base);
	n = light_ci_tx_append(b, sizeof(b), strlen(b), &t);
	zassert_not_null(strstr(b, "\"res\":[]}}"));
	/* doesn't fit: the body is left as it was */
	strcpy(b, base);
	n = light_ci_tx_append(b, strlen(base) + 10u, strlen(base), &t);
	zassert_equal(n, 0u);
	zassert_equal(strcmp(b, base), 0);
	/* not a body */
	strcpy(b, "{\"a\":1");
	zassert_equal(light_ci_tx_append(b, sizeof(b), strlen(b), &t), 0u);
}

ZTEST(lighttx, test_ci_parse)
{
	static char reply[2400];
	static struct light_ci_reply r;
	struct blob x;
	struct rec_in rr[8];
	char *p;

	strcpy(reply, "{\"ack\":12,\"t\":1795000000,\"tx\":{\"ack\":40,\"live\":1790,\"poll\":10,\"cmds\":[\"00a1FF\"]}}");
	zassert_true(light_ci_parse(reply, strlen(reply), &r));
	zassert_true(r.has_ack);
	zassert_equal(r.ack, 12u);
	zassert_true(r.has_tx);
	zassert_equal(r.tx_ack, 40u);
	zassert_equal(r.tx_live, 1790u);
	zassert_equal(r.tx_poll, 10u);
	zassert_equal(r.tx_cmd_len, 3u);
	zassert_equal(r.tx_cmd[0], 0x00);
	zassert_equal(r.tx_cmd[1], 0xA1);
	zassert_equal(r.tx_cmd[2], 0xFF);
	/* no tx object: nothing set */
	strcpy(reply, "{\"ack\":12}");
	zassert_true(light_ci_parse(reply, strlen(reply), &r));
	zassert_false(r.has_tx);
	zassert_equal(r.tx_cmd_len, 0u);
	/* empty command list, bad hex, odd length: no command */
	strcpy(reply, "{\"tx\":{\"ack\":0,\"live\":0,\"poll\":10,\"cmds\":[]}}");
	zassert_true(light_ci_parse(reply, strlen(reply), &r));
	zassert_true(r.has_tx);
	zassert_equal(r.tx_cmd_len, 0u);
	strcpy(reply, "{\"tx\":{\"cmds\":[\"0g\"]}}");
	zassert_true(light_ci_parse(reply, strlen(reply), &r));
	zassert_equal(r.tx_cmd_len, 0u);
	strcpy(reply, "{\"tx\":{\"cmds\":[\"abc\"]}}");
	zassert_true(light_ci_parse(reply, strlen(reply), &r));
	zassert_equal(r.tx_cmd_len, 0u);
	/* the largest command (712 bytes = 1424 hex) parses and verifies; one byte more is refused */
	for (int i = 0; i < 8; i++) {
		rr[i] = (struct rec_in){.ch = 1, .flags = LTX_F_FD, .len = 64, .id = 0x100u, .repeat = 1, .period = 0};
	}
	make(&x, LTX_RAW, 0, 77, rr, 8);
	p = reply + sprintf(reply, "{\"tx\":{\"ack\":1,\"live\":0,\"poll\":10,\"cmds\":[\"");
	for (size_t i = 0; i < x.len; i++) {
		p += sprintf(p, "%02x", x.b[i]);
	}
	strcpy(p, "\"]}}");
	zassert_true(light_ci_parse(reply, strlen(reply), &r));
	zassert_equal(r.tx_cmd_len, (size_t)LTX_MAX_BLOB);
	{
		struct ltx_cmd c;

		zassert_equal(ltx_verify(r.tx_cmd, r.tx_cmd_len, pub, UID, NOW, 0, &c), LTX_OK);
		zassert_equal(c.counter, 77u);
	}
	memmove(p + 2, p, strlen(p) + 1);
	p[0] = 'a';
	p[1] = 'b';
	zassert_true(light_ci_parse(reply, strlen(reply), &r));
	zassert_equal(r.tx_cmd_len, 0u);
}

ZTEST_SUITE(lighttx, NULL, NULL, NULL, NULL, NULL);
