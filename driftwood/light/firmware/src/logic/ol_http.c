#include "ol_http.h"

#include <string.h>

static size_t put_str(char *out, size_t cap, size_t pos, const char *s)
{
	size_t n = strlen(s);

	if (pos == (size_t)-1 || n > cap - pos) {
		return (size_t)-1;
	}
	memcpy(out + pos, s, n);
	return pos + n;
}

static size_t put_uint(char *out, size_t cap, size_t pos, size_t v)
{
	char tmp[24];
	size_t n = 0, i;

	do {
		tmp[n++] = (char)('0' + (v % 10u));
		v /= 10u;
	} while (v != 0u && n < sizeof(tmp));
	if (pos == (size_t)-1 || n > cap - pos) {
		return (size_t)-1;
	}
	for (i = 0; i < n; i++) {
		out[pos + i] = tmp[n - 1u - i];
	}
	return pos + n;
}

size_t ol_http_request_head(char *out, size_t cap, const char *host, const char *path, const char *fw_version,
			    size_t body_len, bool close)
{
	size_t p = 0;

	p = put_str(out, cap, p, "POST ");
	p = put_str(out, cap, p, path);
	p = put_str(out, cap, p, " HTTP/1.1\r\nHost: ");
	p = put_str(out, cap, p, host);
	p = put_str(out, cap, p, "\r\nUser-Agent: OLD/");
	p = put_str(out, cap, p, fw_version);
	p = put_str(out, cap, p, "\r\nContent-Type: " OL_HTTP_CONTENT_TYPE "\r\nContent-Length: ");
	p = put_uint(out, cap, p, body_len);
	if (close) {
		p = put_str(out, cap, p, "\r\nConnection: close");
	}
	p = put_str(out, cap, p, "\r\n\r\n");
	return p == (size_t)-1 ? 0u : p;
}

static int lower(int c)
{
	return (c >= 'A' && c <= 'Z') ? c - 'A' + 'a' : c;
}

/* Does the header line [p, p+n) start with name (case-insensitive) followed by ':'? */
static bool header_is(const uint8_t *p, size_t n, const char *name, size_t *value_off)
{
	size_t k = strlen(name), i;

	if (n <= k || p[k] != ':') {
		return false;
	}
	for (i = 0; i < k; i++) {
		if (lower(p[i]) != lower((unsigned char)name[i])) {
			return false;
		}
	}
	i = k + 1u;
	while (i < n && (p[i] == ' ' || p[i] == '\t')) {
		i++;
	}
	*value_off = i;
	return true;
}

static bool parse_dec(const uint8_t *p, size_t n, uint32_t *v)
{
	uint64_t x = 0;
	size_t i = 0;

	if (n == 0u) {
		return false;
	}
	for (; i < n && p[i] >= '0' && p[i] <= '9'; i++) {
		x = x * 10u + (uint64_t)(p[i] - '0');
		if (x > UINT32_MAX) {
			return false;
		}
	}
	if (i == 0u) {
		return false;
	}
	while (i < n && (p[i] == ' ' || p[i] == '\t')) {
		i++;
	}
	if (i != n) {
		return false;
	}
	*v = (uint32_t)x;
	return true;
}

static bool value_has(const uint8_t *p, size_t n, const char *word)
{
	size_t k = strlen(word), i, j;

	for (i = 0; i + k <= n; i++) {
		for (j = 0; j < k && lower(p[i + j]) == lower((unsigned char)word[j]); j++) {
		}
		if (j == k) {
			return true;
		}
	}
	return false;
}

/* Find "\r\n" at or after from. Returns its index or len. */
static size_t find_crlf(const uint8_t *b, size_t len, size_t from)
{
	size_t i;

	for (i = from; i + 1u < len; i++) {
		if (b[i] == '\r' && b[i + 1u] == '\n') {
			return i;
		}
	}
	return len;
}

static int hexval(uint8_t c)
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

/*
 * Decode a chunked body starting at buf[start]. Pass 0 only checks that the
 * whole body has arrived (buf untouched, so a partial response can be parsed
 * again later); pass 1 then decodes it in place.
 */
static int dechunk_pass(uint8_t *buf, size_t len, size_t start, ol_http_resp_t *r, bool write);

static int dechunk(uint8_t *buf, size_t len, size_t start, ol_http_resp_t *r)
{
	int rc = dechunk_pass(buf, len, start, r, false);

	if (rc != OL_HTTP_DONE) {
		return rc;
	}
	return dechunk_pass(buf, len, start, r, true);
}

