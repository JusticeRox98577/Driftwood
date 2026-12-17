#include "ol_cbor.h"

#include <string.h>

/* ---------------- Writer ---------------- */

void ol_cbor_w_init(ol_cbor_w_t *w, uint8_t *buf, size_t cap)
{
	w->buf = buf;
	w->cap = buf ? cap : 0;
	w->len = 0;
	w->err = false;
}

static void put_bytes(ol_cbor_w_t *w, const uint8_t *p, size_t n)
{
	if (w->buf != NULL && !w->err) {
		if (n > w->cap - w->len) {
			w->err = true;
		} else if (n > 0) {
			memcpy(w->buf + w->len, p, n);
		}
	}
	w->len += n;
}

size_t ol_cbor_head_size(uint64_t arg)
{
	if (arg < 24u) {
		return 1;
	}
	if (arg <= 0xffu) {
		return 2;
	}
	if (arg <= 0xffffu) {
		return 3;
	}
	if (arg <= 0xffffffffu) {
		return 5;
	}
	return 9;
}

size_t ol_cbor_int_size(int64_t v)
{
	return ol_cbor_head_size(v >= 0 ? (uint64_t)v : (uint64_t)(-1 - v));
}

static void put_head(ol_cbor_w_t *w, uint8_t major, uint64_t arg)
{
	uint8_t b[9];
	const uint8_t mt = (uint8_t)(major << 5);
	size_t n = ol_cbor_head_size(arg);
	size_t i;

	switch (n) {
	case 1:
		b[0] = (uint8_t)(mt | (uint8_t)arg);
		break;
	case 2:
		b[0] = (uint8_t)(mt | 24u);
		break;
	case 3:
		b[0] = (uint8_t)(mt | 25u);
		break;
	case 5:
		b[0] = (uint8_t)(mt | 26u);
		break;
	default:
		b[0] = (uint8_t)(mt | 27u);
		break;
	}
	for (i = 1; i < n; i++) {
		b[i] = (uint8_t)(arg >> (8u * (n - 1u - i)));
	}
	put_bytes(w, b, n);
}

void ol_cbor_put_uint(ol_cbor_w_t *w, uint64_t v)
{
	put_head(w, 0, v);
}

void ol_cbor_put_int(ol_cbor_w_t *w, int64_t v)
{
	if (v >= 0) {
		put_head(w, 0, (uint64_t)v);
	} else {
		put_head(w, 1, (uint64_t)(-1 - v));
	}
}

void ol_cbor_put_bstr(ol_cbor_w_t *w, const uint8_t *p, size_t n)
{
	put_head(w, 2, n);
	put_bytes(w, p, n);
}

void ol_cbor_put_bstr_head(ol_cbor_w_t *w, size_t n)
{
	put_head(w, 2, n);
}

void ol_cbor_put_tstr(ol_cbor_w_t *w, const char *s, size_t n)
{
	put_head(w, 3, n);
	put_bytes(w, (const uint8_t *)s, n);
}

void ol_cbor_put_array(ol_cbor_w_t *w, size_t n)
{
	put_head(w, 4, n);
}

void ol_cbor_put_map(ol_cbor_w_t *w, size_t n)
{
	put_head(w, 5, n);
}

void ol_cbor_put_bool(ol_cbor_w_t *w, bool b)
{
	uint8_t v = b ? 0xf5u : 0xf4u;

	put_bytes(w, &v, 1);
}

void ol_cbor_put_null(ol_cbor_w_t *w)
{
	uint8_t v = 0xf6u;

	put_bytes(w, &v, 1);
}

/* ---------------- Reader ---------------- */

void ol_cbor_r_init(ol_cbor_r_t *r, const uint8_t *p, size_t len)
{
	r->p = p;
	r->len = len;
	r->pos = 0;
	r->err = false;
}

/* Read a head. Rejects indefinite lengths and reserved additional info. */
static bool get_head(ol_cbor_r_t *r, uint8_t *major, uint8_t *ai, uint64_t *arg)
{
	uint8_t b;
	size_t n, i;
	uint64_t v = 0;

	if (r->err || r->pos >= r->len) {
		r->err = true;
		return false;
	}
	b = r->p[r->pos++];
	*major = (uint8_t)(b >> 5);
	*ai = (uint8_t)(b & 0x1fu);
	if (*ai < 24u) {
		*arg = *ai;
		return true;
	}
	switch (*ai) {
	case 24:
		n = 1;
		break;
	case 25:
		n = 2;
		break;
	case 26:
		n = 4;
		break;
	case 27:
		n = 8;
		break;
	default:
		r->err = true; /* 28..30 reserved, 31 indefinite */
		return false;
	}
	if (n > r->len - r->pos) {
		r->err = true;
		return false;
	}
	for (i = 0; i < n; i++) {
		v = (v << 8) | r->p[r->pos++];
	}
	*arg = v;
	return true;
}

