/* Nova boot: the whole update protocol on RAM "flash", with real signatures. */
#include <zephyr/ztest.h>
#include <string.h>

#include "monocypher.h"
#include "novaboot.h"

#define SLOT_SIZE (88 * 1024)
#define PAGE 2048

static uint8_t slot[SLOT_SIZE];
static uint8_t certpage[PAGE];
static uint8_t state[3 * PAGE];
static int writes;

static int erase_slot(void *c, uint32_t off, uint32_t len)
{
	if (off % PAGE || len % PAGE || off + len > SLOT_SIZE) {
		return -1;
	}
	memset(slot + off, 0xFF, len);
	return 0;
}
static int write_slot(void *c, uint32_t off, const uint8_t *d, uint32_t len)
{
	writes++;
	if (off % 8 || len % 8 || off + len > SLOT_SIZE) {
		return -1;
	}
	for (uint32_t i = 0; i < len; i++) {
		if (slot[off + i] != 0xFF) {
			return -2; /* flash can't be written twice without an erase */
		}
		slot[off + i] = d[i];
	}
	return 0;
}
static int erase_cert(void *c) { memset(certpage, 0xFF, PAGE); return 0; }
static int write_cert(void *c, const uint8_t *d, uint32_t len) { memcpy(certpage, d, len); return 0; }
static int state_ops_left = -1; /* simulate power loss: state page erases and writes fail from here on */

static bool power_lost(void)
{
	if (state_ops_left == 0) {
		return true;
	}
	if (state_ops_left > 0) {
		state_ops_left--;
	}
	return false;
}

static int erase_state(void *c, uint32_t page)
{
	if (power_lost()) {
		return -5;
	}
	memset(state + page * PAGE, 0xFF, PAGE);
	return 0;
}
static int write_state(void *c, uint32_t off, const uint8_t *d, uint32_t len)
{
	if (power_lost()) {
		return -5;
	}
	for (uint32_t i = 0; i < len; i++) {
		if (state[off + i] != 0xFF) {
			return -2;
		}
		state[off + i] = d[i];
	}
	return 0;
}

static const struct nb_flash fl = {
	.slot = slot, .slot_size = SLOT_SIZE, .cert = certpage, .page = PAGE, .align = 8,
	.erase_slot = erase_slot, .write_slot = write_slot, .erase_cert = erase_cert, .write_cert = write_cert,
	.state = state, .erase_state = erase_state, .write_state = write_state,
};

static uint8_t root_sk[64], root_pk[32], dev_sk[64], dev_pk[32], lease_sk[64], lease_pk[32];
static const uint8_t uid[12] = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12};
static const uint8_t other_uid[12] = {9};
static uint8_t code[20003]; /* odd size: not a multiple of the write unit */

static void keys(void)
{
	uint8_t seed[32];

	memset(seed, 0x11, sizeof(seed));
	crypto_eddsa_key_pair(root_sk, root_pk, seed);
	memset(seed, 0x22, sizeof(seed));
	crypto_eddsa_key_pair(dev_sk, dev_pk, seed);
	memset(seed, 0x33, sizeof(seed));
	crypto_eddsa_key_pair(lease_sk, lease_pk, seed);
	for (size_t i = 0; i < sizeof(code); i++) {
		code[i] = (uint8_t)(i * 7 + 3);
	}
}

/* header + signature, as the signing tool makes them */
static void make_area(uint8_t area[128], uint8_t target, uint8_t signer, uint32_t serial, const uint8_t *sk)
{
	struct nb_header h = {.target = target, .signer = signer, .version = 0x00020001, .size = sizeof(code),
			      .cert_serial = serial};
	uint8_t d[64];

	strcpy(h.name, "test");
	nb_header_write(&h, area);
	nb_digest(area, code, sizeof(code), d);
	crypto_eddsa_sign(area + 64, sk, d, sizeof(d));
}

static uint16_t cert_lease;

