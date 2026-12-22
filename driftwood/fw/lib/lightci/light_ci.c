/* Nova Light check-in bodies (include/light_ci.h). */
#include "light_ci.h"

#include <stdarg.h>
#include <stdio.h>
#include <string.h>

struct out {
	char *p;
	size_t cap, len;
	bool full;
};

static void put(struct out *o, const char *fmt, ...)
{
	va_list ap;
	int n;

	if (o->full) {
		return;
	}
	va_start(ap, fmt);
	n = vsnprintf(o->p + o->len, o->cap - o->len, fmt, ap);
	va_end(ap);
	if (n < 0 || (size_t)n >= o->cap - o->len) {
		o->full = true;
		return;
	}
	o->len += (size_t)n;
}

void light_ci_clock(ol_rec_t *recs, size_t n, uint8_t boot8, uint32_t up_s, int64_t unix_off)
{
	for (size_t i = 0; i < n; i++) {
		ol_rec_t *r = &recs[i];

		if ((r->fl & OL_FL_NOCLOCK) != 0u && r->boot8 == boot8 && r->t <= up_s) {
			r->t = (uint32_t)((int64_t)r->t + unix_off);
			r->fl &= (uint8_t)~OL_FL_NOCLOCK;
		}
	}
}

size_t light_ci_build(char *out, size_t cap, const struct light_ci_status *st, const ol_rec_t *recs,
		      const uint32_t *rns, size_t n)
{
	struct out o = {.p = out, .cap = cap};
	size_t i;

	if (cap == 0u) {
		return 0;
	}
	put(&o, "{\"uid\":\"");
	for (i = 0; i < sizeof(st->uid); i++) {
		put(&o, "%02x", st->uid[i]);
	}
	put(&o, "\",\"kind\":\"light\",\"fw\":%lu,\"v12\":%ld,\"ignition\":%d,\"state\":%u,\"rsrp\":%ld,"
		"\"budget\":%lu,\"alerts\":%u,\"gear\":0,\"speed\":0,\"fix\":0,\"lat\":0,\"lon\":0,\"phones\":0,"
		"\"counter\":0,\"cmd\":[0,0]",
	    (unsigned long)st->fw, (long)st->v12_mv, st->awake ? 1 : 0, (unsigned)st->state, (long)st->rsrp_dbm,
	    (unsigned long)st->budget_kb, (unsigned)st->alerts);
	if (n > 0u) {
		put(&o, ",\"rn\":[%lu,%lu],\"r\":[", (unsigned long)rns[0], (unsigned long)rns[n - 1u]);
		for (i = 0; i < n; i++) {
			put(&o, "%s[%lu,%u,%u]", i ? "," : "", (unsigned long)recs[i].t, (unsigned)recs[i].mv,
			    (unsigned)recs[i].fl);
		}
		put(&o, "]");
	}
	put(&o, "}");
	return o.full ? 0u : o.len;
}

static size_t skip_ws(const char *s, size_t i, size_t len)
{
	while (i < len && (s[i] == ' ' || s[i] == '\t' || s[i] == '\r' || s[i] == '\n')) {
		i++;
	}
	return i;
}

/* Skips one JSON value starting at i; returns the index after it, or len on an error. */
static size_t skip_value(const char *s, size_t i, size_t len)
{
	int depth = 0;
	bool in_str = false;

	i = skip_ws(s, i, len);
	for (; i < len; i++) {
		char c = s[i];

		if (in_str) {
			if (c == '\\') {
				i++;
			} else if (c == '"') {
				in_str = false;
				if (depth == 0) {
					return i + 1;
				}
			}
			continue;
		}
		if (c == '"') {
			in_str = true;
		} else if (c == '{' || c == '[') {
			depth++;
		} else if (c == '}' || c == ']') {
			if (depth == 0) {
				return i; /* end of the enclosing object */
			}
			if (--depth == 0) {
				return i + 1;
			}
		} else if (depth == 0 && c == ',') {
			return i;
		}
	}
	return len;
}

static bool read_u32(const char *s, size_t i, size_t len, uint32_t *v)
{
	uint64_t x = 0;
	size_t start;

	i = skip_ws(s, i, len);
	start = i;
	while (i < len && s[i] >= '0' && s[i] <= '9') {
		x = x * 10u + (uint64_t)(s[i] - '0');
		if (x > UINT32_MAX) {
			return false;
		}
		i++;
	}
	if (i == start || (i < len && (s[i] == '.' || s[i] == 'e' || s[i] == 'E'))) {
		return false;
	}
	*v = (uint32_t)x;
	return true;
}

