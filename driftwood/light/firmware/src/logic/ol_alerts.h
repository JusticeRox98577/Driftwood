/*
 * Device-side alerts (P3.6, D2.5): low resting voltage (warning, critical)
 * and fast drop, with 200 mV hysteresis and the alert-upload rate limit
 * (one alert upload per alert type per 6 h).
 *
 * Self-protect (alert code 3) is driven by the car state machine (events 5/6)
 * and is not evaluated here.
 */
#ifndef OL_ALERTS_H
#define OL_ALERTS_H

#include "ol_common.h"
#include "ol_settings.h"

/*
 * Fast-drop window: the highest asleep reading in the last drop_window_s
 * (at most 24 h). Kept as 5-minute buckets holding each bucket's highest
 * reading and its time, so memory is fixed whatever the measure interval.
 */
#define OL_DROP_BUCKET_S 300u
#define OL_DROP_NBUCKETS 289u /* 24 h / 5 min + 1 */

typedef struct {
	uint32_t slot;   /* up / OL_DROP_BUCKET_S of the readings in this bucket */
	uint32_t t_max;  /* uptime s of the highest reading */
	int32_t mv_max;
	bool used;
} ol_drop_bucket_t;

typedef struct {
	ol_drop_bucket_t b[OL_DROP_NBUCKETS];
} ol_dropwin_t;

void ol_dropwin_reset(ol_dropwin_t *w);
void ol_dropwin_add(ol_dropwin_t *w, uint32_t up, int32_t mv);
/* Highest reading with time in [now - window_s, now). Returns false if none. */
bool ol_dropwin_max(const ol_dropwin_t *w, uint32_t now, uint32_t window_s, int32_t *mv);

typedef struct {
	bool open[OL_ALERT_COUNT];
	int32_t drop_ref_mv;           /* reading R that opened fast_drop */
	bool upload_used[OL_ALERT_COUNT];
	uint32_t upload_up[OL_ALERT_COUNT]; /* uptime of the last alert upload per type */
	ol_dropwin_t win;
} ol_alerts_t;

typedef struct {
	uint8_t opened;   /* bit n = alert code n opened on this reading (log event 8) */
	uint8_t cleared;  /* bit n = alert code n cleared */
	uint8_t upload;   /* bit n = alert code n may trigger an upload now (rate limit passed) */
} ol_alerts_out_t;

void ol_alerts_init(ol_alerts_t *a);

/* One reading (flags as computed by the car state machine). */
void ol_alerts_step(ol_alerts_t *a, const ol_settings_t *s, uint32_t up, int32_t mv, uint8_t flags,
		    ol_alerts_out_t *out);

/* Rate limit check used by ol_alerts_step; exposed for tests. Records the upload when allowed. */
bool ol_alerts_upload_allowed(ol_alerts_t *a, int code, uint32_t up);

#endif /* OL_ALERTS_H */
