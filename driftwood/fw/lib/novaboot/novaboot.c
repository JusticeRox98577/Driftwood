/* Nova boot. See include/novaboot.h and docs/updates.md. */
#include "novaboot.h"

#include <string.h>

#include "monocypher.h"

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

const char *nb_err_text(int e)
{
	static const char *const t[] = {
		"ok", "no image", "image is for another chip", "image too big", "signature does not match",
		"developer image but no developer certificate", "certificate not signed by the owner",
		"certificate is for another device", "certificate does not cover this chip",
		"image signed under another certificate", "update steps out of order", "flash error", "bad message",
		"developer certificate revoked", "developer lease ran out (needs a renewal)",
		"renewal or revocation token not valid",
	};
	return (e >= 0 && e < (int)(sizeof(t) / sizeof(t[0]))) ? t[e] : "?";
}

/* ---- header and certificate ------------------------------------------------------------------- */

bool nb_header_read(const uint8_t *p, struct nb_header *h)
{
	memset(h, 0, sizeof(*h));
	h->magic = get32(p);
	if (h->magic != NB_IMG_MAGIC || p[4] != 1) {
		return false;
	}
	h->hdr_version = p[4];
	h->target = p[5];
	h->signer = p[6];
	h->flags = p[7];
	h->version = get32(&p[8]);
	h->size = get32(&p[12]);
	h->cert_serial = get32(&p[16]);
	memcpy(h->name, &p[20], sizeof(h->name));
	h->name[sizeof(h->name) - 1] = 0;
	return true;
}

void nb_header_write(const struct nb_header *h, uint8_t out[NB_HDR_LEN])
{
	memset(out, 0, NB_HDR_LEN);
	put32(out, NB_IMG_MAGIC);
	out[4] = 1;
	out[5] = h->target;
	out[6] = h->signer;
	out[7] = h->flags;
	put32(&out[8], h->version);
	put32(&out[12], h->size);
	put32(&out[16], h->cert_serial);
	memcpy(&out[20], h->name, sizeof(h->name));
}

void nb_digest(const uint8_t hdr[NB_HDR_LEN], const uint8_t *code, uint32_t size, uint8_t out[64])
{
	crypto_blake2b_ctx ctx;

	crypto_blake2b_init(&ctx, 64);
	crypto_blake2b_update(&ctx, hdr, NB_HDR_LEN);
	crypto_blake2b_update(&ctx, code, size);
	crypto_blake2b_final(&ctx, out);
}

bool nb_cert_read(const uint8_t *p, struct nb_cert *c)
{
	memset(c, 0, sizeof(*c));
	c->magic = get32(p);
	if (c->magic != NB_CERT_MAGIC || p[4] != 1) {
		return false;
	}
	c->version = p[4];
	c->targets = p[5];
	c->lease = (uint16_t)(p[6] | (p[7] << 8));
	c->serial = get32(&p[8]);
	memcpy(c->uid, &p[12], NB_UID_LEN);
	memcpy(c->dev_key, &p[24], NB_KEY_LEN);
	memcpy(c->holder, &p[56], sizeof(c->holder));
	c->holder[sizeof(c->holder) - 1] = 0;
	memcpy(c->sig, &p[NB_CERT_BODY], NB_SIG_LEN);
	return true;
}

void nb_cert_write(const struct nb_cert *c, uint8_t out[NB_CERT_LEN])
{
	memset(out, 0, NB_CERT_LEN);
	put32(out, NB_CERT_MAGIC);
	out[4] = 1;
	out[5] = c->targets;
	out[6] = (uint8_t)c->lease;
	out[7] = (uint8_t)(c->lease >> 8);
	put32(&out[8], c->serial);
	memcpy(&out[12], c->uid, NB_UID_LEN);
	memcpy(&out[24], c->dev_key, NB_KEY_LEN);
	memcpy(&out[56], c->holder, sizeof(c->holder));
	memcpy(&out[NB_CERT_BODY], c->sig, NB_SIG_LEN);
}