typedef void (*key_fn)(const char *key, size_t klen, const char *s, size_t i, size_t len, void *ctx);

/* Walks one JSON object starting at i (at its '{'), calling fn for each key with the index of its value. */
static bool walk(const char *body, size_t i, size_t len, key_fn fn, void *ctx)
{
	i = skip_ws(body, i, len);
	if (i >= len || body[i] != '{') {
		return false;
	}
	i++;
	for (;;) {
		size_t k0, k1;

		i = skip_ws(body, i, len);
		if (i < len && body[i] == '}') {
			return true;
		}
		if (i >= len || body[i] != '"') {
			return false;
		}
		k0 = ++i;
		while (i < len && body[i] != '"') {
			i += body[i] == '\\' ? 2u : 1u;
		}
		if (i >= len) {
			return false;
		}
		k1 = i++;
		i = skip_ws(body, i, len);
		if (i >= len || body[i] != ':') {
			return false;
		}
		i++;
		fn(&body[k0], k1 - k0, body, i, len, ctx);
		i = skip_value(body, i, len);
		i = skip_ws(body, i, len);
		if (i < len && body[i] == ',') {
			i++;
			continue;
		}
		return i < len && body[i] == '}';
	}
}

static bool key_is(const char *k, size_t n, const char *want)
{
	return n == strlen(want) && memcmp(k, want, n) == 0;
}

struct upd {
	bool id, v, size;
	struct light_ci_reply *r;
};

static void update_key(const char *k, size_t n, const char *s, size_t i, size_t len, void *ctx)
{
	struct upd *u = ctx;

	if (key_is(k, n, "id")) {
		u->id = read_u32(s, i, len, &u->r->update_id);
	} else if (key_is(k, n, "v")) {
		u->v = read_u32(s, i, len, &u->r->update_version);
	} else if (key_is(k, n, "size")) {
		u->size = read_u32(s, i, len, &u->r->update_size);
	}
}

static bool read_i8(const char *s, size_t i, size_t len, int8_t *v)
{
	bool neg;
	uint32_t u;

	i = skip_ws(s, i, len);
	neg = i < len && s[i] == '-';
	if (!read_u32(s, neg ? i + 1u : i, len, &u) || u > 127u) {
		return false;
	}
	*v = neg ? (int8_t)-(int32_t)u : (int8_t)u;
	return true;
}

/* "rates": [a, b, c, d] */
static bool read_rates(const char *s, size_t i, size_t len, int8_t out[4])
{
	i = skip_ws(s, i, len);
	if (i >= len || s[i] != '[') {
		return false;
	}
	i++;
	for (int k = 0; k < 4; k++) {
		if (!read_i8(s, i, len, &out[k])) {
			return false;
		}
		i = skip_value(s, i, len);
		i = skip_ws(s, i, len);
		if (k < 3) {
			if (i >= len || s[i] != ',') {
				return false;
			}
			i++;
		}
	}
	return i < len && s[i] == ']';
}

static void research_key(const char *k, size_t n, const char *s, size_t i, size_t len, void *ctx)
{
	struct light_ci_reply *r = ctx;

	if (key_is(k, n, "capture")) {
		(void)read_u32(s, i, len, &r->capture);
	} else if (key_is(k, n, "rates")) {
		int8_t t[4];

		if (read_rates(s, i, len, t)) {
			memcpy(r->rates, t, sizeof(t));
		}
	}
}

#if defined(CONFIG_OL_LIGHT_TX)
static int hexval(char c)
{
	if (c >= '0' && c <= '9') {
		return c - '0';
	}
	if (c >= 'a' && c <= 'f') {
		return c - 'a' + 10;
	}
	if (c >= 'A' && c <= 'F') {
		return c - 'A' + 10;
	}
	return -1;
}

/* A JSON string of hex digits at i into out. Returns the byte count, or 0 (not a string, not hex,
 * odd length or longer than cap). */
static size_t read_hex(const char *s, size_t i, size_t len, uint8_t *out, size_t cap)
{
	size_t n = 0;

	i = skip_ws(s, i, len);
	if (i >= len || s[i] != '"') {
		return 0;
	}
	i++;
	while (i < len && s[i] != '"') {
		int hi, lo;

		if (i + 1u >= len || n >= cap) {
			return 0;
		}
		hi = hexval(s[i]);
		lo = hexval(s[i + 1u]);
		if (hi < 0 || lo < 0) {
			return 0;
		}
		out[n++] = (uint8_t)((hi << 4) | lo);
		i += 2u;
	}
	return i < len ? n : 0u;
}

