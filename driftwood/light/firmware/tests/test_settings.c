#include "ol_settings.h"
#include "ol_test.h"

static void raw_full(ol_settings_raw_t *r)
{
	/* The settings document of protocol test vector 2 (P3.9). */
	static const int64_t v[13] = {4, 300, 60, 14400, 900, 12200, 11800, 11600, 300, 21600, 13000, 0, 3000};
	int k;

	memset(r, 0, sizeof(*r));
	for (k = 0; k < 13; k++) {
		r->v[k] = v[k];
		r->present |= 1u << k;
	}
}

void test_settings(void)
{
	ol_settings_t s;
	ol_settings_raw_t r;
	uint32_t mask = 0xffffffffu;
	int32_t off;

	/* Defaults (P3.5 table) */
	ol_settings_defaults(&s);
	CHECK_EQ(s.version, 0);
	CHECK_EQ(s.measure_asleep_s, 300);
	CHECK_EQ(s.measure_awake_s, 60);
	CHECK_EQ(s.upload_asleep_s, 14400);
	CHECK_EQ(s.upload_awake_s, 900);
	CHECK_EQ(s.low_warn_mv, 12200);
	CHECK_EQ(s.low_crit_mv, 11800);
	CHECK_EQ(s.protect_mv, 11600);
	CHECK_EQ(s.drop_mv, 300);
	CHECK_EQ(s.drop_window_s, 21600);
	CHECK_EQ(s.awake_mv, 13000);
	CHECK_EQ(s.offset_mv, 0);
	CHECK_EQ(s.budget_kb, 3000);
	CHECK(!s.has_trim_ref);
	CHECK_EQ(ol_settings_clamp(&s), 0);

	/* A valid full document applies unchanged. */
	raw_full(&r);
	CHECK_EQ(ol_settings_from_raw(&r, &s, &mask), 0);
	CHECK_EQ(mask, 0);
	CHECK_EQ(s.version, 4);
	CHECK_EQ(s.upload_asleep_s, 14400);

	/* Out of range values are clamped and reported, bit n = key n. */
	raw_full(&r);
	r.v[1] = 30;          /* -> 60 */
	r.v[2] = 5000;        /* -> 900 */
	r.v[3] = 10000;       /* nearest allowed: 7200 */
	r.v[4] = 10;          /* -> 300 */
	r.v[5] = 14000;       /* -> 13000 */
	r.v[7] = -5;          /* -> 11000 */
	r.v[9] = 999999;      /* -> 86400 */
	r.v[10] = 20000;      /* -> 13800 */
	r.v[11] = 500;        /* -> 200 */
	r.v[12] = -1;         /* -> 500 */
	CHECK_EQ(ol_settings_from_raw(&r, &s, &mask), 0);
	CHECK_EQ(mask, (1u << 1) | (1u << 2) | (1u << 3) | (1u << 4) | (1u << 5) | (1u << 7) | (1u << 9) |
			       (1u << 10) | (1u << 11) | (1u << 12));
	CHECK_EQ(s.measure_asleep_s, 60);
	CHECK_EQ(s.measure_awake_s, 900);
	CHECK_EQ(s.upload_asleep_s, 7200);
	CHECK_EQ(s.upload_awake_s, 300);
	CHECK_EQ(s.low_warn_mv, 13000);
	CHECK_EQ(s.protect_mv, 11000);
	CHECK_EQ(s.drop_window_s, 86400);
	CHECK_EQ(s.awake_mv, 13800);
	CHECK_EQ(s.offset_mv, 200);
	CHECK_EQ(s.budget_kb, 500);
	CHECK_EQ(ol_settings_clamp(&s), 0); /* a clamped document is stable */

	/* Upload interval: nearest allowed value, a tie goes to the longer interval. */
	CHECK_EQ(ol_settings_nearest_upload_asleep(10800), 14400);
	CHECK_EQ(ol_settings_nearest_upload_asleep(1), 3600);
	CHECK_EQ(ol_settings_nearest_upload_asleep(-100), 3600);
	CHECK_EQ(ol_settings_nearest_upload_asleep(1000000), 86400);
	CHECK_EQ(ol_settings_nearest_upload_asleep(43200), 43200);

	/* Critical must be below warning, else warning - 100. */
	raw_full(&r);
	r.v[5] = 12000;
	r.v[6] = 12400;
	CHECK_EQ(ol_settings_from_raw(&r, &s, &mask), 0);
	CHECK_EQ(s.low_crit_mv, 11900);
	CHECK_EQ(mask, 1u << 6);
	raw_full(&r);
	r.v[5] = 11000;
	r.v[6] = 11000; /* equal is not below */
	CHECK_EQ(ol_settings_from_raw(&r, &s, &mask), 0);
	CHECK_EQ(s.low_crit_mv, 10900);
	CHECK(s.low_crit_mv >= 10500);

	/* Missing keys take defaults and are not "clamped". */
	memset(&r, 0, sizeof(r));
	r.present = 1u;
	r.v[0] = 9;
	CHECK_EQ(ol_settings_from_raw(&r, &s, &mask), 0);
	CHECK_EQ(mask, 0);
	CHECK_EQ(s.version, 9);
	CHECK_EQ(s.upload_asleep_s, 14400);

	/* No usable version: the document is ignored. */
	memset(&r, 0, sizeof(r));
	CHECK_EQ(ol_settings_from_raw(&r, &s, &mask), -1);
	r.present = 1u;
	r.v[0] = -1;
	CHECK_EQ(ol_settings_from_raw(&r, &s, &mask), -1);
	r.v[0] = (int64_t)UINT32_MAX + 1;
	CHECK_EQ(ol_settings_from_raw(&r, &s, &mask), -1);

	/* Trim reference (key 13). */
	raw_full(&r);
	r.present |= 1u << 13;
	r.trim_shape_ok = true;
	r.trim_t = 1795000000;
	r.trim_mv = 12610;
	CHECK_EQ(ol_settings_from_raw(&r, &s, &mask), 0);
	CHECK_EQ(mask, 0);
	CHECK(s.has_trim_ref);
	CHECK_EQ(s.trim_ref_t, 1795000000u);
	CHECK_EQ(s.trim_ref_mv, 12610);
	r.trim_mv = 20000;
	CHECK_EQ(ol_settings_from_raw(&r, &s, &mask), 0);
	CHECK_EQ(mask, 1u << 13);
	CHECK_EQ(s.trim_ref_mv, 15000);
	r.trim_shape_ok = false;
	CHECK_EQ(ol_settings_from_raw(&r, &s, &mask), 0);
	CHECK_EQ(mask, 1u << 13);
	CHECK(!s.has_trim_ref);

	/* Offset trim: offset = reference - untrimmed reading, clamped to +-200. */
	CHECK_EQ(ol_trim_compute(0, 12600, 12480, &off), OL_TRIM_APPLIED);
	CHECK_EQ(off, 120);
	CHECK_EQ(ol_trim_compute(50, 12600, 12530, &off), OL_TRIM_APPLIED); /* stored reading already had +50 */
	CHECK_EQ(off, 120);
	CHECK_EQ(ol_trim_compute(0, 13000, 12480, &off), OL_TRIM_CLAMPED);
	CHECK_EQ(off, 200);
	CHECK_EQ(ol_trim_compute(0, 12000, 12480, &off), OL_TRIM_CLAMPED);
	CHECK_EQ(off, -200);
}