static void make_cert(uint8_t out[NB_CERT_LEN], const uint8_t *for_uid, const uint8_t *signer_sk, uint32_t serial)
{
	struct nb_cert c = {.magic = NB_CERT_MAGIC, .version = 1, .targets = 1u << NB_T_SUPERVISOR, .serial = serial,
			    .lease = cert_lease};

	memcpy(c.uid, for_uid, 12);
	memcpy(c.dev_key, dev_pk, 32);
	strcpy(c.holder, "Test Developer");
	nb_cert_write(&c, out);
	crypto_eddsa_sign(out + NB_CERT_BODY, signer_sk, out, NB_CERT_BODY);
}

static int send(struct nb_session *s, uint8_t type, const uint8_t *p, size_t len, uint32_t *next)
{
	uint8_t r[16];
	size_t n = nb_session_handle(s, type, p, len, r, sizeof(r));

	zassert_equal(n, 6);
	zassert_equal(r[0], type);
	if (next) {
		*next = r[2] | (r[3] << 8) | (r[4] << 16) | ((uint32_t)r[5] << 24);
	}
	return r[1];
}

/* the full upload: BEGIN, DATA in chunks of `chunk`, END */
static int upload(struct nb_session *s, const uint8_t area[128], size_t chunk, int tamper_at)
{
	uint8_t msg[4 + NB_CHUNK];
	int e = send(s, NB_BL_BEGIN, area, 128, NULL);

	if (e) {
		return e;
	}
	for (uint32_t off = 0; off < sizeof(code); off += chunk) {
		uint32_t n = MIN(chunk, sizeof(code) - off), next;

		msg[0] = off; msg[1] = off >> 8; msg[2] = off >> 16; msg[3] = off >> 24;
		memcpy(msg + 4, code + off, n);
		if (tamper_at >= 0 && (uint32_t)tamper_at >= off && (uint32_t)tamper_at < off + n) {
			msg[4 + tamper_at - off] ^= 1;
		}
		e = send(s, NB_BL_DATA, msg, 4 + n, &next);
		zassert_equal(e, 0, "data at %u: %d", off, e);
		zassert_equal(next, off + n);
	}
	return send(s, NB_BL_END, NULL, 0, NULL);
}

static struct nb_session s;

static void *setup(void)
{
	keys();
	return NULL;
}

static void before(void *f)
{
	memset(slot, 0xFF, sizeof(slot));
	memset(certpage, 0xFF, sizeof(certpage));
	memset(state, 0xFF, sizeof(state));
	cert_lease = 0;
	state_ops_left = -1;
	nb_session_init(&s, &fl, NB_T_SUPERVISOR, root_pk, lease_pk, uid);
}

ZTEST(novaboot, test_root_image)
{
	uint8_t area[128], hello[40];

	make_area(area, NB_T_SUPERVISOR, NB_SIGNER_ROOT, 0, root_sk);
	zassert_equal(upload(&s, area, 250, -1), NB_OK);
	zassert_mem_equal(slot + NB_HDR_AREA, code, sizeof(code));
	zassert_equal(send(&s, NB_BL_RUN, NULL, 0, NULL), NB_OK);
	zassert_true(s.run_req);
	zassert_equal(nb_hello(&s, hello, sizeof(hello)), 35);
	zassert_equal(hello[23], NB_SIGNER_ROOT);
	zassert_equal(hello[34], NB_OK);
	zassert_equal(hello[14], 1);
	zassert_equal(hello[19] | (hello[20] << 8) | (hello[21] << 16), 0x020001);
	zassert_mem_equal(&hello[2], uid, 12);
}

ZTEST(novaboot, test_tampered_image_is_refused_and_erased)
{
	uint8_t area[128];

	make_area(area, NB_T_SUPERVISOR, NB_SIGNER_ROOT, 0, root_sk);
	zassert_equal(upload(&s, area, 256, 12345), NB_E_SIG);
	zassert_equal(slot[0], 0xFF, "header must be erased");
	zassert_equal(send(&s, NB_BL_RUN, NULL, 0, NULL), NB_E_MAGIC);
	zassert_false(s.run_req);
}