int nb_cert_check(const struct nb_cert *c, const uint8_t root_pub[NB_KEY_LEN], const uint8_t uid[NB_UID_LEN])
{
	uint8_t raw[NB_CERT_LEN];

	if (c->magic != NB_CERT_MAGIC || c->serial == 0) {
		return NB_E_CERT;
	}
	nb_cert_write(c, raw);
	if (crypto_eddsa_check(c->sig, root_pub, raw, NB_CERT_BODY) != 0) {
		return NB_E_CERT;
	}
	if (memcmp(c->uid, uid, NB_UID_LEN) != 0) {
		return NB_E_CERT_DEVICE;
	}
	return NB_OK;
}

int nb_verify(const uint8_t *slot, uint32_t slot_size, uint8_t target, const uint8_t root_pub[NB_KEY_LEN],
	      const struct nb_cert *cert, const uint8_t uid[NB_UID_LEN])
{
	struct nb_header h;
	const uint8_t *key = root_pub;
	uint8_t digest[64];

	if (!nb_header_read(slot, &h)) {
		return NB_E_MAGIC;
	}
	if (h.target != target) {
		return NB_E_TARGET;
	}
	if (h.size == 0 || h.size > slot_size - NB_HDR_AREA_FOR(target)) {
		return NB_E_SIZE;
	}
	if (h.signer == NB_SIGNER_DEV) {
		int e;

		if (!cert) {
			return NB_E_NO_CERT;
		}
		e = nb_cert_check(cert, root_pub, uid);
		if (e) {
			return e;
		}
		if (!(cert->targets & (1u << target))) {
			return NB_E_CERT_TARGET;
		}
		if (h.cert_serial != cert->serial) {
			return NB_E_CERT_SERIAL;
		}
		key = cert->dev_key;
	} else if (h.signer != NB_SIGNER_ROOT) {
		return NB_E_SIG;
	}
	nb_digest(slot, slot + NB_HDR_AREA_FOR(target), h.size, digest);
	return crypto_eddsa_check(slot + NB_HDR_LEN, key, digest, sizeof(digest)) == 0 ? NB_OK : NB_E_SIG;
}

/* ---- lease tokens ------------------------------------------------------------------------------ */

bool nb_token_read(const uint8_t *p, struct nb_token *t)
{
	memset(t, 0, sizeof(*t));
	t->magic = get32(p);
	if (t->magic != NB_TOKEN_MAGIC || p[4] != 1) {
		return false;
	}
	t->version = p[4];
	t->kind = p[5];
	t->serial = get32(&p[8]);
	memcpy(t->uid, &p[12], NB_UID_LEN);
	t->until = get32(&p[24]);
	t->issued = get32(&p[28]);
	memcpy(t->sig, &p[NB_TOKEN_BODY], NB_SIG_LEN);
	return true;
}

void nb_token_write(const struct nb_token *t, uint8_t out[NB_TOKEN_LEN])
{
	memset(out, 0, NB_TOKEN_LEN);
	put32(out, NB_TOKEN_MAGIC);
	out[4] = 1;
	out[5] = t->kind;
	put32(&out[8], t->serial);
	memcpy(&out[12], t->uid, NB_UID_LEN);
	put32(&out[24], t->until);
	put32(&out[28], t->issued);
	memcpy(&out[NB_TOKEN_BODY], t->sig, NB_SIG_LEN);
}

int nb_token_check(const struct nb_token *t, const uint8_t lease_pub[NB_KEY_LEN], const uint8_t owner_pub[NB_KEY_LEN],
		   const uint8_t uid[NB_UID_LEN])
{
	uint8_t raw[NB_TOKEN_LEN];

	if (t->magic != NB_TOKEN_MAGIC || t->serial == 0 ||
	    (t->kind != NB_TOKEN_RENEW && t->kind != NB_TOKEN_REVOKE) || memcmp(t->uid, uid, NB_UID_LEN) != 0) {
		return NB_E_TOKEN;
	}
	nb_token_write(t, raw);
	if ((lease_pub && crypto_eddsa_check(t->sig, lease_pub, raw, NB_TOKEN_BODY) == 0) ||
	    crypto_eddsa_check(t->sig, owner_pub, raw, NB_TOKEN_BODY) == 0) {
		return NB_OK;
	}
	return NB_E_TOKEN;
}

/* state pages: 0 lease token, then the start count carried over (8-byte cells: count, ~count; the highest one
 * counts), 1 start counter (8-byte cells: cell 0 = base count, then one cell per start), 2 revoked serials
 * (8-byte cells: serial, ~serial) */
