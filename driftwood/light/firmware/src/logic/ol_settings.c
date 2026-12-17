#include "ol_settings.h"

typedef struct {
	int64_t lo;
	int64_t hi;
	int64_t def;
} ol_range_t;

/* Limits and defaults per key (P3.5). Keys 0, 3 and 13 have special rules. */
static const ol_range_t k_range[OL_SK_TRIM_REF] = {
	{0, 0, 0},              /* 0 version: special */
	{60, 3600, 300},        /* 1 measure asleep, s */
	{60, 900, 60},          /* 2 measure awake, s */
	{3600, 86400, 14400},   /* 3 upload asleep, s: nearest of a set */
	{300, 3600, 900},       /* 4 upload awake, s */
	{11000, 13000, 12200},  /* 5 low warn, mV */
	{10500, 12500, 11800},  /* 6 low crit, mV, and below key 5 */
	{11000, 12000, 11600},  /* 7 self-protect cutoff, mV */
	{100, 1000, 300},       /* 8 fast drop size, mV */
	{3600, 86400, 21600},   /* 9 fast drop window, s */
	{12800, 13800, 13000},  /* 10 car-awake threshold, mV */
	{-200, 200, 0},         /* 11 offset trim, mV */
	{500, 20000, 3000},     /* 12 monthly data budget, kB */
};

#define OL_TRIM_MV_LO 10500
#define OL_TRIM_MV_HI 15000

static const uint32_t k_upload_asleep_set[] = {3600u, 7200u, 14400u, 21600u, 43200u, 86400u};

/*
 * Safety relations the state machine relies on: self-protect (and its resume
 * level) is always below the car-awake threshold, so PROTECT and AWAKE can
 * never both apply to one reading.
 */
OL_STATIC_ASSERT(12000 + OL_PROTECT_RESUME_MV < 12800, protect_below_awake);
OL_STATIC_ASSERT(OL_OV_GUARD_MV > 13800, ov_guard_above_awake);

static int64_t clamp64(int64_t v, int64_t lo, int64_t hi)
{
	if (v < lo) {
		return lo;
	}
	if (v > hi) {
		return hi;
	}
	return v;
}

void ol_settings_defaults(ol_settings_t *s)
{
	s->version = 0;
	s->measure_asleep_s = (uint32_t)k_range[OL_SK_MEASURE_ASLEEP].def;
	s->measure_awake_s = (uint32_t)k_range[OL_SK_MEASURE_AWAKE].def;
	s->upload_asleep_s = (uint32_t)k_range[OL_SK_UPLOAD_ASLEEP].def;
	s->upload_awake_s = (uint32_t)k_range[OL_SK_UPLOAD_AWAKE].def;
	s->low_warn_mv = (int32_t)k_range[OL_SK_LOW_WARN].def;
	s->low_crit_mv = (int32_t)k_range[OL_SK_LOW_CRIT].def;
	s->protect_mv = (int32_t)k_range[OL_SK_PROTECT].def;
	s->drop_mv = (int32_t)k_range[OL_SK_DROP_MV].def;
	s->drop_window_s = (uint32_t)k_range[OL_SK_DROP_WINDOW].def;
	s->awake_mv = (int32_t)k_range[OL_SK_AWAKE_MV].def;
	s->offset_mv = (int32_t)k_range[OL_SK_OFFSET].def;
	s->budget_kb = (uint32_t)k_range[OL_SK_BUDGET_KB].def;
	s->has_trim_ref = false;
	s->trim_ref_t = 0;
	s->trim_ref_mv = 0;
}

uint32_t ol_settings_nearest_upload_asleep(int64_t seconds)
{
	uint32_t best = k_upload_asleep_set[0];
	int64_t best_d = -1;
	size_t i;

	for (i = 0; i < OL_ARRAY_LEN(k_upload_asleep_set); i++) {
		int64_t d = seconds - (int64_t)k_upload_asleep_set[i];

		if (d < 0) {
			d = -d;
		}
		/* "<=" so that a tie goes to the later (longer) interval. */
		if (best_d < 0 || d <= best_d) {
			best_d = d;
			best = k_upload_asleep_set[i];
		}
	}
	return best;
}

