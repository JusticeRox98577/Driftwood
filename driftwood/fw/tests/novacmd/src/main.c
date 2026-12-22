/* Remote commands: only a paired phone, only this car, only once, only fresh. */
#include <zephyr/ztest.h>
#include <stdio.h>
#include <string.h>

#include "monocypher.h"
#include "novacmd.h"

static uint8_t phone_sk[32], phone_pk[32], other_sk[32], other_pk[32];
static const uint8_t uid[12] = {1, 2, 3, 4, 5, 6, 7, 8};
static const uint32_t NOW = 1795000000u;
static struct nc_state st;

static void cmd(uint8_t out[NC_LEN], uint8_t action, uint32_t counter, uint32_t issued, uint32_t life,
		const uint8_t *sk, const uint8_t *for_uid, uint8_t slot)
{
	struct nc_cmd c = {.action = action, .counter = counter, .issued = issued, .expires = issued + life, .phone = slot};

	memcpy(c.uid, for_uid, 12);
	nc_write(&c, out);
	nc_ed25519_sign(out + NC_BODY, sk, out, NC_BODY);
}

static void *setup(void)
{
	uint8_t seed[32];

	memset(phone_sk, 0x44, 32);
	nc_ed25519_public(phone_pk, phone_sk);
	memset(other_sk, 0x55, 32);
	nc_ed25519_public(other_pk, other_sk);
	(void)seed;
	return NULL;
}

static void before(void *f)
{
	memset(&st, 0, sizeof(st));
	zassert_equal(nc_pair(&st, phone_pk), 0);
}

static void unhex(const char *h, uint8_t *out)
{
	for (size_t i = 0; h[2 * i]; i++) {
		unsigned int v;

		sscanf(&h[2 * i], "%2x", &v);
		out[i] = (uint8_t)v;
	}
}

ZTEST(novacmd, test_rfc8032)
{
	/* RFC 8032 section 7.1, tests 1 and 2 */
	uint8_t sk[32], pk[32], want_pk[32], sig[64], want[64], msg[1];

	unhex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60", sk);
	unhex("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a", want_pk);
	unhex("e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e065224901555fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b", want);
	nc_ed25519_public(pk, sk);
	zassert_mem_equal(pk, want_pk, 32);
	nc_ed25519_sign(sig, sk, msg, 0);
	zassert_mem_equal(sig, want, 64);
	zassert_equal(nc_ed25519_check(sig, pk, msg, 0), 0);

	unhex("4ccd089b28ff96da9db6c346ec114e0f5b8a319f35aba624da8cf6ed4fb8a6fb", sk);
	unhex("3d4017c3e843895a92b70aa74d1b7ebc9c982ccf2ec4968cc0cd55f12af4660c", want_pk);
	unhex("92a009a9f0d4cab8720e820b5f642540a2b27b5416503f8fb3762223ebdb69da085ac1e43e15996e458f3613d0f11d8c387b2eaeb4302aeeb00d291612bb0c00", want);
	msg[0] = 0x72;
	nc_ed25519_public(pk, sk);
	zassert_mem_equal(pk, want_pk, 32);
	nc_ed25519_sign(sig, sk, msg, 1);
	zassert_mem_equal(sig, want, 64);
	msg[0] ^= 1;
	zassert_not_equal(nc_ed25519_check(sig, pk, msg, 1), 0);
}

ZTEST(novacmd, test_good_command_once)
{
	uint8_t c[NC_LEN];
	struct nc_cmd out;

	cmd(c, NC_LOCK, 1, NOW - 10, 120, phone_sk, uid, 0);
	zassert_equal(nc_check(&st, c, sizeof(c), uid, NOW, &out), NC_OK);
	zassert_equal(out.action, NC_LOCK);
	zassert_equal(nc_check(&st, c, sizeof(c), uid, NOW, NULL), NC_E_REPLAY, "a replay is refused");
	cmd(c, NC_UNLOCK, 2, NOW, 60, phone_sk, uid, 0);
	zassert_equal(nc_check(&st, c, sizeof(c), uid, NOW, NULL), NC_OK);
}

