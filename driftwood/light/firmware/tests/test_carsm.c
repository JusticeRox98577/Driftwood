#include "ol_carsm.h"
#include "ol_test.h"

static ol_carsm_t sm;
static ol_settings_t st;
static ol_carsm_out_t o;
static bool last_measured;

static void step(uint32_t up, int32_t mv, uint32_t act, bool fitted)
{
	ol_carsm_in_t in;

	in.up = up;
	in.mv = mv;
	in.measured = ol_carsm_should_measure(&sm);
	in.cal_pending = false;
	in.can_fitted = fitted;
	in.can_activity = act;
	last_measured = in.measured;
	ol_carsm_step(&sm, &st, &in, &o);
}

/* One CAN watch tick; returns true if it switched the domain off. */
static bool watch(uint32_t up, int32_t mv, bool measured, uint32_t act, uint32_t *secs)
{
	ol_carsm_watch_t w;

	w.up = up;
	w.mv = mv;
	w.measured = measured;
	w.can_activity = act;
	return ol_carsm_can_watch(&sm, &st, &w, secs);
}

static void fresh(void)
{
	ol_settings_defaults(&st);
	ol_carsm_init(&sm);
}

void test_carsm(void)
{
	uint32_t t, secs = 0, i, seed = 12345u;
	int on_count = 0;

	/* First reading after boot: PARKED, flag 3, not yet resting. */
	fresh();
	step(0, 12600, 0, true);
	CHECK_EQ(sm.state, OL_CAR_PARKED);
	CHECK(o.flags & OL_FL_RESET);
	CHECK(!(o.flags & OL_FL_RESTING));
	CHECK_EQ(o.next_measure_s, 300);
	CHECK(!o.can_on);
	step(300, 12600, 0, true);
	CHECK(!(o.flags & OL_FL_RESET));
	/* Resting once asleep for 30 minutes of observation. */
	step(1500, 12600, 0, true);
	CHECK(!(o.flags & OL_FL_RESTING));
	step(1800, 12600, 0, true);
	CHECK(o.flags & OL_FL_RESTING);

	/* Car wakes: AWAKE, event, CAN on, awake measure interval. */
	step(2100, 13500, 0, true);
	CHECK_EQ(sm.state, OL_CAR_AWAKE);
	CHECK(o.awake_start);
	CHECK(o.can_on);
	CHECK(o.flags & OL_FL_AWAKE);
	CHECK(!(o.flags & OL_FL_RESTING));
	CHECK_EQ(o.next_measure_s, 60);
	/* One reading below the threshold is not enough to leave AWAKE, but the CAN
	 * domain goes off at once (the DC-DC is not charging right now). */
	step(2160, 12900, 5, true);
	CHECK_EQ(sm.state, OL_CAR_AWAKE);
	CHECK(!o.awake_end);
	CHECK(!(o.flags & OL_FL_AWAKE));
	CHECK(o.can_off);
	CHECK_EQ(o.can_on_secs, 60);
	CHECK(!sm.can_on);
	/* Back above resets the count; CAN waits for 2 readings in a row above. */
	step(2220, 13300, 5, true);
	CHECK(!o.can_on);
	step(2280, 12900, 5, true);
	CHECK_EQ(sm.state, OL_CAR_AWAKE);
	CHECK(!o.can_on);
	/* Second in a row: PARKED, awake_end, flush upload (CAN already off). */
	step(2340, 12800, 5, true);
	CHECK_EQ(sm.state, OL_CAR_PARKED);
	CHECK(o.awake_end);
	CHECK_EQ(o.awake_secs, 240);
	CHECK(!o.can_off);
	CHECK(o.flush_upload);
	CHECK(!sm.can_on);
	/* Resting needs a fresh 30 minutes after the car was last awake. */
	step(2640, 12700, 0, true);
	CHECK(!(o.flags & OL_FL_RESTING));
	step(2280 + 1800, 12700, 0, true);
	CHECK(o.flags & OL_FL_RESTING);

	/* 12V-only build: AWAKE but never CAN. */
	fresh();
	step(0, 14000, 0, false);
	CHECK_EQ(sm.state, OL_CAR_AWAKE);
	CHECK(!o.can_on);
	CHECK(!sm.can_on);

	/* Near the awake threshold: measure every minute (D7.5). */
	fresh();
	step(0, 12950, 0, true);
	CHECK_EQ(o.next_measure_s, 60);
	step(60, 12850, 0, true);
	CHECK_EQ(o.next_measure_s, 300);

	/* Self-protect. */
	fresh();
	step(0, 12400, 0, true);
	step(300, 11500, 0, true);
	CHECK_EQ(sm.state, OL_CAR_PROTECT);
	CHECK(o.protect_enter);
	CHECK(o.protect_upload);
	CHECK(o.flags & OL_FL_PROTECT);
	step(600, 11899, 0, true); /* below cutoff + 300 */
	CHECK_EQ(sm.state, OL_CAR_PROTECT);
	CHECK(!o.protect_exit);
	CHECK(!o.protect_upload);
	step(900, 11900, 0, true);
	CHECK_EQ(sm.state, OL_CAR_PARKED);
	CHECK(o.protect_exit);
	CHECK(!(o.flags & OL_FL_PROTECT));
	/* Protect straight to awake (charger plugged in). */
	step(1200, 11000, 0, true);
	CHECK_EQ(sm.state, OL_CAR_PROTECT);
	step(1500, 14200, 0, true);
	CHECK(o.protect_exit);
	CHECK(o.awake_start);
	CHECK_EQ(sm.state, OL_CAR_AWAKE);
	CHECK(o.can_on);
	/* Awake, then the battery collapses: CAN off at the first low reading,
	 * then PROTECT with awake_end, no flush. */
	step(1560, 11000, 0, true);
	CHECK(o.can_off);
	step(1620, 11000, 0, true);
	CHECK_EQ(sm.state, OL_CAR_PROTECT);
	CHECK(o.awake_end);
	CHECK(o.protect_enter);
	CHECK(!o.flush_upload);
	CHECK(!sm.can_on);

	/* First reading after boot below the cutoff. */
	fresh();
	step(0, 11000, 0, true);
	CHECK_EQ(sm.state, OL_CAR_PROTECT);
	CHECK(o.protect_upload);

	/* Overvoltage guard: skip one measurement after a near-saturation reading. */
	fresh();
	step(0, 12600, 0, true);
	CHECK(ol_carsm_should_measure(&sm));
	step(60, 21500, 0, true);
	CHECK_EQ(sm.state, OL_CAR_AWAKE);
	CHECK(!ol_carsm_should_measure(&sm));
	step(120, 0, 3, true); /* skipped */
	CHECK(o.flags & OL_FL_SKIPPED);
	CHECK(o.flags & OL_FL_AWAKE);
	CHECK_EQ(sm.state, OL_CAR_AWAKE);
	CHECK(ol_carsm_should_measure(&sm));

	/* CAN bus silence cutoff: off after 300 s without activity, latched until the next wake. */
	fresh();
	step(0, 13600, 0, true);
	CHECK(o.can_on);
	for (t = 60; t < 300; t += 60) {
		step(t, 13600, 0, true);
		CHECK(!o.can_off);
	}
	step(300, 13600, 0, true);
	CHECK(o.can_off);
	CHECK(!sm.can_on);
	step(360, 13600, 100, true);
	CHECK(!o.can_on); /* latched */
	step(420, 12500, 0, true);
	step(480, 12500, 0, true);
	CHECK_EQ(sm.state, OL_CAR_PARKED);
	step(780, 13600, 0, true);
	CHECK(o.can_on); /* a new wake gets a new chance */
	/* Activity keeps it on. */
	for (t = 840; t < 2000; t += 60) {
		step(t, 13600, 1, true);
		CHECK(!o.can_off);
	}
	CHECK(ol_carsm_can_force_off(&sm, 2000, &secs));
	CHECK_EQ(secs, 2000 - 780);
	step(2060, 13600, 1, true);
	CHECK(!o.can_on);

	/* Dip during a drive: off at once, back after 2 stored readings in a row above. */
	fresh();
	step(0, 13600, 0, true);
	CHECK(o.can_on);
	step(60, 12950, 9, true);
	CHECK(o.can_off);
	CHECK(sm.can_dip_off);
	step(120, 13600, 9, true);
	CHECK(!o.can_on);
	step(180, 13600, 9, true);
	CHECK(o.can_on);
	CHECK(!sm.can_dip_off);
	CHECK_EQ(sm.state, OL_CAR_AWAKE);

	/* CAN watch with a long owner measure interval (15 min): the car goes to sleep at
	 * 100 s, the watch cuts CAN at the next tick, the state machine still needs its
	 * 2 stored readings for the AWAKE -> PARKED event. */
	fresh();
	st.measure_awake_s = 900;
	step(0, 13600, 0, true);
	CHECK(o.can_on);
	CHECK_EQ(o.next_measure_s, 900);
	CHECK(!watch(60, 13700, true, 40, &secs));
	CHECK(sm.can_on);
	CHECK(watch(120, 12700, true, 40, &secs));
	CHECK_EQ(secs, 120);
	CHECK(!sm.can_on);
	CHECK_EQ(sm.state, OL_CAR_AWAKE);
	CHECK(!watch(180, 12700, true, 0, &secs)); /* already off: nothing */
	step(900, 12700, 0, true);
	CHECK_EQ(sm.state, OL_CAR_AWAKE);
	CHECK(!o.can_on && !o.can_off);
	step(1800, 12700, 0, true);
	CHECK_EQ(sm.state, OL_CAR_PARKED);
	CHECK(o.awake_end);
	CHECK(!o.can_off);
	/* A watch tick never powers CAN, even for an awake car. */
	fresh();
	step(0, 13600, 0, false);
	CHECK(!watch(60, 13600, true, 5, &secs));
	CHECK(!sm.can_on);

	/* Watch: bus silence cuts (latched) even with no voltage sample (radio connected). */
	fresh();
	st.measure_awake_s = 900;
	step(0, 13600, 0, true);
	for (t = 60; t < 300; t += 60) {
		CHECK(!watch(t, 0, false, 0, &secs));
	}
	CHECK(watch(300, 0, false, 0, &secs));
	CHECK_EQ(secs, 300);
	CHECK(sm.can_latched_off);
	step(900, 13600, 50, true);
	CHECK(!o.can_on);
	/* Watch: activity keeps it on; a near-saturation reading arms the overvoltage guard. */
	fresh();
	st.measure_awake_s = 900;
	step(0, 13600, 0, true);
	for (t = 60; t < 900; t += 60) {
		CHECK(!watch(t, 14000, true, 1, &secs));
	}
	CHECK(!watch(900, 21500, true, 1, &secs));
	CHECK(!ol_carsm_should_measure(&sm));
	step(960, 0, 1, true);
	CHECK(o.flags & OL_FL_SKIPPED);
	CHECK(sm.can_on);

	/* Pause for a check-in: off, not latched; the next awake reading powers it again. */
	fresh();
	step(0, 13600, 0, true);
	CHECK(ol_carsm_can_pause(&sm, 100, &secs));
	CHECK_EQ(secs, 100);
	CHECK(!sm.can_on);
	CHECK(!ol_carsm_can_pause(&sm, 110, &secs));
	CHECK_EQ(secs, 0);
	step(130, 13600, 0, true);
	CHECK(o.can_on);
	CHECK(ol_carsm_can_pause(&sm, 200, &secs));
	step(230, 12700, 0, true); /* the car went to sleep during the check-in */
	CHECK(!o.can_on);

	/* Invariants under random voltages, with watch ticks and pauses in between:
	 * CAN is only ever on while AWAKE, and never on after a measured reading
	 * below the awake threshold. */
	fresh();
	for (i = 0; i < 200000u; i++) {
		int32_t mv = (int32_t)(10000u + t_rand(&seed) % 12500u);
		uint32_t act = t_rand(&seed) % 3u, r = t_rand(&seed) % 10u;

		if (r < 3u) {
			bool meas = ol_carsm_should_measure(&sm) && r != 0u;

			(void)watch(i * 60u, mv, meas, act, &secs);
			if (meas && mv < st.awake_mv) {
				CHECK(!sm.can_on);
			}
		} else if (r == 3u) {
			(void)ol_carsm_can_pause(&sm, i * 60u, &secs);
			CHECK(!sm.can_on);
		} else {
			step(i * 60u, mv, act, true);
			if (o.can_on) {
				on_count++;
				CHECK(sm.state == OL_CAR_AWAKE);
			}
			if (last_measured && mv < st.awake_mv && sm.can_on) {
				CHECK(0);
				break;
			}
		}
		if (sm.can_on && sm.state != OL_CAR_AWAKE) {
			CHECK(0);
			break;
		}
		if (sm.state == OL_CAR_PROTECT) {
			CHECK(!sm.can_on);
		}
	}
	CHECK(on_count > 0);
}
