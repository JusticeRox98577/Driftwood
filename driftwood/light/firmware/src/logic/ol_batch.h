/*
 * Upload batching (P3.3 segments, P3.10 sizes, P8 caps): decide how many
 * events, sessions and readings go into one frame without passing the byte
 * budget, and split readings into segments.
 *
 * A new segment starts when the flags change, the step changes, a reading is
 * off schedule, or a record number is missing (torn flash record).
 * Sizes are computed exactly, not estimated.
 */
#ifndef OL_BATCH_H
#define OL_BATCH_H

#include "ol_proto.h"

typedef struct {
	size_t max_body;     /* bytes for the body: frame max minus OL_FRAME_ENV_MAX */
	size_t max_readings; /* <= OL_MAX_READINGS */
	size_t max_events;   /* <= OL_MAX_EVENTS */
	size_t max_sessions; /* <= OL_MAX_SESSIONS */
} ol_batch_limits_t;

/* Body budget for a frame limit (for example OL_FRAME_MAX, halved after 413). */
size_t ol_batch_body_budget(size_t frame_max);

/*
 * Plan segments over a prefix of rd[0..n). Returns how many readings fit.
 * *bytes is the exact encoded size of the readings entry (key 7 included),
 * 0 when nothing fits.
 */
size_t ol_batch_plan_readings(const ol_rd_t *rd, size_t n, size_t budget, size_t max_readings, ol_seg_t *seg,
			      size_t seg_cap, size_t *nseg, size_t *bytes);

/*
 * Fill b (now/up/boot/why/status/hello already set) with as many of the
 * given events, sessions and readings (all oldest first) as fit, in that
 * order of priority. Returns the encoded body size, or 0 if even the fixed
 * part does not fit. *nrd_used is the number of readings included.
 */
size_t ol_batch_fill(ol_up_body_t *b, const ol_batch_limits_t *lim, const ol_event_t *ev, size_t nev,
		     const ol_session_t *ss, size_t nss, const ol_rd_t *rd, size_t nrd, ol_seg_t *seg, size_t seg_cap,
		     size_t *nrd_used);

/*
 * Answers 400 (bad request) and 413 (too large) per P4.1, so that one field
 * the server refuses can never stop every upload (the same frame would
 * otherwise be rebuilt at every slot):
 *
 *   413, or 400 on a frame above OL_BATCH_FRAME_MIN: halve the frame size.
 *   400 on a frame of at most OL_BATCH_FRAME_MIN: the next frame is status
 *     only (no hello, no readings, events or sessions).
 *       400 again: the status itself is refused. Nothing can be dropped, so
 *         keep sending status-only frames (no data is ever thrown away for
 *         a server that refuses everything).
 *       200: send the oldest records at the smallest size, without hello.
 *         200: the hello was the problem (OL_BR_DROP_HELLO: stop sending it
 *              this boot).
 *         400: the oldest records are the problem (OL_BR_SKIP_BATCH: free
 *              that frame's records without upload and log event 12).
 *   200 in normal mode: back to full-size frames.
 * Each step is one frame; a 400 never causes an immediate retry (the
 * scheduler waits for the next slot).
 */
#define OL_BATCH_FRAME_MIN 1024u

typedef enum {
	OL_FM_NORMAL = 0,      /* hello when due, records, up to frame_max */
	OL_FM_STATUS_ONLY = 1, /* no hello, no records */
	OL_FM_NO_HELLO = 2     /* records at the smallest size, no hello */
} ol_frame_mode_t;

typedef enum { OL_BR_NONE = 0, OL_BR_DROP_HELLO = 1, OL_BR_SKIP_BATCH = 2 } ol_badreq_act_t;

typedef struct {
	size_t frame_max;      /* largest frame to build, OL_BATCH_FRAME_MIN .. OL_FRAME_MAX */
	ol_frame_mode_t mode;
	bool suspect_hello;    /* the frame that started the probe carried hello */
} ol_badreq_t;

void ol_badreq_init(ol_badreq_t *r);

/*
 * The server's answer to a frame built in r->mode: frame_len bytes,
 * had_hello, had_content (readings, events or sessions). Updates r and says
 * what the caller must do.
 */
ol_badreq_act_t ol_badreq_answer(ol_badreq_t *r, int http_status, size_t frame_len, bool had_hello,
				 bool had_content);

#endif /* OL_BATCH_H */
