/*
 * Minimal CBOR (RFC 8949) for the device link (P3.1): definite lengths,
 * shortest integer form, no tags, no floats, no indefinite items.
 *
 * Writer: with buf == NULL it only counts bytes (size planning).
 * Reader: strict; anything outside the subset sets err.
 */
#ifndef OL_CBOR_H
#define OL_CBOR_H

#include "ol_common.h"

typedef struct {
	uint8_t *buf;
	size_t cap;
	size_t len;
	bool err; /* ran out of space */
} ol_cbor_w_t;

void ol_cbor_w_init(ol_cbor_w_t *w, uint8_t *buf, size_t cap);
void ol_cbor_put_uint(ol_cbor_w_t *w, uint64_t v);
void ol_cbor_put_int(ol_cbor_w_t *w, int64_t v);
void ol_cbor_put_bstr(ol_cbor_w_t *w, const uint8_t *p, size_t n);
void ol_cbor_put_bstr_head(ol_cbor_w_t *w, size_t n); /* head only; caller writes n bytes after */
void ol_cbor_put_tstr(ol_cbor_w_t *w, const char *s, size_t n);
void ol_cbor_put_array(ol_cbor_w_t *w, size_t n);
void ol_cbor_put_map(ol_cbor_w_t *w, size_t n);
void ol_cbor_put_bool(ol_cbor_w_t *w, bool b);
void ol_cbor_put_null(ol_cbor_w_t *w);

/* Encoded size of a head (major type + argument) and of signed integers. */
size_t ol_cbor_head_size(uint64_t arg);
size_t ol_cbor_int_size(int64_t v);

enum {
	OL_CBOR_UINT = 0,
	OL_CBOR_NINT = 1,
	OL_CBOR_BSTR = 2,
	OL_CBOR_TSTR = 3,
	OL_CBOR_ARRAY = 4,
	OL_CBOR_MAP = 5,
	OL_CBOR_TAG = 6,
	OL_CBOR_SIMPLE = 7,
	OL_CBOR_END = -1
};

typedef struct {
	const uint8_t *p;
	size_t len;
	size_t pos;
	bool err;
} ol_cbor_r_t;

#define OL_CBOR_MAX_DEPTH 4

void ol_cbor_r_init(ol_cbor_r_t *r, const uint8_t *p, size_t len);
/* Major type of the next item, OL_CBOR_END at the end, or -2 on error. */
int ol_cbor_peek(ol_cbor_r_t *r);
bool ol_cbor_get_uint(ol_cbor_r_t *r, uint64_t *v);
bool ol_cbor_get_int(ol_cbor_r_t *r, int64_t *v); /* major 0 or 1, within int64 */
bool ol_cbor_get_bstr(ol_cbor_r_t *r, const uint8_t **p, size_t *n);
bool ol_cbor_get_tstr(ol_cbor_r_t *r, const char **p, size_t *n);
bool ol_cbor_get_array(ol_cbor_r_t *r, size_t *n);
bool ol_cbor_get_map(ol_cbor_r_t *r, size_t *n);
bool ol_cbor_get_bool(ol_cbor_r_t *r, bool *b);
/* Skip one complete item (nested at most OL_CBOR_MAX_DEPTH deep). */
bool ol_cbor_skip(ol_cbor_r_t *r);

#endif /* OL_CBOR_H */
