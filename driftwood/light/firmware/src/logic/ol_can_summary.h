/*
 * CAN session summary accumulators (P3.3 "session", provisional).
 *
 * One session = one period with the CAN domain on. v1 decodes no vehicle
 * signals, so kind is always 3 (awake) and the only metrics are the device's
 * own 12V min/max (registry keys 13/14) plus per-channel bus statistics.
 * The metric slots are generic so decoded signals can be added later.
 * Never stores raw frames, speed or location.
 */
#ifndef OL_CAN_SUMMARY_H
#define OL_CAN_SUMMARY_H

#include "ol_common.h"
#include "ol_proto.h"

#define OL_CAN_CHANNELS 4u
#define OL_METRIC_KEY_MAX 63u

#define OL_SESS_KIND_DRIVE 1u
#define OL_SESS_KIND_CHARGE 2u
#define OL_SESS_KIND_AWAKE 3u

#define OL_METRIC_12V_MIN 13u
#define OL_METRIC_12V_MAX 14u

typedef struct {
	uint32_t frames;
	uint32_t errors;
	uint32_t fd_frames;
	uint64_t bits;   /* estimated bits on the wire, for kbps */
} ol_bus_acc_t;

typedef struct {
	bool active;
	uint32_t sn;
	uint32_t t0_up;
	uint32_t t0_unix;    /* 0 = clock not set at the start */
	ol_bus_acc_t ch[OL_CAN_CHANNELS];
	uint64_t m_present;  /* bit k = metric key k has a value */
	int32_t m[OL_METRIC_KEY_MAX + 1u];
} ol_sess_acc_t;

void ol_sess_begin(ol_sess_acc_t *a, uint32_t sn, uint32_t up, uint32_t unix_now);

/* One received frame on channel ch (1..4). dlc_bytes = data length in bytes (0..64). */
void ol_sess_frame(ol_sess_acc_t *a, uint8_t ch, uint8_t dlc_bytes, bool fd, bool ext_id);
/* Frames counted by the controller without being read (for example its error-free message counter). */
void ol_sess_frames_counted(ol_sess_acc_t *a, uint8_t ch, uint32_t n);
void ol_sess_errors(ol_sess_acc_t *a, uint8_t ch, uint32_t n);

void ol_sess_metric_min(ol_sess_acc_t *a, uint8_t key, int32_t v);
void ol_sess_metric_max(ol_sess_acc_t *a, uint8_t key, int32_t v);
void ol_sess_metric_set(ol_sess_acc_t *a, uint8_t key, int32_t v);
/* 12V reading during the session (keys 13/14). */
void ol_sess_mv(ol_sess_acc_t *a, int32_t mv);

/*
 * Close the session and produce the summary to upload. unix_now converts the
 * start time if the clock was set during the session. Returns false if no
 * session was active.
 */
bool ol_sess_end(ol_sess_acc_t *a, uint32_t up, uint32_t unix_now, ol_session_t *out);

/* Estimated bits of one frame on the wire (stuffing not included). Exposed for tests. */
uint32_t ol_can_frame_bits(uint8_t dlc_bytes, bool fd, bool ext_id);

#endif /* OL_CAN_SUMMARY_H */
