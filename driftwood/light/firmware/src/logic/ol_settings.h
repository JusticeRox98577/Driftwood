/*
 * Settings document (P3.5): defaults, limits, clamp and apply.
 *
 * The device clamps every value it receives, even though the server already
 * checked it, and reports which keys it clamped (event 7, v2 = clamp mask,
 * bit n = settings key n).
 */
#ifndef OL_SETTINGS_H
#define OL_SETTINGS_H

#include "ol_common.h"

/* Settings keys (P3.5). */
enum {
	OL_SK_VERSION = 0,
	OL_SK_MEASURE_ASLEEP = 1,
	OL_SK_MEASURE_AWAKE = 2,
	OL_SK_UPLOAD_ASLEEP = 3,
	OL_SK_UPLOAD_AWAKE = 4,
	OL_SK_LOW_WARN = 5,
	OL_SK_LOW_CRIT = 6,
	OL_SK_PROTECT = 7,
	OL_SK_DROP_MV = 8,
	OL_SK_DROP_WINDOW = 9,
	OL_SK_AWAKE_MV = 10,
	OL_SK_OFFSET = 11,
	OL_SK_BUDGET_KB = 12,
	OL_SK_TRIM_REF = 13,
	OL_SK_COUNT = 14
};

typedef struct {
	uint32_t version;          /* 0 = firmware defaults */
	uint32_t measure_asleep_s; /* 60..3600 */
	uint32_t measure_awake_s;  /* 60..900 */
	uint32_t upload_asleep_s;  /* one of 3600, 7200, 14400, 21600, 43200, 86400 */
	uint32_t upload_awake_s;   /* 300..3600 */
	int32_t low_warn_mv;       /* 11000..13000 */
	int32_t low_crit_mv;       /* 10500..12500 and < low_warn_mv */
	int32_t protect_mv;        /* 11000..12000 */
	int32_t drop_mv;           /* 100..1000 */
	uint32_t drop_window_s;    /* 3600..86400 */
	int32_t awake_mv;          /* 12800..13800 */
	int32_t offset_mv;         /* -200..200 */
	uint32_t budget_kb;        /* 500..20000 */
	bool has_trim_ref;         /* key 13, consumed once applied */
	uint32_t trim_ref_t;       /* Unix s */
	int32_t trim_ref_mv;       /* 10500..15000 */
} ol_settings_t;

/* A settings document as decoded from CBOR, before any check. */
typedef struct {
	uint32_t present;         /* bit n = key n was in the document */
	int64_t v[OL_SK_TRIM_REF]; /* keys 0..12 */
	bool trim_shape_ok;        /* key 13 was a 2-element array of integers */
	int64_t trim_t;
	int64_t trim_mv;
} ol_settings_raw_t;

/* Firmware defaults (version 0). */
void ol_settings_defaults(ol_settings_t *s);

/*
 * Build a settings struct from a received document.
 * Missing keys take the firmware default (not counted as clamped).
 * Returns 0 and fills *out and *clamp_mask, or -1 if the version is missing
 * or not a valid uint32 (the document is then ignored).
 */
int ol_settings_from_raw(const ol_settings_raw_t *raw, ol_settings_t *out, uint32_t *clamp_mask);

/* Re-check a stored struct (for example one loaded from flash). Returns the clamp mask. */
uint32_t ol_settings_clamp(ol_settings_t *s);

/* Nearest allowed asleep upload interval (ties go to the longer interval). */
uint32_t ol_settings_nearest_upload_asleep(int64_t seconds);

/*
 * Offset trim (P3.5 step 5). reading_mv is the stored (calibrated and trimmed
 * with cur_offset_mv) resting reading nearest to the reference time.
 * Returns the event 13 v2 code: 0 applied, 2 clamped to +-200 mV.
 */
int ol_trim_compute(int32_t cur_offset_mv, int32_t ref_mv, int32_t reading_mv, int32_t *new_offset_mv);

#define OL_TRIM_APPLIED 0
#define OL_TRIM_NO_READING 1
#define OL_TRIM_CLAMPED 2
#define OL_TRIM_WINDOW_S 600u /* resting reading within 10 min of the reference */

#endif /* OL_SETTINGS_H */