#define ST_TOKEN 0u
#define ST_COUNT 1u
#define ST_REVOKED 2u

static const uint8_t *page_of(const struct nb_flash *f, uint32_t n)
{
	return f->state + n * f->page;
}

static bool erased(const uint8_t *p, uint32_t n)
{
	for (uint32_t i = 0; i < n; i++) {
		if (p[i] != 0xFF) {
			return false;
		}
	}
	return true;
}

static bool cell_ok(const uint8_t *p)
{
	return !erased(p, 8) && get32(p) == ~get32(p + 4);
}

/* the count saved in the token page while the counter page was renewed; 0 = none */
static uint32_t carried(const struct nb_flash *f)
{
	const uint8_t *p = page_of(f, ST_TOKEN);
	uint32_t n = 0;

	for (uint32_t c = NB_TOKEN_LEN; c + 8 <= f->page && !erased(p + c, 8); c += 8) {
		if (cell_ok(p + c) && get32(p + c) > n) {
			n = get32(p + c);
		}
	}
	return n;
}

uint32_t nb_dev_starts(const struct nb_flash *f)
{
	const uint8_t *p = page_of(f, ST_COUNT);
	uint32_t used = 0, saved;

	for (uint32_t c = 8; c < f->page && !erased(p + c, 8); c += 8) {
		used++;
	}
	if (cell_ok(p)) {
		return get32(p) + used;
	}
	/* no base count: a new device, or the power was lost while the page was renewed. The saved count then
	 * already includes the starts in a page that wasn't erased yet. */
	saved = carried(f);
	return saved > used ? saved : used;
}

/* Carry the count into a fresh counter page. The count is first saved in the token page, so it survives a
 * power loss between the erase and the write. */
static int renew_count(const struct nb_flash *f)
{
	const uint8_t *p = page_of(f, ST_TOKEN);
	uint32_t n = nb_dev_starts(f);
	uint8_t cell[8];

	put32(cell, n);
	put32(cell + 4, ~n);
	for (uint32_t c = NB_TOKEN_LEN; carried(f) < n && c + 8 <= f->page; c += 8) {
		if (erased(p + c, 8)) {
			if (f->write_state(f->ctx, ST_TOKEN * f->page + c, cell, 8)) {
				return NB_E_FLASH;
			}
			break;
		}
	}
	return f->erase_state(f->ctx, ST_COUNT) || f->write_state(f->ctx, ST_COUNT * f->page, cell, 8) ? NB_E_FLASH
														       : NB_OK;
}

static int count_start(const struct nb_flash *f)
{
	const uint8_t *p = page_of(f, ST_COUNT);
	static const uint8_t zero[8];

	if (!cell_ok(p) && carried(f) && renew_count(f)) { /* finish a renewal that was interrupted */
		return NB_E_FLASH;
	}
	for (uint32_t c = 8; c < f->page; c += 8) {
		if (erased(p + c, 8)) {
			return f->write_state(f->ctx, ST_COUNT * f->page + c, zero, 8) ? NB_E_FLASH : NB_OK;
		}
	}
	/* page full */
	if (renew_count(f) || f->write_state(f->ctx, ST_COUNT * f->page + 8, zero, 8)) {
		return NB_E_FLASH;
	}
	return NB_OK;
}

bool nb_revoked(const struct nb_flash *f, uint32_t serial)
{
	const uint8_t *p = page_of(f, ST_REVOKED);

	for (uint32_t c = 0; c < f->page && !erased(p + c, 8); c += 8) {
		if (get32(p + c) == serial && get32(p + c + 4) == ~serial) {
			return true;
		}
	}
	return false;
}

static int add_revoked(const struct nb_flash *f, uint32_t serial)
{
	const uint8_t *p = page_of(f, ST_REVOKED);
	uint8_t cell[8];

	if (nb_revoked(f, serial)) {
		return NB_OK;
	}
	put32(cell, serial);
	put32(cell + 4, ~serial);
	for (uint32_t c = 0; c < f->page; c += 8) {
		if (erased(p + c, 8)) {
			return f->write_state(f->ctx, ST_REVOKED * f->page + c, cell, 8) ? NB_E_FLASH : NB_OK;
		}
	}
	return NB_E_FLASH; /* 256 revocations on one device: not expected */
}