static int dechunk_pass(uint8_t *buf, size_t len, size_t start, ol_http_resp_t *r, bool write)
{
	size_t in = start, out = start;

	for (;;) {
		size_t eol = find_crlf(buf, len, in), i;
		uint32_t sz = 0;
		bool any = false;

		if (eol >= len) {
			return OL_HTTP_MORE;
		}
		for (i = in; i < eol; i++) {
			int h = hexval(buf[i]);

			if (h < 0) {
				break; /* chunk extensions after ';' are ignored */
			}
			if (sz > (OL_HTTP_RESP_MAX >> 4)) {
				return OL_HTTP_ERROR;
			}
			sz = (sz << 4) | (uint32_t)h;
			any = true;
		}
		if (!any) {
			return OL_HTTP_ERROR;
		}
		in = eol + 2u;
		if (sz == 0u) {
			/* Last chunk; skip optional trailers up to the blank line. */
			for (;;) {
				size_t t = find_crlf(buf, len, in);

				if (t >= len) {
					return OL_HTTP_MORE;
				}
				if (t == in) {
					r->body = buf + start;
					r->body_len = out - start;
					r->consumed = t + 2u;
					return OL_HTTP_DONE;
				}
				in = t + 2u;
			}
		}
		if (sz > len - in || len - in - sz < 2u) {
			return OL_HTTP_MORE;
		}
		if (buf[in + sz] != '\r' || buf[in + sz + 1u] != '\n') {
			return OL_HTTP_ERROR;
		}
		if (write) {
			memmove(buf + out, buf + in, sz);
		}
		out += sz;
		in += sz + 2u;
	}
}

int ol_http_parse(uint8_t *buf, size_t len, bool eof, ol_http_resp_t *r)
{
	size_t line_end, pos, hdr_end = 0, vo;
	bool have_cl = false, chunked = false;
	uint32_t cl = 0, v;
	uint32_t code = 0;
	size_t i;

	memset(r, 0, sizeof(*r));
	line_end = find_crlf(buf, len, 0);
	if (line_end >= len) {
		return (eof || len >= OL_HTTP_RESP_MAX) ? OL_HTTP_ERROR : OL_HTTP_MORE;
	}
	/* "HTTP/1.x NNN reason" */
	if (line_end < 12u || memcmp(buf, "HTTP/1.", 7) != 0 || buf[8] != ' ') {
		return OL_HTTP_ERROR;
	}
	for (i = 9; i < 12u; i++) {
		if (buf[i] < '0' || buf[i] > '9') {
			return OL_HTTP_ERROR;
		}
		code = code * 10u + (uint32_t)(buf[i] - '0');
	}
	r->status = (int)code;

	pos = line_end + 2u;
	for (;;) {
		size_t e = find_crlf(buf, len, pos);

		if (e >= len) {
			return (eof || len >= OL_HTTP_RESP_MAX) ? OL_HTTP_ERROR : OL_HTTP_MORE;
		}
		if (e == pos) {
			hdr_end = e + 2u;
			break;
		}
		if (header_is(buf + pos, e - pos, "content-length", &vo)) {
			if (!parse_dec(buf + pos + vo, e - pos - vo, &cl)) {
				return OL_HTTP_ERROR;
			}
			have_cl = true;
		} else if (header_is(buf + pos, e - pos, "retry-after", &vo)) {
			if (parse_dec(buf + pos + vo, e - pos - vo, &v)) {
				r->has_retry_after = true;
				r->retry_after = v;
			}
		} else if (header_is(buf + pos, e - pos, "transfer-encoding", &vo)) {
			chunked = value_has(buf + pos + vo, e - pos - vo, "chunked");
		} else if (header_is(buf + pos, e - pos, "connection", &vo)) {
			r->conn_close = value_has(buf + pos + vo, e - pos - vo, "close");
		}
		pos = e + 2u;
	}

	if (chunked) {
		int rc = dechunk(buf, len, hdr_end, r);

		if (rc == OL_HTTP_MORE && (eof || len >= OL_HTTP_RESP_MAX)) {
			return OL_HTTP_ERROR;
		}
		return rc;
	}
	if (have_cl) {
		if (cl > OL_HTTP_RESP_MAX) {
			return OL_HTTP_ERROR;
		}
		if (len - hdr_end < cl) {
			return eof ? OL_HTTP_ERROR : OL_HTTP_MORE;
		}
		r->body = buf + hdr_end;
		r->body_len = cl;
		r->consumed = hdr_end + cl;
		return OL_HTTP_DONE;
	}
	/* No length: 204/304/1xx have no body, else the body ends at close. */
	if (code == 204u || code == 304u || code < 200u) {
		r->body = buf + hdr_end;
		r->body_len = 0;
		r->consumed = hdr_end;
		return OL_HTTP_DONE;
	}
	if (!eof) {
		return len >= OL_HTTP_RESP_MAX ? OL_HTTP_ERROR : OL_HTTP_MORE;
	}
	r->body = buf + hdr_end;
	r->body_len = len - hdr_end;
	r->consumed = len;
	r->conn_close = true;
	return OL_HTTP_DONE;
}