ZTEST(novaboot, test_wrong_target_and_wrong_key)
{
	uint8_t area[128];

	make_area(area, NB_T_CARD, NB_SIGNER_ROOT, 0, root_sk);
	zassert_equal(send(&s, NB_BL_BEGIN, area, 128, NULL), NB_E_TARGET);
	/* claims to be the owner's, signed by someone else */
	make_area(area, NB_T_SUPERVISOR, NB_SIGNER_ROOT, 0, dev_sk);
	zassert_equal(upload(&s, area, 200, -1), NB_E_SIG);
}

ZTEST(novaboot, test_developer_needs_a_certificate)
{
	uint8_t area[128], cert[NB_CERT_LEN];

	make_area(area, NB_T_SUPERVISOR, NB_SIGNER_DEV, 7, dev_sk);
	zassert_equal(upload(&s, area, 256, -1), NB_E_NO_CERT);

	/* a certificate the developer signed for themselves is refused */
	make_cert(cert, uid, dev_sk, 7);
	zassert_equal(send(&s, NB_BL_CERT_SET, cert, sizeof(cert), NULL), NB_E_CERT);
	/* one the owner issued for another box is refused */
	make_cert(cert, other_uid, root_sk, 7);
	zassert_equal(send(&s, NB_BL_CERT_SET, cert, sizeof(cert), NULL), NB_E_CERT_DEVICE);
	/* the right one unlocks this box */
	make_cert(cert, uid, root_sk, 7);
	zassert_equal(send(&s, NB_BL_CERT_SET, cert, sizeof(cert), NULL), NB_OK);
	zassert_equal(upload(&s, area, 256, -1), NB_OK);
	zassert_equal(send(&s, NB_BL_RUN, NULL, 0, NULL), NB_OK);

	/* signed under a different certificate serial: refused */
	make_area(area, NB_T_SUPERVISOR, NB_SIGNER_DEV, 8, dev_sk);
	zassert_equal(upload(&s, area, 256, -1), NB_E_CERT_SERIAL);

	/* locking again: developer images stop being accepted, owner images still work */
	make_area(area, NB_T_SUPERVISOR, NB_SIGNER_DEV, 7, dev_sk);
	zassert_equal(upload(&s, area, 256, -1), NB_OK);
	zassert_equal(send(&s, NB_BL_CERT_CLEAR, NULL, 0, NULL), NB_OK);
	zassert_equal(send(&s, NB_BL_RUN, NULL, 0, NULL), NB_E_NO_CERT);
	make_area(area, NB_T_SUPERVISOR, NB_SIGNER_ROOT, 0, root_sk);
	zassert_equal(upload(&s, area, 256, -1), NB_OK);
}

ZTEST(novaboot, test_order_and_repeats)
{
	uint8_t area[128], msg[4 + 16] = {0};
	uint32_t next;

	zassert_equal(send(&s, NB_BL_DATA, msg, sizeof(msg), NULL), NB_E_SEQUENCE); /* no BEGIN */
	make_area(area, NB_T_SUPERVISOR, NB_SIGNER_ROOT, 0, root_sk);
	zassert_equal(send(&s, NB_BL_BEGIN, area, 128, NULL), NB_OK);
	memcpy(msg + 4, code, 16);
	zassert_equal(send(&s, NB_BL_DATA, msg, sizeof(msg), &next), NB_OK);
	int w = writes;
	zassert_equal(send(&s, NB_BL_DATA, msg, sizeof(msg), &next), NB_OK); /* repeat: answered, not rewritten */
	zassert_equal(writes, w);
	zassert_equal(next, 16);
	msg[0] = 64; /* skipping ahead */
	zassert_equal(send(&s, NB_BL_DATA, msg, sizeof(msg), &next), NB_E_SEQUENCE);
	zassert_equal(send(&s, NB_BL_END, NULL, 0, NULL), NB_E_SEQUENCE); /* not all data yet */
}