uint32_t nb_lease_until(const struct nb_session *s, uint32_t serial)
{
	struct nb_token t;

	if (!nb_token_read(page_of(s->f, ST_TOKEN), &t) || t.kind != NB_TOKEN_RENEW || t.serial != serial ||
	    nb_token_check(&t, s->lease_pub, s->root_pub, s->uid) != NB_OK) {
		return 0;
	}
	return t.until;
}

static int take_token(struct nb_session *s, const uint8_t *p, size_t len)
{
	const struct nb_flash *f = s->f;
	struct nb_token t;
	struct nb_cert c;
	int e;

	if (len != NB_TOKEN_LEN || !nb_token_read(p, &t)) {
		return NB_E_TOKEN;
	}
	e = nb_token_check(&t, s->lease_pub, s->root_pub, s->uid);
	if (e) {
		return e;
	}
	if (t.kind == NB_TOKEN_REVOKE) {
		e = add_revoked(f, t.serial);
		if (!e && nb_cert_read(f->cert, &c) && c.serial == t.serial && f->erase_cert(f->ctx)) {
			e = NB_E_FLASH;
		}
		s->valid = -1;
		return e;
	}
	/* renewal: only for the certificate on the device, only forward, never for a revoked one */
	if (!nb_session_cert(s, &c) || c.serial != t.serial) {
		return NB_E_NO_CERT;
	}
	if (nb_revoked(f, t.serial)) {
		return NB_E_REVOKED;
	}
	if (t.until <= nb_lease_until(s, t.serial)) {
		return NB_OK; /* an older renewal: nothing to do */
	}
	/* erasing the token page also erases a carried count: the counter page must hold it itself first */
	if (!cell_ok(page_of(f, ST_COUNT)) && carried(f) && renew_count(f)) {
		return NB_E_FLASH;
	}
	if (f->erase_state(f->ctx, ST_TOKEN) || f->write_state(f->ctx, ST_TOKEN * f->page, p, NB_TOKEN_LEN)) {
		return NB_E_FLASH;
	}
	return NB_OK;
}

int nb_may_start(struct nb_session *s, bool count)
{
	const struct nb_flash *f = s->f;
	struct nb_header h;
	struct nb_cert c;
	bool have = nb_session_cert(s, &c);

	if (s->valid < 0) {
		s->valid = (int8_t)nb_verify(f->slot, f->slot_size, s->target, s->root_pub, have ? &c : NULL, s->uid);
	}
	if (s->valid != NB_OK) {
		return s->valid;
	}
	if (!nb_header_read(f->slot, &h) || h.signer == NB_SIGNER_ROOT) {
		return NB_OK;
	}
	/* a developer image: the certificate checked out in nb_verify */
	if (nb_revoked(f, c.serial)) {
		return NB_E_REVOKED;
	}
	if (c.lease && nb_dev_starts(f) >= nb_lease_until(s, c.serial)) {
		return NB_E_LEASE;
	}
	return count ? count_start(f) : NB_OK;
}

/* ---- update session ------------------------------------------------------------------------------ */

void nb_session_init(struct nb_session *s, const struct nb_flash *f, uint8_t target, const uint8_t *root_pub,
		     const uint8_t *lease_pub, const uint8_t *uid)
{
	memset(s, 0, sizeof(*s));
	s->f = f;
	s->target = target;
	s->root_pub = root_pub;
	s->lease_pub = lease_pub;
	s->uid = uid;
	s->valid = -1;
}

bool nb_session_cert(const struct nb_session *s, struct nb_cert *out)
{
	return nb_cert_read(s->f->cert, out) && nb_cert_check(out, s->root_pub, s->uid) == NB_OK;
}

static size_t result(uint8_t *out, size_t cap, uint8_t type, int err, uint32_t next)
{
	if (cap < 6) {
		return 0;
	}
	out[0] = type;
	out[1] = (uint8_t)err;
	put32(&out[2], next);
	return 6;
}

/* write whole units; keep the tail for the next call */
static int write_code(struct nb_session *s, const uint8_t *p, uint32_t len)
{
	const struct nb_flash *f = s->f;
	uint32_t base = NB_HDR_AREA_FOR(s->target) + s->next - s->npend;

	while (len) {
		uint32_t take = f->align - s->npend;

		if (take > len) {
			take = len;
		}
		memcpy(&s->pend[s->npend], p, take);
		s->npend += take;
		p += take;
		len -= take;
		s->next += take;
		if (s->npend == f->align) {
			if (f->write_slot(f->ctx, base, s->pend, f->align)) {
				return NB_E_FLASH;
			}
			base += f->align;
			s->npend = 0;
		}
	}
	return NB_OK;
}