ZTEST(novacmd, test_refusals)
{
	uint8_t c[NC_LEN];

	cmd(c, NC_UNLOCK, 5, NOW, 60, other_sk, uid, 0);
	zassert_equal(nc_check(&st, c, sizeof(c), uid, NOW, NULL), NC_E_SIG, "unpaired phone");
	cmd(c, NC_UNLOCK, 5, NOW, 60, other_sk, uid, 1);
	zassert_equal(nc_check(&st, c, sizeof(c), uid, NOW, NULL), NC_E_SIG, "empty slot");
	cmd(c, NC_UNLOCK, 5, NOW, 60, phone_sk, (const uint8_t[12]){9}, 0);
	zassert_equal(nc_check(&st, c, sizeof(c), uid, NOW, NULL), NC_E_DEVICE);
	cmd(c, 99, 5, NOW, 60, phone_sk, uid, 0);
	zassert_equal(nc_check(&st, c, sizeof(c), uid, NOW, NULL), NC_E_ACTION);
	cmd(c, NC_UNLOCK, 5, NOW - 400, 300, phone_sk, uid, 0);
	zassert_equal(nc_check(&st, c, sizeof(c), uid, NOW, NULL), NC_E_EXPIRED, "too old");
	cmd(c, NC_UNLOCK, 5, NOW + 600, 60, phone_sk, uid, 0);
	zassert_equal(nc_check(&st, c, sizeof(c), uid, NOW, NULL), NC_E_EXPIRED, "from the future");
	cmd(c, NC_UNLOCK, 5, NOW, 3600, phone_sk, uid, 0);
	zassert_equal(nc_check(&st, c, sizeof(c), uid, NOW, NULL), NC_E_EXPIRED, "valid for too long");
	cmd(c, NC_UNLOCK, 5, NOW, 60, phone_sk, uid, 0);
	zassert_equal(nc_check(&st, c, sizeof(c), uid, 0, NULL), NC_E_NO_TIME);
	c[30] ^= 1; /* tampered body */
	zassert_equal(nc_check(&st, c, sizeof(c), uid, NOW, NULL), NC_E_SIG);
	zassert_equal(st.last_counter, 0, "refused commands don't use up counters");
}

ZTEST(novacmd, test_pairing)
{
	zassert_equal(nc_pair(&st, phone_pk), 0, "same phone, same slot");
	zassert_equal(nc_pair(&st, other_pk), 1);
	uint8_t k[32];

	memset(k, 7, 32);
	zassert_equal(nc_pair(&st, k), 2);
	k[0] = 8;
	zassert_equal(nc_pair(&st, k), 3);
	k[0] = 9;
	zassert_equal(nc_pair(&st, k), -1, "four phones at most");
	nc_unpair_all(&st, NOW);
	zassert_equal(nc_pair(&st, k), 0);
}

ZTEST(novacmd, test_counter_cannot_be_used_up)
{
	const uint32_t phone_now = (NOW - NC_COUNTER_T0) * 4u; /* as the phone apps count */
	uint8_t c[NC_LEN];

	/* one phone sends a counter from far in the future: refused, the others still work */
	cmd(c, NC_LOCK, 0xFFFFFFFFu, NOW, 60, phone_sk, uid, 0);
	zassert_equal(nc_check(&st, c, sizeof(c), uid, NOW, NULL), NC_E_EXPIRED);
	zassert_equal(st.last_counter, 0);
	cmd(c, NC_LOCK, phone_now, NOW, 60, phone_sk, uid, 0);
	zassert_equal(nc_check(&st, c, sizeof(c), uid, NOW, NULL), NC_OK);
	/* a phone whose clock is a minute ahead, then one counting on from there */
	cmd(c, NC_LOCK, phone_now + 240u, NOW + 60, 60, phone_sk, uid, 0);
	zassert_equal(nc_check(&st, c, sizeof(c), uid, NOW, NULL), NC_OK);
	cmd(c, NC_LOCK, phone_now + 241u, NOW, 60, phone_sk, uid, 0);
	zassert_equal(nc_check(&st, c, sizeof(c), uid, NOW, NULL), NC_OK);

	/* a counter already spoilt (older firmware): counting on works, and unpairing brings it down */
	st.last_counter = 4000000000u;
	cmd(c, NC_LOCK, 4000000001u, NOW, 60, phone_sk, uid, 0);
	zassert_equal(nc_check(&st, c, sizeof(c), uid, NOW, NULL), NC_OK);
	st.last_counter = 0xFFFFFFFFu;
	nc_unpair_all(&st, 0);
	zassert_equal(st.last_counter, 0xFFFFFFFFu, "no network time: unknown, left alone");
	nc_unpair_all(&st, NOW);
	zassert_true(st.last_counter > phone_now + 240u, "commands already used stay used");
	zassert_true(st.last_counter < 0xFFFFFF00u);
	zassert_equal(nc_pair(&st, phone_pk), 0);
	cmd(c, NC_LOCK, st.last_counter + 1u, NOW, 60, phone_sk, uid, 0);
	zassert_equal(nc_check(&st, c, sizeof(c), uid, NOW, NULL), NC_OK);
	/* an ordinary counter isn't touched */
	st.last_counter = 77;
	nc_unpair_all(&st, NOW);
	zassert_equal(st.last_counter, 77);
}

ZTEST_SUITE(novacmd, NULL, setup, before, NULL, NULL);