static void make_token(uint8_t out[NB_TOKEN_LEN], uint8_t kind, uint32_t serial, uint32_t until, const uint8_t *sk,
		       const uint8_t *for_uid)
{
	struct nb_token t = {.magic = NB_TOKEN_MAGIC, .version = 1, .kind = kind, .serial = serial, .until = until};

	memcpy(t.uid, for_uid, 12);
	nb_token_write(&t, out);
	crypto_eddsa_sign(out + NB_TOKEN_BODY, sk, out, NB_TOKEN_BODY);
}

static void dev_box(void)
{
	uint8_t area[128], cert[NB_CERT_LEN];

	make_cert(cert, uid, root_sk, 7);
	zassert_equal(send(&s, NB_BL_CERT_SET, cert, sizeof(cert), NULL), NB_OK);
	make_area(area, NB_T_SUPERVISOR, NB_SIGNER_DEV, 7, dev_sk);
	zassert_equal(upload(&s, area, 256, -1), NB_OK);
}

ZTEST(novaboot, test_nrf9151_header_area)
{
	uint8_t area[128];

	/* the nRF9151's image keeps 0x200 bytes for the header (TF-M's vector table alignment) */
	nb_session_init(&s, &fl, NB_T_NRF, root_pk, lease_pk, uid);
	make_area(area, NB_T_NRF, NB_SIGNER_ROOT, 0, root_sk);
	zassert_equal(upload(&s, area, 256, -1), NB_OK);
	zassert_mem_equal(slot + 0x200, code, sizeof(code));
	zassert_equal(slot[0x100], 0xFF, "nothing written between 0x100 and 0x200");
	zassert_equal(nb_may_start(&s, false), NB_OK);
}

ZTEST(novaboot, test_lease_runs_out_until_renewed)
{
	uint8_t tok[NB_TOKEN_LEN];

	cert_lease = 3;
	dev_box();
	zassert_equal(nb_may_start(&s, false), NB_E_LEASE, "a leased certificate needs a renewal first");
	make_token(tok, NB_TOKEN_RENEW, 7, 3, lease_sk, uid);
	zassert_equal(send(&s, NB_BL_TOKEN, tok, sizeof(tok), NULL), NB_OK);
	for (int i = 0; i < 3; i++) {
		zassert_equal(nb_may_start(&s, true), NB_OK, "start %d", i);
	}
	zassert_equal(nb_dev_starts(&fl), 3);
	zassert_equal(nb_may_start(&s, true), NB_E_LEASE);
	/* replaying the old renewal does nothing; a newer one extends */
	zassert_equal(send(&s, NB_BL_TOKEN, tok, sizeof(tok), NULL), NB_OK);
	zassert_equal(nb_may_start(&s, false), NB_E_LEASE);
	make_token(tok, NB_TOKEN_RENEW, 7, 6, lease_sk, uid);
	zassert_equal(send(&s, NB_BL_TOKEN, tok, sizeof(tok), NULL), NB_OK);
	zassert_equal(nb_may_start(&s, true), NB_OK);
	/* a renewal signed by the developer, or for another box, is refused */
	make_token(tok, NB_TOKEN_RENEW, 7, 1000, dev_sk, uid);
	zassert_equal(send(&s, NB_BL_TOKEN, tok, sizeof(tok), NULL), NB_E_TOKEN);
	make_token(tok, NB_TOKEN_RENEW, 7, 1000, lease_sk, other_uid);
	zassert_equal(send(&s, NB_BL_TOKEN, tok, sizeof(tok), NULL), NB_E_TOKEN);
	zassert_equal(nb_lease_until(&s, 7), 6);
}

