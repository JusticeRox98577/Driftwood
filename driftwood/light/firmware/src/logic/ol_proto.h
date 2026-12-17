/*
 * Device <-> server frames (P2.2, P3.2-P3.4).
 *
 *   frame = [v: 1, did: bstr .size 8, seq: uint, body: bstr, mac: bstr .size 16]
 *   mac   = HMAC-SHA256(K_dev, LABEL || did || seq_be32 || body)[0..16]
 *
 * The MAC itself is computed by a callback, so the key never leaves the
 * device's protected storage (PSA/TF-M on the nRF9151; a reference HMAC in
 * the host tests).
 */
#ifndef OL_PROTO_H
#define OL_PROTO_H

#include "ol_cbor.h"
#include "ol_common.h"
#include "ol_settings.h"

#define OL_PROTO_VERSION 1u
#define OL_DID_LEN 8u
#define OL_MAC_LEN 16u
#define OL_FRAME_MAX 8192u        /* P4.1: at most 8,192 bytes per uplink frame (HTTPS) */
#define OL_FRAME_MAX_FALLBACK 1000u /* P1.4: 1NCE CoAP fallback */
/* Envelope bytes around the body: 85 01 48 <8> seq(<=5) bstr-head(<=3) ... 50 <16> */
#define OL_FRAME_ENV_MAX (3u + OL_DID_LEN + 5u + 3u + 1u + OL_MAC_LEN)
/* Content caps the server enforces (P8). */
#define OL_MAX_SEGMENTS 64u
#define OL_MAX_READINGS 3000u
#define OL_MAX_EVENTS 256u
#define OL_MAX_SESSIONS 32u
#define OL_MAX_METRICS 64u
#define OL_MAX_STR 32u
#define OL_ICCID_MAX 22u          /* hello key 4: digits only (the server refuses anything else) */
#define OL_SEG_STEP_MAX 86400u    /* the server refuses a segment step above one day */

extern const uint8_t OL_LABEL_UP[6];   /* "OLv1up" */
extern const uint8_t OL_LABEL_DOWN[6]; /* "OLv1dn" */

/* Computes the 16-byte truncated MAC. Returns 0 on success. */
typedef int (*ol_mac_fn)(void *ctx, const uint8_t label[6], const uint8_t did[OL_DID_LEN], uint32_t seq,
			 const uint8_t *body, size_t body_len, uint8_t mac[OL_MAC_LEN]);

/* A 12V reading ready to send. */
typedef struct {
	uint32_t rn;  /* record number */
	uint32_t t;   /* Unix s, or seconds since boot when fl has OL_FL_NOCLOCK */
	uint16_t mv;  /* 0 when OL_FL_SKIPPED */
	uint8_t fl;
} ol_rd_t;

/* A run of readings sent as one segment: rd[start .. start + count - 1]. */
typedef struct {
	uint32_t start;
	uint32_t count;
	uint32_t step;
} ol_seg_t;

typedef struct {
	uint32_t ern;
	uint32_t t;   /* Unix s, 0 = unknown (clock never set in that boot) */
	uint8_t type;
	uint8_t nv;   /* 0, 1 or 2 values */
	int32_t v1;
	int32_t v2;
} ol_event_t;

#define OL_SESS_BUS_MAX 4u
typedef struct {
	uint8_t ch;
	uint32_t frames;
	uint32_t err;
	uint32_t fd;
	uint32_t kbps;
} ol_bus_row_t;

#define OL_SESS_METRICS_MAX 16u
typedef struct {
	uint32_t sn;
	uint8_t kind;  /* 1 drive, 2 charge, 3 awake */
	uint32_t t0;
	uint32_t t1;
	uint8_t nm;                         /* metrics, keys strictly ascending */
	uint8_t mkey[OL_SESS_METRICS_MAX];
	int32_t mval[OL_SESS_METRICS_MAX];
	uint8_t nbus;
	ol_bus_row_t bus[OL_SESS_BUS_MAX];
} ol_session_t;