/* Clamp all keys 1..12 given as int64 and write them to *s. Returns the clamp mask. */
static uint32_t apply_values(const int64_t v[OL_SK_TRIM_REF], ol_settings_t *s)
{
	uint32_t mask = 0;
	int64_t c[OL_SK_TRIM_REF];
	int k;

	for (k = 1; k < OL_SK_TRIM_REF; k++) {
		if (k == OL_SK_UPLOAD_ASLEEP) {
			c[k] = (int64_t)ol_settings_nearest_upload_asleep(v[k]);
		} else {
			c[k] = clamp64(v[k], k_range[k].lo, k_range[k].hi);
		}
		if (c[k] != v[k]) {
			mask |= 1u << k;
		}
	}
	/* Key 6 must be below key 5, else key 5 - 100 (P3.5). */
	if (c[OL_SK_LOW_CRIT] >= c[OL_SK_LOW_WARN]) {
		c[OL_SK_LOW_CRIT] = c[OL_SK_LOW_WARN] - 100;
		mask |= 1u << OL_SK_LOW_CRIT;
	}

	s->measure_asleep_s = (uint32_t)c[OL_SK_MEASURE_ASLEEP];
	s->measure_awake_s = (uint32_t)c[OL_SK_MEASURE_AWAKE];
	s->upload_asleep_s = (uint32_t)c[OL_SK_UPLOAD_ASLEEP];
	s->upload_awake_s = (uint32_t)c[OL_SK_UPLOAD_AWAKE];
	s->low_warn_mv = (int32_t)c[OL_SK_LOW_WARN];
	s->low_crit_mv = (int32_t)c[OL_SK_LOW_CRIT];
	s->protect_mv = (int32_t)c[OL_SK_PROTECT];
	s->drop_mv = (int32_t)c[OL_SK_DROP_MV];
	s->drop_window_s = (uint32_t)c[OL_SK_DROP_WINDOW];
	s->awake_mv = (int32_t)c[OL_SK_AWAKE_MV];
	s->offset_mv = (int32_t)c[OL_SK_OFFSET];
	s->budget_kb = (uint32_t)c[OL_SK_BUDGET_KB];
	return mask;
}

int ol_settings_from_raw(const ol_settings_raw_t *raw, ol_settings_t *out, uint32_t *clamp_mask)
{
	int64_t v[OL_SK_TRIM_REF];
	uint32_t mask;
	int k;

	if ((raw->present & 1u) == 0 || raw->v[OL_SK_VERSION] < 0 ||
	    raw->v[OL_SK_VERSION] > (int64_t)UINT32_MAX) {
		return -1;
	}
	for (k = 1; k < OL_SK_TRIM_REF; k++) {
		v[k] = (raw->present & (1u << k)) ? raw->v[k] : k_range[k].def;
	}
	v[0] = 0;
	mask = apply_values(v, out);
	out->version = (uint32_t)raw->v[OL_SK_VERSION];

	out->has_trim_ref = false;
	out->trim_ref_t = 0;
	out->trim_ref_mv = 0;
	if (raw->present & (1u << OL_SK_TRIM_REF)) {
		if (!raw->trim_shape_ok || raw->trim_t <= 0 || raw->trim_t > (int64_t)UINT32_MAX) {
			/* Unusable reference: dropped, reported as clamped. */
			mask |= 1u << OL_SK_TRIM_REF;
		} else {
			int64_t mv = clamp64(raw->trim_mv, OL_TRIM_MV_LO, OL_TRIM_MV_HI);

			if (mv != raw->trim_mv) {
				mask |= 1u << OL_SK_TRIM_REF;
			}
			out->has_trim_ref = true;
			out->trim_ref_t = (uint32_t)raw->trim_t;
			out->trim_ref_mv = (int32_t)mv;
		}
	}
	*clamp_mask = mask;
	return 0;
}

uint32_t ol_settings_clamp(ol_settings_t *s)
{
	int64_t v[OL_SK_TRIM_REF];
	uint32_t mask;

	v[0] = 0;
	v[OL_SK_MEASURE_ASLEEP] = s->measure_asleep_s;
	v[OL_SK_MEASURE_AWAKE] = s->measure_awake_s;
	v[OL_SK_UPLOAD_ASLEEP] = s->upload_asleep_s;
	v[OL_SK_UPLOAD_AWAKE] = s->upload_awake_s;
	v[OL_SK_LOW_WARN] = s->low_warn_mv;
	v[OL_SK_LOW_CRIT] = s->low_crit_mv;
	v[OL_SK_PROTECT] = s->protect_mv;
	v[OL_SK_DROP_MV] = s->drop_mv;
	v[OL_SK_DROP_WINDOW] = s->drop_window_s;
	v[OL_SK_AWAKE_MV] = s->awake_mv;
	v[OL_SK_OFFSET] = s->offset_mv;
	v[OL_SK_BUDGET_KB] = s->budget_kb;
	mask = apply_values(v, s);
	if (s->has_trim_ref) {
		int64_t mv = clamp64(s->trim_ref_mv, OL_TRIM_MV_LO, OL_TRIM_MV_HI);

		if (mv != s->trim_ref_mv) {
			mask |= 1u << OL_SK_TRIM_REF;
			s->trim_ref_mv = (int32_t)mv;
		}
	}
	return mask;
}

int ol_trim_compute(int32_t cur_offset_mv, int32_t ref_mv, int32_t reading_mv, int32_t *new_offset_mv)
{
	/* reading = calibrated + cur_offset, so the untrimmed value is reading - cur_offset. */
	int64_t want = (int64_t)ref_mv - ((int64_t)reading_mv - (int64_t)cur_offset_mv);
	int64_t got = clamp64(want, k_range[OL_SK_OFFSET].lo, k_range[OL_SK_OFFSET].hi);

	*new_offset_mv = (int32_t)got;
	return got == want ? OL_TRIM_APPLIED : OL_TRIM_CLAMPED;
}
