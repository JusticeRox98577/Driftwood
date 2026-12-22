/* Nova Light dev TX commands (include/ltx.h). */
#include "ltx.h"

#include <string.h>

#include "novacmd.h" /* nc_ed25519_check: standard Ed25519 (RFC 8032) */

static uint16_t le16(const uint8_t *p)
{
	return (uint16_t)(p[0] | (p[1] << 8));
}

static uint32_t le32(const uint8_t *p)
{
	return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}

uint32_t ltx_peek_counter(const uint8_t *blob, size_t len)
{
	return len >= LTX_HDR ? le32(blob + 20) : 0u;
}

int ltx_frame_ok(const uint8_t *blob, size_t len)
{
	size_t body_len;

	if (len < LTX_HDR + LTX_SIG || len > LTX_MAX_BLOB) {
		return LTX_E_FORMAT;
	}
	body_len = le16(blob + 32);
	if (le32(blob) != LTX_MAGIC || blob[4] != LTX_VER || body_len != len - LTX_SIG || body_len < LTX_HDR) {
		return LTX_E_FORMAT;
	}
	return LTX_OK;
}

static bool fd_len_ok(uint8_t len)
{
	return len <= 8u || len == 12u || len == 16u || len == 20u || len == 24u || len == 32u || len == 48u ||
	       len == 64u;
}

/* Diagnostic addresses: requests to an ECU can clear codes, reset it or start a programming session,
 * so no command ever sends one. 11-bit 0x700-0x7FF (UDS / OBD requests and answers, 0x7DF broadcast),
 * 29-bit 0x18DAxxxx (physical) and 0x18DBxxxx (functional), ISO 15765-4 / ISO 14229. */
static bool diag_id(uint32_t id, bool ext)
{
	if (!ext) {
		return id >= 0x700UL;
	}
	return (id >> 16) == 0x18DAUL || (id >> 16) == 0x18DBUL;
}

int ltx_check_recs(const struct ltx_rec *r, uint8_t nrec)
{
	uint32_t frames = 0, ms = 0;
	uint8_t i;

	if (nrec == 0u || nrec > LTX_MAX_REC) {
		return LTX_E_FORMAT;
	}
	for (i = 0; i < nrec; i++) {
		if (r[i].ch < 1u || r[i].ch > 3u) {
			return LTX_E_CHANNEL;
		}
	}
	for (i = 0; i < nrec; i++) {
		const bool ext = (r[i].flags & LTX_F_EXT) != 0u;
		const bool fd = (r[i].flags & LTX_F_FD) != 0u;
		const bool brs = (r[i].flags & LTX_F_BRS) != 0u;

		if ((r[i].flags & ~(LTX_F_EXT | LTX_F_FD | LTX_F_BRS)) != 0u || (brs && !fd)) {
			return LTX_E_FORMAT;
		}
		if (fd ? !fd_len_ok(r[i].len) : r[i].len > 8u) {
			return LTX_E_FORMAT;
		}
		if (r[i].id > (ext ? 0x1FFFFFFFUL : 0x7FFUL) || diag_id(r[i].id, ext)) {
			return LTX_E_FORMAT;
		}
		if (r[i].repeat < 1u || r[i].repeat > LTX_MAX_FRAMES || r[i].period_ms > LTX_MAX_PLAN_MS) {
			return LTX_E_CAP;
		}
		frames += r[i].repeat;
		ms += (uint32_t)r[i].repeat * r[i].period_ms;
	}
	if (frames > LTX_MAX_FRAMES || ms > LTX_MAX_PLAN_MS) {
		return LTX_E_CAP;
	}
	return LTX_OK;
}