int ol_cbor_peek(ol_cbor_r_t *r)
{
	if (r->err) {
		return -2;
	}
	if (r->pos >= r->len) {
		return OL_CBOR_END;
	}
	return (int)(r->p[r->pos] >> 5);
}

bool ol_cbor_get_uint(ol_cbor_r_t *r, uint64_t *v)
{
	uint8_t major, ai;

	if (!get_head(r, &major, &ai, v) || major != 0) {
		r->err = true;
		return false;
	}
	return true;
}

bool ol_cbor_get_int(ol_cbor_r_t *r, int64_t *v)
{
	uint8_t major, ai;
	uint64_t arg;

	if (!get_head(r, &major, &ai, &arg) || (major != 0 && major != 1) || arg > (uint64_t)INT64_MAX) {
		r->err = true;
		return false;
	}
	*v = (major == 0) ? (int64_t)arg : -1 - (int64_t)arg;
	return true;
}

static bool get_string(ol_cbor_r_t *r, uint8_t want, const uint8_t **p, size_t *n)
{
	uint8_t major, ai;
	uint64_t arg;

	if (!get_head(r, &major, &ai, &arg) || major != want || arg > (uint64_t)(r->len - r->pos)) {
		r->err = true;
		return false;
	}
	*p = r->p + r->pos;
	*n = (size_t)arg;
	r->pos += (size_t)arg;
	return true;
}

bool ol_cbor_get_bstr(ol_cbor_r_t *r, const uint8_t **p, size_t *n)
{
	return get_string(r, 2, p, n);
}

bool ol_cbor_get_tstr(ol_cbor_r_t *r, const char **p, size_t *n)
{
	const uint8_t *q;

	if (!get_string(r, 3, &q, n)) {
		return false;
	}
	*p = (const char *)q;
	return true;
}

static bool get_count(ol_cbor_r_t *r, uint8_t want, size_t *n)
{
	uint8_t major, ai;
	uint64_t arg;

	/* Every element takes at least one byte, so a count above the bytes left is invalid. */
	if (!get_head(r, &major, &ai, &arg) || major != want || arg > (uint64_t)(r->len - r->pos)) {
		r->err = true;
		return false;
	}
	*n = (size_t)arg;
	return true;
}

bool ol_cbor_get_array(ol_cbor_r_t *r, size_t *n)
{
	return get_count(r, 4, n);
}

bool ol_cbor_get_map(ol_cbor_r_t *r, size_t *n)
{
	return get_count(r, 5, n);
}

bool ol_cbor_get_bool(ol_cbor_r_t *r, bool *b)
{
	uint8_t major, ai;
	uint64_t arg;

	if (!get_head(r, &major, &ai, &arg) || major != 7 || (ai != 20u && ai != 21u)) {
		r->err = true;
		return false;
	}
	*b = (ai == 21u);
	return true;
}

static bool skip_depth(ol_cbor_r_t *r, int depth)
{
	uint8_t major, ai;
	uint64_t arg, i;

	if (depth > OL_CBOR_MAX_DEPTH || !get_head(r, &major, &ai, &arg)) {
		r->err = true;
		return false;
	}
	switch (major) {
	case 0:
	case 1:
		return true;
	case 2:
	case 3:
		if (arg > (uint64_t)(r->len - r->pos)) {
			r->err = true;
			return false;
		}
		r->pos += (size_t)arg;
		return true;
	case 4:
	case 5:
		if (arg > (uint64_t)(r->len - r->pos)) {
			r->err = true;
			return false;
		}
		for (i = 0; i < (major == 5 ? arg * 2u : arg); i++) {
			if (!skip_depth(r, depth + 1)) {
				return false;
			}
		}
		return true;
	case 7:
		/* false, true, null only. No floats, no other simple values. */
		if (ai == 20u || ai == 21u || ai == 22u) {
			return true;
		}
		r->err = true;
		return false;
	default:
		r->err = true; /* tags */
		return false;
	}
}

bool ol_cbor_skip(ol_cbor_r_t *r)
{
	return skip_depth(r, 0);
}