ZTEST(novaboot, test_revocation_is_permanent)
{
	uint8_t tok[NB_TOKEN_LEN], cert[NB_CERT_LEN], area[128];

	dev_box();
	zassert_equal(nb_may_start(&s, true), NB_OK); /* no lease on this certificate */
	make_token(tok, NB_TOKEN_REVOKE, 7, 0, lease_sk, uid);
	zassert_equal(send(&s, NB_BL_TOKEN, tok, sizeof(tok), NULL), NB_OK);
	zassert_not_equal(nb_may_start(&s, false), NB_OK, "the developer image must not start");
	zassert_equal(certpage[0], 0xFF, "certificate removed");
	/* putting the same certificate back is refused */
	make_cert(cert, uid, root_sk, 7);
	zassert_equal(send(&s, NB_BL_CERT_SET, cert, sizeof(cert), NULL), NB_E_REVOKED);
	/* owner firmware still installs and runs */
	make_area(area, NB_T_SUPERVISOR, NB_SIGNER_ROOT, 0, root_sk);
	zassert_equal(upload(&s, area, 256, -1), NB_OK);
	zassert_equal(nb_may_start(&s, true), NB_OK);
	zassert_equal(nb_dev_starts(&fl), 1, "owner firmware isn't counted");
}

ZTEST(novaboot, test_start_counter_carries_over_a_full_page)
{
	cert_lease = 1;
	dev_box();
	uint8_t tok[NB_TOKEN_LEN];

	make_token(tok, NB_TOKEN_RENEW, 7, 1000, lease_sk, uid);
	zassert_equal(send(&s, NB_BL_TOKEN, tok, sizeof(tok), NULL), NB_OK);
	for (int i = 0; i < 600; i++) {
		zassert_equal(nb_may_start(&s, true), NB_OK, "start %d", i);
	}
	zassert_equal(nb_dev_starts(&fl), 600);
}

ZTEST(novaboot, test_start_counter_survives_power_loss_while_renewed)
{
	uint8_t tok[NB_TOKEN_LEN];

	/* the renewal of a full counter page is: save the count, erase, base count, this start */
	for (int ops = 0; ops <= 4; ops++) {
		before(NULL);
		cert_lease = 1;
		dev_box();
		make_token(tok, NB_TOKEN_RENEW, 7, 1000, lease_sk, uid);
		zassert_equal(send(&s, NB_BL_TOKEN, tok, sizeof(tok), NULL), NB_OK);
		for (int i = 0; i < PAGE / 8 - 1; i++) {
			zassert_equal(nb_may_start(&s, true), NB_OK);
		}
		zassert_equal(nb_dev_starts(&fl), PAGE / 8 - 1);
		state_ops_left = ops;
		zassert_equal(nb_may_start(&s, true), ops < 4 ? NB_E_FLASH : NB_OK, "ops %d", ops);
		state_ops_left = -1;
		zassert_equal(nb_dev_starts(&fl), PAGE / 8 - 1 + (ops == 4), "nothing forgotten, ops %d", ops);
		/* and it goes on counting from there, also after the token page is erased for a renewal */
		zassert_equal(nb_may_start(&s, true), NB_OK);
		make_token(tok, NB_TOKEN_RENEW, 7, 2000, lease_sk, uid);
		zassert_equal(send(&s, NB_BL_TOKEN, tok, sizeof(tok), NULL), NB_OK);
		zassert_equal(nb_dev_starts(&fl), PAGE / 8 + (ops == 4), "ops %d", ops);
	}
}

ZTEST(novaboot, test_end_can_be_repeated)
{
	uint8_t area[128];
	uint32_t next;

	/* the reply to END got lost: the host asks again and gets the same answer */
	make_area(area, NB_T_SUPERVISOR, NB_SIGNER_ROOT, 0, root_sk);
	zassert_equal(upload(&s, area, 256, -1), NB_OK);
	zassert_equal(send(&s, NB_BL_END, NULL, 0, &next), NB_OK);
	zassert_equal(next, sizeof(code));
	zassert_equal(send(&s, NB_BL_RUN, NULL, 0, NULL), NB_OK);
	zassert_equal(upload(&s, area, 256, 100), NB_E_SIG);
	zassert_equal(send(&s, NB_BL_END, NULL, 0, NULL), NB_E_SIG);
	/* a new BEGIN forgets it */
	zassert_equal(send(&s, NB_BL_BEGIN, area, 128, NULL), NB_OK);
	zassert_equal(send(&s, NB_BL_END, NULL, 0, NULL), NB_E_SEQUENCE);
}