typedef struct {
	uint8_t fw[3];
	uint32_t fwb;
	uint32_t sv;
	int32_t rsrp;
	int32_t tmp;
	uint32_t kb;
	uint32_t pend;
	uint32_t fails;
	uint32_t mode;
} ol_status_t;

typedef struct {
	uint32_t hw_rev;
	uint32_t variant;
	char modem_fw[OL_MAX_STR + 1];
	char iccid[OL_MAX_STR + 1];
	uint32_t reset_reason;
	bool has_cal;
	int32_t cal_gain_ppm;
	int32_t cal_offset_uv;
	uint32_t cal_t;
	uint32_t ring_cap;
	uint32_t features;
	uint32_t epoch;
} ol_hello_t;

typedef struct {
	uint32_t now;  /* Unix s, 0 = clock not set */
	uint32_t up;
	uint32_t boot;
	uint8_t why;
	const ol_status_t *status;
	const ol_hello_t *hello; /* NULL = none */
	const ol_rd_t *rd;
	const ol_seg_t *seg;
	size_t nseg;
	const ol_event_t *ev;
	size_t nev;
	const ol_session_t *ss;
	size_t nss;
} ol_up_body_t;

/*
 * The digits of an ICCID as the modem reports it, at most OL_ICCID_MAX. Drops
 * everything else, for example the 'F' filler that pads a 19-digit ICCID in
 * AT%XICCID. out gets a terminated string; returns its length.
 */
size_t ol_iccid_digits(const char *in, char out[OL_ICCID_MAX + 1]);

/* in as printable ASCII (0x20..0x7E), at most max characters; other bytes are dropped. Returns the length. */
size_t ol_text_clean(const char *in, char *out, size_t max);

/* Encode an up-body. With out == NULL only the size is computed. Returns the size, or 0 if it did not fit. */
size_t ol_up_body_encode(const ol_up_body_t *b, uint8_t *out, size_t cap);

/* Encoded sizes of single items (for batch planning). */
size_t ol_event_size(const ol_event_t *e);
size_t ol_session_size(const ol_session_t *s);

/*
 * Build an uplink frame around a body. The body may already sit inside out
 * (it is moved into place). Returns the frame length, or 0 on error.
 */
size_t ol_frame_build(uint8_t *out, size_t cap, const uint8_t did[OL_DID_LEN], uint32_t seq, const uint8_t *body,
		      size_t body_len, ol_mac_fn mac, void *ctx);

/* Parsed down-body (P3.4). */
typedef struct {
	bool has_time;
	uint32_t server_time;
	bool has_ack_rn;
	uint32_t ack_rn;
	bool has_ack_ern;
	uint32_t ack_ern;
	bool has_ack_sn;
	uint32_t ack_sn;
	bool has_claimed;
	bool claimed;
	bool has_settings;
	ol_settings_raw_t settings;
	bool wipe;
	bool has_seq_floor;
	uint32_t seq_floor;
	bool has_retry_after;
	uint32_t retry_after;
	bool cmd_present; /* key 20 seen and ignored (event 15) */
} ol_down_t;

enum {
	OL_DOWN_OK = 0,
	OL_DOWN_MALFORMED = -1,
	OL_DOWN_WRONG_DEVICE = -2,
	OL_DOWN_BAD_MAC = -3,
	OL_DOWN_REPLAY = -4,
	OL_DOWN_BAD_BODY = -5
};

/*
 * Verify and parse a downlink frame: envelope, device ID, MAC ("OLv1dn"),
 * dseq > last_dseq, then the body. On OL_DOWN_OK *dseq is the new counter
 * (store it). Key 20 (command envelope) is skipped without being interpreted.
 */
int ol_down_parse(const uint8_t *f, size_t n, const uint8_t did[OL_DID_LEN], uint32_t last_dseq, ol_mac_fn mac,
		  void *ctx, uint32_t *dseq, ol_down_t *down);

/* Parse only a down-body (exposed for tests). */
int ol_down_body_parse(const uint8_t *body, size_t n, ol_down_t *down);

/* Constant-time comparison. */
bool ol_ct_equal(const uint8_t *a, const uint8_t *b, size_t n);

#endif /* OL_PROTO_H */
