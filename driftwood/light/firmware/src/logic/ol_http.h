/*
 * The small HTTP/1.1 subset the device needs for POST /device/v1/ingest (P1.5).
 *
 * Request headers are exactly: Host, User-Agent: OLD/<fw>, Content-Type:
 * application/cbor, Content-Length, and Connection: close on the last frame
 * of a check-in (frames before it keep the connection open, so one TLS
 * connection carries up to 4 frames).
 */
#ifndef OL_HTTP_H
#define OL_HTTP_H

#include "ol_common.h"

/* Both can be set by the build (the Nova firmware's Light build posts JSON to /api/box/checkin). */
#ifndef OL_HTTP_PATH_INGEST
#define OL_HTTP_PATH_INGEST "/device/v1/ingest"
#endif
#ifndef OL_HTTP_CONTENT_TYPE
#define OL_HTTP_CONTENT_TYPE "application/cbor"
#endif
#define OL_HTTP_RESP_MAX 4096u /* a check-in answer, headers + body; Cloudflare headers are a few hundred bytes */

/* Writes the request head (status line + headers + blank line). Returns its length or 0 if cap is too small. */
size_t ol_http_request_head(char *out, size_t cap, const char *host, const char *path, const char *fw_version,
			    size_t body_len, bool close);

typedef struct {
	int status;
	bool has_retry_after;
	uint32_t retry_after;
	bool conn_close;
	const uint8_t *body;
	size_t body_len;
	size_t consumed; /* bytes of buf used by this response */
} ol_http_resp_t;

enum { OL_HTTP_ERROR = -1, OL_HTTP_MORE = 0, OL_HTTP_DONE = 1 };

/*
 * Parse a response held in buf[0..len) of a buffer of cap bytes. eof = the peer closed the connection.
 * A response that can't fit in cap bytes is OL_HTTP_ERROR.
 * Handles Content-Length, chunked transfer coding (decoded in place, so buf
 * is modified) and close-delimited bodies.
 */
int ol_http_parse(uint8_t *buf, size_t len, size_t cap, bool eof, ol_http_resp_t *r);

#endif /* OL_HTTP_H */
