/* Remote commands. See include/novacmd.h. */
#include "novacmd.h"

#include <string.h>

#include "monocypher.h"
#include "sha512.h"

static uint32_t get32(const uint8_t *p)
{
	return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}

static void put32(uint8_t *p, uint32_t v)
{
	p[0] = (uint8_t)v;
	p[1] = (uint8_t)(v >> 8);
	p[2] = (uint8_t)(v >> 16);
	p[3] = (uint8_t)(v >> 24);
}

/* ---- standard Ed25519 on Monocypher's arithmetic ---- */

static void h_ram(uint8_t out[32], const uint8_t r[32], const uint8_t a[32], const uint8_t *m, size_t len)
{
	struct sha512 c;
	uint8_t h[64];

	sha512_init(&c);
	sha512_update(&c, r, 32);
	sha512_update(&c, a, 32);
	sha512_update(&c, m, len);
	sha512_final(&c, h);
	crypto_eddsa_reduce(out, h);
}

int nc_ed25519_check(const uint8_t sig[64], const uint8_t pub[32], const uint8_t *msg, size_t len)
{
	uint8_t h[32];

	h_ram(h, sig, pub, msg, len);
	return crypto_eddsa_check_equation(sig, pub, h);
}

static void expand(uint8_t a[32], uint8_t prefix[32], const uint8_t seed[32])
{
	struct sha512 c;
	uint8_t h[64];

	sha512_init(&c);
	sha512_update(&c, seed, 32);
	sha512_final(&c, h);
	h[0] &= 248;
	h[31] &= 127;
	h[31] |= 64;
	memcpy(a, h, 32);
	memcpy(prefix, h + 32, 32);
}

void nc_ed25519_public(uint8_t pub[32], const uint8_t seed[32])
{
	uint8_t a[32], prefix[32];

	expand(a, prefix, seed);
	crypto_eddsa_scalarbase(pub, a);
}

void nc_ed25519_sign(uint8_t sig[64], const uint8_t seed[32], const uint8_t *msg, size_t len)
{
	uint8_t a[32], prefix[32], pub[32], r[32], k[32], h[64];
	struct sha512 c;

	expand(a, prefix, seed);
	crypto_eddsa_scalarbase(pub, a);
	sha512_init(&c);
	sha512_update(&c, prefix, 32);
	sha512_update(&c, msg, len);
	sha512_final(&c, h);
	crypto_eddsa_reduce(r, h);
	crypto_eddsa_scalarbase(sig, r); /* R */
	h_ram(k, sig, pub, msg, len);
	crypto_eddsa_mul_add(sig + 32, k, a, r); /* S = k a + r */
}

const char *nc_err_text(int e)
{
	static const char *const t[] = {"ok", "not a command", "for another car", "unknown action",
					"not signed by a paired phone", "already used", "expired or not yet valid",
					"no network time yet", "counter not saved"};
	return (e >= 0 && e < (int)(sizeof(t) / sizeof(t[0]))) ? t[e] : "?";
}

bool nc_parse(const uint8_t *p, size_t len, struct nc_cmd *out)
{
	if (len != NC_LEN || get32(p) != NC_MAGIC || p[4] != 1) {
		return false;
	}
	out->action = p[5];
	out->arg = (uint16_t)(p[6] | (p[7] << 8));
	memcpy(out->uid, &p[8], 12);
	out->counter = get32(&p[20]);
	out->issued = get32(&p[24]);
	out->expires = get32(&p[28]);
	out->phone = p[32];
	return true;
}

void nc_write(const struct nc_cmd *c, uint8_t out[NC_BODY])
{
	memset(out, 0, NC_BODY);
	put32(out, NC_MAGIC);
	out[4] = 1;
	out[5] = c->action;
	out[6] = (uint8_t)c->arg;
	out[7] = (uint8_t)(c->arg >> 8);
	memcpy(&out[8], c->uid, 12);
	put32(&out[20], c->counter);
	put32(&out[24], c->issued);
	put32(&out[28], c->expires);
	out[32] = c->phone;
}

static bool empty(const uint8_t k[32])
{
	for (int i = 0; i < 32; i++) {
		if (k[i]) {
			return false;
		}
	}
	return true;
}

/* The highest counter a phone can have by now (its clock may be a little ahead). */
static uint32_t counter_max(uint32_t now)
{
	const uint64_t t = (uint64_t)now + NC_CLOCK_SLACK_S;
	const uint64_t c = (t > NC_COUNTER_T0 ? (t - NC_COUNTER_T0) * 4u : 0u) + NC_COUNTER_STEP;

	return c > UINT32_MAX ? UINT32_MAX : (uint32_t)c;
}

int nc_check(struct nc_state *st, const uint8_t *p, size_t len, const uint8_t uid[12], uint32_t now,
	     struct nc_cmd *out)
{
	struct nc_cmd c;

	if (!nc_parse(p, len, &c)) {
		return NC_E_FORMAT;
	}
	if (memcmp(c.uid, uid, 12) != 0) {
		return NC_E_DEVICE;
	}
	if (c.action == 0 || c.action > NC_ACTION_MAX) {
		return NC_E_ACTION;
	}
	if (c.phone >= NC_MAX_PHONES || empty(st->phones[c.phone]) ||
	    nc_ed25519_check(p + NC_BODY, st->phones[c.phone], p, NC_BODY) != 0) {
		return NC_E_SIG;
	}
	if (c.counter <= st->last_counter) {
		return NC_E_REPLAY;
	}
	if (now == 0) {
		return NC_E_NO_TIME;
	}
	if (c.expires <= c.issued || c.expires - c.issued > NC_MAX_AGE_S || now >= c.expires ||
	    now + NC_CLOCK_SLACK_S < c.issued) {
		return NC_E_EXPIRED;
	}
	if (c.counter > counter_max(now) && c.counter - st->last_counter > NC_COUNTER_STEP) {
		return NC_E_EXPIRED;
	}
	st->last_counter = c.counter;
	if (out) {
		*out = c;
	}
	return NC_OK;
}

int nc_pair(struct nc_state *st, const uint8_t pub[32])
{
	for (int i = 0; i < NC_MAX_PHONES; i++) {
		if (memcmp(st->phones[i], pub, 32) == 0) {
			return i;
		}
	}
	for (int i = 0; i < NC_MAX_PHONES; i++) {
		if (empty(st->phones[i])) {
			memcpy(st->phones[i], pub, 32);
			return i;
		}
	}
	return -1;
}

void nc_unpair_all(struct nc_state *st, uint32_t now)
{
	memset(st->phones, 0, sizeof(st->phones));
	if (now != 0 && st->last_counter > counter_max(now)) {
		st->last_counter = counter_max(now);
	}
}