ZTEST(novaboot, test_interrupted_update_leaves_no_header)
{
	uint8_t area[128], msg[4 + 256] = {0};

	make_area(area, NB_T_SUPERVISOR, NB_SIGNER_ROOT, 0, root_sk);
	zassert_equal(send(&s, NB_BL_BEGIN, area, 128, NULL), NB_OK);
	memcpy(msg + 4, code, 256);
	zassert_equal(send(&s, NB_BL_DATA, msg, sizeof(msg), NULL), NB_OK);
	/* power lost here: the next start sees no image, and never reads the half-written code */
	zassert_equal(slot[0], 0xFF);
	nb_session_init(&s, &fl, NB_T_SUPERVISOR, root_pk, lease_pk, uid);
	zassert_equal(nb_may_start(&s, false), NB_E_MAGIC);
}

/* ---- staged updates (Nova Light over LTE) ---- */

#define STAGE_SIZE (40 * 1024)
static uint8_t stage[STAGE_SIZE];
static int stage_erases;
static int fail_write_at = -1; /* simulate power loss: the slot write at this offset fails */

static int erase_stage(void *c)
{
	stage_erases++;
	memset(stage, 0xFF, PAGE);
	return 0;
}

static int write_slot_failing(void *c, uint32_t off, const uint8_t *d, uint32_t len)
{
	if (fail_write_at >= 0 && (uint32_t)fail_write_at >= off && (uint32_t)fail_write_at < off + len) {
		return -5;
	}
	return write_slot(c, off, d, len);
}

static const struct nb_flash nrf_fl = {
	.slot = slot, .slot_size = SLOT_SIZE, .cert = certpage, .page = PAGE, .align = 8,
	.erase_slot = erase_slot, .write_slot = write_slot_failing, .erase_cert = erase_cert, .write_cert = write_cert,
	.state = state, .erase_state = erase_state, .write_state = write_state,
};

/* a signed nRF9151 image (header area 0x200) of the given version, laid out as a .nova file */
static void make_nova(uint8_t *out, uint32_t version, uint8_t target, uint8_t signer, const uint8_t *sk)
{
	struct nb_header h = {.target = target, .signer = signer, .version = version, .size = sizeof(code),
			      .cert_serial = signer == NB_SIGNER_DEV ? 7 : 0};
	uint8_t d[64];

	memset(out, 0xFF, 0x200 + sizeof(code));
	strcpy(h.name, "light");
	nb_header_write(&h, out);
	memcpy(out + 0x200, code, sizeof(code));
	nb_digest(out, code, sizeof(code), d);
	crypto_eddsa_sign(out + 64, sk, d, sizeof(d));
}

static int stage_install(void)
{
	static uint8_t buf[1024];

	return nb_stage_install(&nrf_fl, stage, STAGE_SIZE, NB_T_NRF, root_pk, uid, erase_stage, buf, sizeof(buf));
}

static void stage_before(void)
{
	memset(stage, 0xFF, sizeof(stage));
	stage_erases = 0;
	fail_write_at = -1;
}

ZTEST(novaboot, test_stage_nothing_staged)
{
	stage_before();
	zassert_equal(stage_install(), NB_STAGE_NONE);
	zassert_equal(stage_erases, 0);
	zassert_equal(slot[0], 0xFF, "slot untouched");
}

ZTEST(novaboot, test_stage_installs_a_newer_owner_image)
{
	stage_before();
	make_nova(slot, 0x00010000, NB_T_NRF, NB_SIGNER_ROOT, root_sk); /* installed: 0.1.0 */
	make_nova(stage, 0x00010001, NB_T_NRF, NB_SIGNER_ROOT, root_sk); /* staged: 0.1.1 */
	zassert_equal(stage_install(), NB_STAGE_INSTALLED);
	zassert_mem_equal(slot + 0x200, code, sizeof(code));
	zassert_equal(slot[8] | (slot[9] << 8), 0x0001, "the new version is installed");
	zassert_equal(stage[0], 0xFF, "staging cleared once the slot checked out");
	nb_session_init(&s, &nrf_fl, NB_T_NRF, root_pk, lease_pk, uid);
	zassert_equal(nb_may_start(&s, false), NB_OK);
	zassert_equal(stage_install(), NB_STAGE_NONE, "nothing left to do at the next start");
}