static int finish(struct nb_session *s)
{
	const struct nb_flash *f = s->f;
	struct nb_cert cert;
	bool have_cert = nb_session_cert(s, &cert);
	int e;

	if (s->npend) {
		uint32_t base = NB_HDR_AREA_FOR(s->target) + s->next - s->npend;

		memset(&s->pend[s->npend], 0xFF, f->align - s->npend);
		if (f->write_slot(f->ctx, base, s->pend, f->align)) {
			return NB_E_FLASH;
		}
		s->npend = 0;
	}
	/* the header goes in last: until all the code is there, the slot holds no image that anything would read */
	if (f->write_slot(f->ctx, 0, s->area, sizeof(s->area))) {
		return NB_E_FLASH;
	}
	e = nb_verify(f->slot, f->slot_size, s->target, s->root_pub, have_cert ? &cert : NULL, s->uid);
	if (e) {
		/* never leave an image that fails the check: erase its header page */
		(void)f->erase_slot(f->ctx, 0, f->page);
	}
	return e;
}

size_t nb_session_handle(struct nb_session *s, uint8_t type, const uint8_t *p, size_t len, uint8_t *out, size_t cap)
{
	const struct nb_flash *f = s->f;
	struct nb_header h;
	int e = NB_OK;

	switch (type) {
	case NB_BL_BEGIN: {
		s->valid = -1;
		s->active = false;
		s->ended = false;
		if (len != sizeof(s->area) || !nb_header_read(p, &h)) {
			e = NB_E_MAGIC;
		} else if (h.target != s->target) {
			e = NB_E_TARGET;
		} else if (h.size == 0 || h.size > f->slot_size - NB_HDR_AREA_FOR(s->target)) {
			e = NB_E_SIZE;
		} else {
			uint32_t total = NB_HDR_AREA_FOR(s->target) + h.size;

			total = (total + f->page - 1) / f->page * f->page;
			memcpy(s->area, p, sizeof(s->area)); /* written by finish() */
			if (f->erase_slot(f->ctx, 0, total)) {
				e = NB_E_FLASH;
			} else {
				s->active = true;
				s->size = h.size;
				s->next = 0;
				s->npend = 0;
			}
		}
		return result(out, cap, type, e, 0);
	}
	case NB_BL_DATA: {
		uint32_t off;

		if (!s->active) {
			return result(out, cap, type, NB_E_SEQUENCE, 0);
		}
		if (len < 5 || len - 4 > NB_CHUNK) {
			return result(out, cap, type, NB_E_ARG, s->next);
		}
		off = get32(p);
		if (off != s->next) {
			/* a repeat of the last chunk (lost reply) is answered, not written again */
			return result(out, cap, type, off < s->next ? NB_OK : NB_E_SEQUENCE, s->next);
		}
		if (off + (len - 4) > s->size) {
			return result(out, cap, type, NB_E_SIZE, s->next);
		}
		e = write_code(s, p + 4, (uint32_t)(len - 4));
		if (e) {
			s->active = false;
		}
		return result(out, cap, type, e, s->next);
	}
	case NB_BL_END:
		if (s->ended) {
			return result(out, cap, type, s->end_err, s->next); /* a repeat (lost reply): the same answer */
		}
		if (!s->active || s->next != s->size) {
			return result(out, cap, type, NB_E_SEQUENCE, s->next);
		}
		s->active = false;
		e = finish(s);
		s->ended = true;
		s->end_err = (uint8_t)e;
		s->valid = e == NB_OK ? NB_OK : -1; /* a failed image was erased: check the slot again when asked */
		return result(out, cap, type, e, s->next);
	case NB_BL_CERT_SET: {
		struct nb_cert c;

		if (len != NB_CERT_LEN || !nb_cert_read(p, &c)) {
			e = NB_E_CERT;
		} else if ((e = nb_cert_check(&c, s->root_pub, s->uid)) == NB_OK && nb_revoked(f, c.serial)) {
			e = NB_E_REVOKED;
		} else if (e == NB_OK) {
			if (f->erase_cert(f->ctx) || f->write_cert(f->ctx, p, NB_CERT_LEN)) {
				e = NB_E_FLASH;
			}
			s->valid = -1;
		}
		return result(out, cap, type, e, 0);
	}
	case NB_BL_CERT_CLEAR:
		s->valid = -1;
		return result(out, cap, type, f->erase_cert(f->ctx) ? NB_E_FLASH : NB_OK, 0);
	case NB_BL_RUN:
		e = nb_may_start(s, false);
		s->run_req = e == NB_OK;
		return result(out, cap, type, e, 0);
	case NB_BL_TOKEN:
		return result(out, cap, type, take_token(s, p, len), 0);
	default:
		return 0;
	}
}