/* nrec records starting at p (n bytes, exactly) into out. LTX_OK or LTX_E_FORMAT. */
static int parse_recs(const uint8_t *p, size_t n, uint8_t nrec, struct ltx_rec *out)
{
	size_t off = 0;
	uint8_t i;

	if (nrec > LTX_MAX_REC) {
		return LTX_E_FORMAT;
	}
	for (i = 0; i < nrec; i++) {
		struct ltx_rec *r = &out[i];

		if (n - off < LTX_REC_HDR) {
			return LTX_E_FORMAT;
		}
		r->ch = p[off];
		r->flags = p[off + 1u];
		r->len = p[off + 2u];
		if (p[off + 3u] != 0u || r->len > LTX_MAX_DATA || n - off - LTX_REC_HDR < r->len) {
			return LTX_E_FORMAT;
		}
		r->id = le32(p + off + 4u);
		r->repeat = le16(p + off + 8u);
		r->period_ms = le16(p + off + 10u);
		memset(r->data, 0, sizeof(r->data));
		memcpy(r->data, p + off + LTX_REC_HDR, r->len);
		off += LTX_REC_HDR + r->len;
	}
	return off == n ? LTX_OK : LTX_E_FORMAT;
}

int ltx_verify(const uint8_t *blob, size_t len, const uint8_t pub[32], const uint8_t uid[12], uint32_t now,
	       uint32_t last_counter, struct ltx_cmd *c)
{
	/* static: the board runs this on its work queue, whose stack also holds the Ed25519 check (one caller) */
	static uint8_t msg[LTX_PREFIX_LEN + LTX_MAX_BODY];
	size_t body_len;
	int rc;

	memset(c, 0, sizeof(*c));
	if (ltx_frame_ok(blob, len) != LTX_OK) {
		return LTX_E_FORMAT;
	}
	body_len = len - LTX_SIG;
	memcpy(msg, LTX_PREFIX, LTX_PREFIX_LEN);
	memcpy(msg + LTX_PREFIX_LEN, blob, body_len);
	if (nc_ed25519_check(blob + body_len, pub, msg, LTX_PREFIX_LEN + body_len) != 0) {
		return LTX_E_SIG;
	}
	c->kind = blob[5];
	c->preset = blob[6];
	c->nrec = blob[7];
	memcpy(c->uid, blob + 8, 12);
	c->counter = le32(blob + 20);
	c->issued = le32(blob + 24);
	c->expires = le32(blob + 28);
	c->body_len = (uint16_t)body_len;
	c->raw_recs = blob + LTX_HDR;
	c->raw_len = body_len - LTX_HDR;
	if (memcmp(c->uid, uid, 12) != 0) {
		return LTX_E_UID;
	}
	if (c->counter <= last_counter) {
		return LTX_E_STALE;
	}
	if (now == 0u || c->expires < c->issued || c->issued > now + LTX_CLOCK_SLACK_S || now > c->expires ||
	    c->expires - c->issued > LTX_MAX_LIFE_S) {
		return LTX_E_CLOCK;
	}
	for (size_t i = 34; i < LTX_HDR; i++) {
		if (blob[i] != 0u) {
			return LTX_E_FORMAT;
		}
	}
	switch (c->kind) {
	case LTX_RAW:
		if (c->preset != LTX_PRESET_NONE || c->nrec < 1u || c->nrec > LTX_MAX_REC) {
			return LTX_E_FORMAT;
		}
		break;
	case LTX_RUN_PRESET:
		if ((c->preset != LTX_PRESET_LOCK && c->preset != LTX_PRESET_UNLOCK) || c->nrec != 0u) {
			return LTX_E_FORMAT;
		}
		break;
	case LTX_SET_PRESET:
		if ((c->preset != LTX_PRESET_LOCK && c->preset != LTX_PRESET_UNLOCK) || c->nrec < 1u ||
		    c->nrec > LTX_MAX_REC) {
			return LTX_E_FORMAT;
		}
		break;
	default:
		return LTX_E_FORMAT;
	}
	rc = parse_recs(c->raw_recs, c->raw_len, c->nrec, c->rec);
	if (rc != LTX_OK) {
		return rc;
	}
	/* RUN_PRESET has no records of its own: the stored preset is checked when it is loaded. SET_PRESET
	 * is checked like RAW now, so a preset that could never run is not stored. */
	return c->kind == LTX_RUN_PRESET ? LTX_OK : ltx_check_recs(c->rec, c->nrec);
}