ZTEST(novaboot, test_stage_refuses_what_it_must)
{
	struct { uint32_t v; uint8_t target; uint8_t signer; const uint8_t *sk; bool tamper; } bad[] = {
		{0x00010001, NB_T_NRF, NB_SIGNER_ROOT, dev_sk, false},  /* not the owner's key */
		{0x00010001, NB_T_NRF, NB_SIGNER_DEV, dev_sk, false},   /* a developer image */
		{0x00010001, NB_T_SUPERVISOR, NB_SIGNER_ROOT, root_sk, false}, /* for another chip */
		{0x00010001, NB_T_NRF, NB_SIGNER_ROOT, root_sk, true},  /* damaged on the way */
		{0x00010000, NB_T_NRF, NB_SIGNER_ROOT, root_sk, false}, /* the same version */
		{0x0000ffff, NB_T_NRF, NB_SIGNER_ROOT, root_sk, false}, /* older */
	};

	for (size_t i = 0; i < ARRAY_SIZE(bad); i++) {
		stage_before();
		memset(slot, 0xFF, sizeof(slot));
		make_nova(slot, 0x00010000, NB_T_NRF, NB_SIGNER_ROOT, root_sk);
		make_nova(stage, bad[i].v, bad[i].target, bad[i].signer, bad[i].sk);
		if (bad[i].tamper) {
			stage[0x200 + 1000] ^= 1;
		}
		zassert_equal(stage_install(), NB_STAGE_REFUSED, "case %u", i);
		zassert_equal(stage[0], 0xFF, "case %u: refused images are cleared", i);
		zassert_equal(slot[8], 0x00, "case %u: the installed image is kept", i);
		zassert_mem_equal(slot + 0x200, code, sizeof(code));
	}
}

ZTEST(novaboot, test_stage_never_replaces_a_developer_build)
{
	stage_before();
	memset(slot, 0xFF, sizeof(slot));
	make_nova(slot, 0x00010000, NB_T_NRF, NB_SIGNER_DEV, dev_sk);
	make_nova(stage, 0x00020000, NB_T_NRF, NB_SIGNER_ROOT, root_sk);
	zassert_equal(stage_install(), NB_STAGE_REFUSED);
	zassert_equal(slot[6], NB_SIGNER_DEV, "the developer's build stays");
}

ZTEST(novaboot, test_stage_survives_power_loss)
{
	stage_before();
	memset(slot, 0xFF, sizeof(slot));
	make_nova(slot, 0x00010000, NB_T_NRF, NB_SIGNER_ROOT, root_sk);
	make_nova(stage, 0x00010001, NB_T_NRF, NB_SIGNER_ROOT, root_sk);
	fail_write_at = 0x200 + 9000; /* power lost half way through the copy */
	zassert_equal(stage_install(), NB_STAGE_FAILED);
	zassert_not_equal(stage[0], 0xFF, "the staged image is kept");
	nb_session_init(&s, &nrf_fl, NB_T_NRF, root_pk, lease_pk, uid);
	zassert_not_equal(nb_may_start(&s, false), NB_OK, "a half-copied slot never starts");
	fail_write_at = -1; /* the next start */
	zassert_equal(stage_install(), NB_STAGE_INSTALLED);
	nb_session_init(&s, &nrf_fl, NB_T_NRF, root_pk, lease_pk, uid); /* the bootloader starts its session after */
	zassert_equal(nb_may_start(&s, false), NB_OK);
	zassert_equal(stage[0], 0xFF);
}

ZTEST_SUITE(novaboot, NULL, setup, before, NULL, NULL);
