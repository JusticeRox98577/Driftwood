#include "ol_alerts.h"
#include "ol_test.h"

#define REST (OL_FL_RESTING)
#define WARN_BIT (1u << OL_ALERT_LOW_WARN)
#define CRIT_BIT (1u << OL_ALERT_LOW_CRIT)
#define DROP_BIT (1u << OL_ALERT_FAST_DROP)

static ol_alerts_t al;
static ol_settings_t st;
static ol_alerts_out_t o;

void test_alerts(void)
{
	ol_dropwin_t w;
	int32_t mx = 0;
	uint32_t t;

	/* Drop window basics. */
	ol_dropwin_reset(&w);
	CHECK(!ol_dropwin_max(&w, 1000, 3600, &mx));
	ol_dropwin_add(&w, 1000, 12500);
	ol_dropwin_add(&w, 1100, 12600);
	ol_dropwin_add(&w, 1400, 12400);
	CHECK(ol_dropwin_max(&w, 1500, 3600, &mx));
	CHECK_EQ(mx, 12600);
	CHECK(ol_dropwin_max(&w, 1100 + 3600, 3600, &mx)); /* exactly window_s old: included */
	CHECK_EQ(mx, 12600);
	CHECK(ol_dropwin_max(&w, 1101 + 3600, 3600, &mx)); /* 12600 has aged out */
	CHECK_EQ(mx, 12400);
	CHECK(!ol_dropwin_max(&w, 1400, 3600, &mx) || mx != 12400); /* the reading at "now" is not "before" */
	/* A slot reused a day later replaces the old bucket. */
	ol_dropwin_add(&w, 1000 + OL_DROP_NBUCKETS * OL_DROP_BUCKET_S, 11000);
	CHECK(ol_dropwin_max(&w, 1001 + OL_DROP_NBUCKETS * OL_DROP_BUCKET_S, 86400, &mx));
	CHECK_EQ(mx, 12400); /* the 1400 s reading is still inside 24 h */
	CHECK(ol_dropwin_max(&w, 1400 + 86401, 86400, &mx));
	CHECK_EQ(mx, 11000);

	/* Low warning with 200 mV hysteresis (fast drop set to its maximum so it stays out of the way). */
	ol_settings_defaults(&st);
	st.drop_mv = 1000;
	ol_alerts_init(&al);
	ol_alerts_step(&al, &st, 0, 12300, REST, &o);
	CHECK_EQ(o.opened, 0);
	ol_alerts_step(&al, &st, 300, 12150, REST, &o);
	CHECK_EQ(o.opened, WARN_BIT);
	CHECK_EQ(o.upload, WARN_BIT);
	ol_alerts_step(&al, &st, 600, 12399, REST, &o);
	CHECK_EQ(o.opened | o.cleared, 0);
	ol_alerts_step(&al, &st, 900, 12400, REST, &o);
	CHECK_EQ(o.cleared, WARN_BIT);
	/* Reopen within 6 h: logged, but no second alert upload. */
	ol_alerts_step(&al, &st, 1200, 12100, REST, &o);
	CHECK_EQ(o.opened, WARN_BIT);
	CHECK_EQ(o.upload, 0);
	ol_alerts_step(&al, &st, 1500, 12500, REST, &o);
	CHECK_EQ(o.cleared, WARN_BIT);
	ol_alerts_step(&al, &st, 300 + OL_ALERT_UPLOAD_GAP_S, 12100, REST, &o);
	CHECK_EQ(o.opened, WARN_BIT);
	CHECK_EQ(o.upload, WARN_BIT);

	/* Critical closes warning; clearing critical re-checks warning. */
	ol_alerts_init(&al);
	ol_alerts_step(&al, &st, 0, 12100, REST, &o);
	CHECK_EQ(o.opened, WARN_BIT);
	ol_alerts_step(&al, &st, 300, 11700, REST, &o);
	CHECK_EQ(o.opened, CRIT_BIT);
	CHECK_EQ(o.cleared, WARN_BIT);
	CHECK_EQ(o.upload, CRIT_BIT);
	ol_alerts_step(&al, &st, 600, 11999, REST, &o); /* below crit + 200 */
	CHECK_EQ(o.opened | o.cleared, 0);
	ol_alerts_step(&al, &st, 900, 12000, REST, &o);
	CHECK_EQ(o.cleared, CRIT_BIT);
	CHECK_EQ(o.opened, WARN_BIT);
	CHECK(al.open[OL_ALERT_LOW_WARN]);
	CHECK(!al.open[OL_ALERT_LOW_CRIT]);
	/* Straight from fine to critical: only critical opens. */
	ol_alerts_init(&al);
	ol_alerts_step(&al, &st, 0, 11000, REST, &o);
	CHECK_EQ(o.opened, CRIT_BIT);
	CHECK(!al.open[OL_ALERT_LOW_WARN]);

	/* Not resting, or calibration pending: no low alerts. */
	ol_alerts_init(&al);
	ol_alerts_step(&al, &st, 0, 11000, 0, &o);
	CHECK_EQ(o.opened, 0);
	ol_alerts_step(&al, &st, 300, 11000, REST | OL_FL_CALPEND, &o);
	CHECK_EQ(o.opened, 0);
	ol_alerts_step(&al, &st, 600, 11000, REST | OL_FL_SKIPPED, &o);
	CHECK_EQ(o.opened, 0);

	/* Fast drop: highest asleep reading in the window minus R >= 300 mV. */
	ol_settings_defaults(&st);
	ol_alerts_init(&al);
	for (t = 0; t <= 3600; t += 300) {
		ol_alerts_step(&al, &st, t, 12600, 0, &o);
		CHECK_EQ(o.opened, 0);
	}
	ol_alerts_step(&al, &st, 3900, 12350, 0, &o);
	CHECK_EQ(o.opened, 0);
	ol_alerts_step(&al, &st, 4200, 12300, 0, &o);
	CHECK_EQ(o.opened, DROP_BIT);
	CHECK_EQ(o.upload, DROP_BIT);
	CHECK_EQ(al.drop_ref_mv, 12300);
	ol_alerts_step(&al, &st, 4500, 12499, 0, &o);
	CHECK_EQ(o.cleared, 0);
	ol_alerts_step(&al, &st, 4800, 12500, 0, &o); /* recovered by 200 mV */
	CHECK_EQ(o.cleared, DROP_BIT);
	/* After a recovery the base restarts: no immediate reopen. */
	ol_alerts_step(&al, &st, 5100, 12480, 0, &o);
	CHECK_EQ(o.opened, 0);
	/* An awake reading clears an open fast drop. */
	ol_alerts_step(&al, &st, 5400, 12100, 0, &o);
	CHECK_EQ(o.opened, DROP_BIT);
	CHECK_EQ(o.upload, 0); /* same type within 6 h */
	ol_alerts_step(&al, &st, 5700, 13500, OL_FL_AWAKE, &o);
	CHECK_EQ(o.cleared, DROP_BIT);
	/* Readings before the last awake reading do not count. */
	ol_alerts_step(&al, &st, 6000, 12200, 0, &o);
	CHECK_EQ(o.opened, 0);

	/* A slow decline that only passes 300 mV over 7 h does not trip a 6 h window. */
	ol_alerts_init(&al);
	for (t = 0; t <= 7u * 3600u; t += 300) {
		int32_t mv = 12600 - (int32_t)((310u * t) / (7u * 3600u));

		ol_alerts_step(&al, &st, t, mv, 0, &o);
		CHECK_EQ(o.opened, 0);
	}
	/* The same drop within 1 h with a 1 h window trips. */
	st.drop_window_s = 3600;
	ol_alerts_init(&al);
	ol_alerts_step(&al, &st, 0, 12600, 0, &o);
	ol_alerts_step(&al, &st, 3000, 12290, 0, &o);
	CHECK_EQ(o.opened, DROP_BIT);
}