size_t ltx_preset_encode(const struct ltx_cmd *c, uint8_t *out, size_t cap)
{
	if (c->kind != LTX_SET_PRESET || c->raw_recs == NULL || 1u + c->raw_len > cap ||
	    1u + c->raw_len > LTX_PRESET_MAX) {
		return 0;
	}
	out[0] = c->nrec;
	memcpy(out + 1, c->raw_recs, c->raw_len);
	return 1u + c->raw_len;
}

int ltx_preset_decode(const uint8_t *p, size_t n, struct ltx_cmd *c)
{
	int rc;

	if (n == 0u || p[0] == 0u) {
		return LTX_E_PRESET_EMPTY;
	}
	rc = parse_recs(p + 1, n - 1u, p[0], c->rec);
	if (rc != LTX_OK) {
		return rc;
	}
	c->nrec = p[0];
	return LTX_OK;
}

bool ltx_parse_pubkey(const char *hex, uint8_t pub[32])
{
	if (hex == NULL || strlen(hex) != 64u) {
		return false;
	}
	for (size_t i = 0; i < 64u; i++) {
		const char ch = hex[i];
		uint8_t v;

		if (ch >= '0' && ch <= '9') {
			v = (uint8_t)(ch - '0');
		} else if (ch >= 'a' && ch <= 'f') {
			v = (uint8_t)(ch - 'a' + 10);
		} else if (ch >= 'A' && ch <= 'F') {
			v = (uint8_t)(ch - 'A' + 10);
		} else {
			return false;
		}
		if ((i & 1u) == 0u) {
			pub[i / 2u] = (uint8_t)(v << 4);
		} else {
			pub[i / 2u] |= v;
		}
	}
	return true;
}

/* ---- the send plan ---- */

int ltx_run(const struct ltx_cmd *c, const struct ltx_ops *ops, struct ltx_result *res)
{
	const uint32_t t0 = ops->now_ms(ops->ctx);
	uint8_t open = 0;
	int rc = ltx_check_recs(c->rec, c->nrec);

	res->code = LTX_OK;
	res->sent = 0;
	if (rc != LTX_OK) {
		res->code = (uint8_t)rc;
		return rc;
	}
	for (uint8_t i = 0; i < c->nrec && rc == LTX_OK; i++) {
		const struct ltx_rec *r = &c->rec[i];

		if (open != r->ch) {
			if (open != 0u) {
				rc = ops->end(ops->ctx, open, res);
				open = 0;
				if (rc != LTX_OK) {
					break;
				}
			}
			rc = ops->begin(ops->ctx, r->ch, res);
			if (rc != LTX_OK) {
				/* begin closes the channel itself on failure */
				break;
			}
			open = r->ch;
		}
		for (uint16_t k = 0; k < r->repeat; k++) {
			if (ops->now_ms(ops->ctx) - t0 > LTX_MAX_PLAN_MS) {
				rc = LTX_E_TIMEOUT; /* the hard runtime limit */
				break;
			}
			rc = ops->send(ops->ctx, r, res);
			if (rc != LTX_OK) {
				break;
			}
			res->sent++;
			if (k + 1u < r->repeat && r->period_ms > 0u) {
				ops->sleep_ms(ops->ctx, r->period_ms);
			}
		}
	}
	if (open != 0u) {
		const int rc2 = ops->end(ops->ctx, open, res);

		if (rc == LTX_OK) {
			rc = rc2;
		} else if (rc2 == LTX_E_FAULT) {
			rc = LTX_E_FAULT;
		}
	}
	if (rc != LTX_OK) {
		res->flags |= LTX_RF_ABORTED;
	}
	res->code = (uint8_t)rc;
	return rc;
}