size_t nb_hello(struct nb_session *s, uint8_t *out, size_t cap)
{
	struct nb_header h;
	struct nb_cert c;
	bool have = nb_session_cert(s, &c);
	bool valid;

	if (cap < 35) {
		return 0;
	}
	if (s->valid < 0) {
		s->valid = (int8_t)nb_verify(s->f->slot, s->f->slot_size, s->target, s->root_pub, have ? &c : NULL, s->uid);
	}
	valid = s->valid == NB_OK;
	out[0] = NB_BL_VERSION;
	out[1] = s->target;
	memcpy(&out[2], s->uid, NB_UID_LEN);
	out[14] = valid;
	put32(&out[15], have ? c.serial : 0);
	put32(&out[19], valid && nb_header_read(s->f->slot, &h) ? h.version : 0);
	out[23] = valid ? h.signer : 0;
	put32(&out[24], nb_dev_starts(s->f));
	put32(&out[28], have ? nb_lease_until(s, c.serial) : 0);
	out[32] = have ? (uint8_t)c.lease : 0;
	out[33] = have ? (uint8_t)(c.lease >> 8) : 0;
	out[34] = (uint8_t)nb_may_start(s, false);
	return 35;
}

/* ---- staged updates ------------------------------------------------------------------------------ */

int nb_stage_install(const struct nb_flash *f, const uint8_t *staging, uint32_t staging_size, uint8_t target,
		     const uint8_t root_pub[NB_KEY_LEN], const uint8_t uid[NB_UID_LEN],
		     int (*erase_stage)(void *ctx), uint8_t *buf, uint32_t buf_len)
{
	struct nb_header st, cur;
	uint32_t area = NB_HDR_AREA_FOR(target), total, off;

	if (!nb_header_read(staging, &st)) {
		return NB_STAGE_NONE;
	}
	/* owner-signed for this chip (nb_verify without a certificate refuses developer images) */
	if (st.signer != NB_SIGNER_ROOT || nb_verify(staging, staging_size, target, root_pub, NULL, uid) != NB_OK) {
		(void)erase_stage(f->ctx);
		return NB_STAGE_REFUSED;
	}
	if (nb_header_read(f->slot, &cur)) {
		/* never replace a developer's own build; never go back or install the same version twice */
		if (cur.signer == NB_SIGNER_DEV ||
		    (nb_verify(f->slot, f->slot_size, target, root_pub, NULL, uid) == NB_OK && cur.version >= st.version)) {
			(void)erase_stage(f->ctx);
			return NB_STAGE_REFUSED;
		}
	}
	total = area + st.size;
	if (total > f->slot_size || buf_len == 0 || buf_len % f->align) {
		(void)erase_stage(f->ctx);
		return NB_STAGE_REFUSED;
	}
	if (f->erase_slot(f->ctx, 0, (total + f->page - 1) / f->page * f->page)) {
		return NB_STAGE_FAILED;
	}
	for (off = 0; off < total; off += buf_len) {
		uint32_t n = buf_len < total - off ? buf_len : total - off, padded = (n + f->align - 1) / f->align * f->align;

		memcpy(buf, staging + off, n);
		memset(buf + n, 0xFF, padded - n);
		if (f->write_slot(f->ctx, off, buf, padded)) {
			return NB_STAGE_FAILED;
		}
	}
	if (nb_verify(f->slot, f->slot_size, target, root_pub, NULL, uid) != NB_OK) {
		return NB_STAGE_FAILED;
	}
	(void)erase_stage(f->ctx);
	return NB_STAGE_INSTALLED;
}