/* "cmds": ["<hex>", ...]: the first one only. */
static void read_cmds(const char *s, size_t i, size_t len, struct light_ci_reply *r)
{
	i = skip_ws(s, i, len);
	if (i >= len || s[i] != '[') {
		return;
	}
	r->tx_cmd_len = read_hex(s, i + 1u, len, r->tx_cmd, sizeof(r->tx_cmd));
}

static void tx_key(const char *k, size_t n, const char *s, size_t i, size_t len, void *ctx)
{
	struct light_ci_reply *r = ctx;

	if (key_is(k, n, "ack")) {
		(void)read_u32(s, i, len, &r->tx_ack);
	} else if (key_is(k, n, "live")) {
		(void)read_u32(s, i, len, &r->tx_live);
	} else if (key_is(k, n, "poll")) {
		(void)read_u32(s, i, len, &r->tx_poll);
	} else if (key_is(k, n, "cmds")) {
		read_cmds(s, i, len, r);
	}
}

size_t light_ci_tx_append(char *out, size_t cap, size_t len, const struct light_ci_tx *t)
{
	struct out o = {.p = out, .cap = cap, .len = len - 1u};
	size_t i;

	if (len < 2u || len > cap || out[len - 1u] != '}') {
		return 0;
	}
	put(&o, ",\"txb\":1,\"tx\":{\"last\":%lu,\"lkb\":%lu,\"res\":[", (unsigned long)t->last,
	    (unsigned long)t->lkb);
	for (i = 0; i < t->nres && i < LIGHT_CI_TX_RES_MAX; i++) {
		const struct light_ci_tx_res *e = &t->res[i];

		put(&o, "%s[%lu,%u,%u,%u,%u,%u]", i ? "," : "", (unsigned long)e->counter, (unsigned)e->code,
		    (unsigned)e->sent, (unsigned)e->tec, (unsigned)e->rec, (unsigned)e->flags);
	}
	put(&o, "]}}");
	if (o.full) {
		out[len - 1u] = '}'; /* vsnprintf may have overwritten it: put the body back as it was */
		if (len < cap) {
			out[len] = '\0';
		}
		return 0;
	}
	return o.len;
}
#endif

static void reply_key(const char *k, size_t n, const char *s, size_t i, size_t len, void *ctx)
{
	struct light_ci_reply *r = ctx;

	if (key_is(k, n, "ack")) {
		r->has_ack = read_u32(s, i, len, &r->ack);
	} else if (key_is(k, n, "t")) {
		r->has_time = read_u32(s, i, len, &r->time);
	} else if (key_is(k, n, "research")) {
		r->research = walk(s, i, len, research_key, r);
#if defined(CONFIG_OL_LIGHT_TX)
	} else if (key_is(k, n, "tx")) {
		r->has_tx = walk(s, i, len, tx_key, r);
		if (!r->has_tx) {
			r->tx_cmd_len = 0;
		}
#endif
	} else if (key_is(k, n, "update")) {
		struct upd u = {.r = r};

		r->has_update = walk(s, i, len, update_key, &u) && u.id && u.v && u.size && r->update_size > 0u;
	}
}

bool light_ci_parse(const char *body, size_t len, struct light_ci_reply *r)
{
	memset(r, 0, sizeof(*r));
	memset(r->rates, -1, sizeof(r->rates));
	return walk(body, 0, len, reply_key, r);
}

size_t light_ci_get_head(char *out, size_t cap, const char *host, uint32_t release_id, uint32_t off, uint32_t len,
			 const char *fw_version, bool close)
{
	struct out o = {.p = out, .cap = cap};

	if (cap == 0u || len == 0u) {
		return 0;
	}
	put(&o, "GET /api/updates/file/%lu HTTP/1.1\r\nHost: %s\r\nUser-Agent: OLD/%s\r\nRange: bytes=%lu-%lu\r\n%s\r\n",
	    (unsigned long)release_id, host, fw_version, (unsigned long)off, (unsigned long)(off + len - 1u),
	    close ? "Connection: close\r\n" : "");
	return o.full ? 0u : o.len;
}

size_t light_ci_post_head(char *out, size_t cap, const char *host, const char *path_query, const char *fw_version,
			  size_t body_len, bool close)
{
	struct out o = {.p = out, .cap = cap};

	if (cap == 0u) {
		return 0;
	}
	put(&o, "POST %s HTTP/1.1\r\nHost: %s\r\nUser-Agent: OLD/%s\r\nContent-Type: application/octet-stream\r\n"
		"Content-Length: %lu\r\n%s\r\n",
	    path_query, host, fw_version, (unsigned long)body_len, close ? "Connection: close\r\n" : "");
	return o.full ? 0u : o.len;
}
