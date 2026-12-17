#include <zephyr/ztest.h>
#include "nova_wake.h"

static struct nova_wake w;
static const struct nova_wake_in SHOWN = {.ready = true, .vid_sel = true, .vid_active = true, .line_mv = 3300,
					  .line_valid = true};

static void before(void *f)
{
	ARG_UNUSED(f);
	nova_wake_init(&w);
}

/* off after reset, and off for every input combination except "the card has the display" */
ZTEST(wake, test_on_only_with_all_three_lines)
{
	for (int m = 0; m < 8; m++) {
		struct nova_wake_in in = {.ready = m & 1, .vid_sel = m & 2, .vid_active = m & 4, .line_mv = 3300,
					  .line_valid = true};

		nova_wake_init(&w);
		zassert_equal(nova_wake_step(&w, &in, 100), m == 7, "inputs %d", m);
		zassert_equal(!!(nova_wake_status(&w, &in) & NOVA_WAKE_ST_DRIVEN), m == 7, "inputs %d", m);
	}
}

ZTEST(wake, test_off_after_init)
{
	struct nova_wake_in in = {0};

	zassert_equal(w.state, NOVA_WAKE_OFF);
	zassert_false(nova_wake_step(&w, &in, 0));
	zassert_equal(nova_wake_status(&w, &in), 0);
}

/* each of the three lines dropping turns it off in the same step: reverse gear (VID_SEL), the supervisor
 * leaving RUN (VID_ACTIVE), and any card fault (not ready: link lost, set-up failed, DIP 4) */
ZTEST(wake, test_off_at_once_when_the_display_is_given_back)
{
	for (int k = 0; k < 3; k++) {
		struct nova_wake_in in = SHOWN;

		nova_wake_init(&w);
		zassert_true(nova_wake_step(&w, &in, 1000));
		zassert_true(nova_wake_step(&w, &in, 1020));
		if (k == 0) {
			in.vid_sel = false;
		} else if (k == 1) {
			in.vid_active = false;
		} else {
			in.ready = false;
		}
		zassert_false(nova_wake_step(&w, &in, 1040), "case %d", k);
		zassert_equal(w.state, NOVA_WAKE_OFF);
		/* the line may still read high (the ICC drives it again): reported, but not as ours */
		zassert_equal(nova_wake_status(&w, &in), NOVA_WAKE_ST_HIGH);
		/* and on again when the card gets the display back */
		zassert_true(nova_wake_step(&w, &SHOWN, 1060));
	}
}

ZTEST(wake, test_status_bits)
{
	struct nova_wake_in in = SHOWN;

	zassert_true(nova_wake_step(&w, &in, 10));
	zassert_equal(nova_wake_status(&w, &in), NOVA_WAKE_ST_DRIVEN | NOVA_WAKE_ST_HIGH);
	/* a wire nobody drives reads near 0 V; anything under the threshold is not high */
	in.line_mv = 30;
	zassert_equal(nova_wake_status(&w, &in) & NOVA_WAKE_ST_HIGH, 0);
	in.line_mv = NOVA_WAKE_HIGH_MV - 1;
	zassert_equal(nova_wake_status(&w, &in) & NOVA_WAKE_ST_HIGH, 0);
	in.line_mv = NOVA_WAKE_HIGH_MV;
	zassert_true(nova_wake_status(&w, &in) & NOVA_WAKE_ST_HIGH);
}

/* driven but the line stays low (short to ground): off after NOVA_WAKE_LOW_MS, fault reported,
 * tried again every NOVA_WAKE_RETRY_MS, and the fault clears once the line comes up */
ZTEST(wake, test_shorted_line_backs_off_and_retries)
{
	struct nova_wake_in in = SHOWN;
	uint32_t t = 5000;

	in.line_mv = 40;
	zassert_true(nova_wake_step(&w, &in, t));
	zassert_true(nova_wake_step(&w, &in, t + NOVA_WAKE_LOW_MS - 1)); /* time to rise */
	zassert_equal(nova_wake_status(&w, &in), NOVA_WAKE_ST_DRIVEN);
	zassert_false(nova_wake_step(&w, &in, t + NOVA_WAKE_LOW_MS));
	zassert_equal(w.state, NOVA_WAKE_BACKOFF);
	zassert_equal(nova_wake_status(&w, &in), NOVA_WAKE_ST_FAULT);
	t += NOVA_WAKE_LOW_MS;
	zassert_false(nova_wake_step(&w, &in, t + NOVA_WAKE_RETRY_MS - 1));
	zassert_true(nova_wake_step(&w, &in, t + NOVA_WAKE_RETRY_MS)); /* next try */
	zassert_equal(nova_wake_status(&w, &in), NOVA_WAKE_ST_DRIVEN | NOVA_WAKE_ST_FAULT);
	t += NOVA_WAKE_RETRY_MS;
	in.line_mv = 3300; /* the short is gone */
	zassert_true(nova_wake_step(&w, &in, t + 20));
	zassert_equal(nova_wake_status(&w, &in), NOVA_WAKE_ST_DRIVEN | NOVA_WAKE_ST_HIGH);
	/* stays on for as long as the line reads high */
	zassert_true(nova_wake_step(&w, &in, t + 100000));
}

/* a short dip does not count; the timer starts again whenever the line is seen high */
ZTEST(wake, test_brief_low_is_ignored)
{
	struct nova_wake_in in = SHOWN;

	zassert_true(nova_wake_step(&w, &in, 0));
	in.line_mv = 0;
	zassert_true(nova_wake_step(&w, &in, NOVA_WAKE_LOW_MS - 20));
	in.line_mv = 3300;
	zassert_true(nova_wake_step(&w, &in, NOVA_WAKE_LOW_MS));
	in.line_mv = 0;
	zassert_true(nova_wake_step(&w, &in, 2 * NOVA_WAKE_LOW_MS - 20));
	zassert_false(nova_wake_status(&w, &in) & NOVA_WAKE_ST_FAULT);
}

/* losing the display during a back-off clears everything; the next takeover starts clean */
ZTEST(wake, test_backoff_is_dropped_with_the_display)
{
	struct nova_wake_in in = SHOWN;

	in.line_mv = 0;
	zassert_true(nova_wake_step(&w, &in, 0));
	zassert_false(nova_wake_step(&w, &in, NOVA_WAKE_LOW_MS));
	in.vid_sel = false;
	zassert_false(nova_wake_step(&w, &in, NOVA_WAKE_LOW_MS + 20));
	zassert_equal(nova_wake_status(&w, &in), 0);
	in.vid_sel = true;
	zassert_true(nova_wake_step(&w, &in, NOVA_WAKE_LOW_MS + 40));
}

/* the uptime counter wrapping does not turn a healthy output off or shorten the back-off */
ZTEST(wake, test_time_wraps)
{
	struct nova_wake_in in = SHOWN;

	zassert_true(nova_wake_step(&w, &in, 0xFFFFFF00u));
	zassert_true(nova_wake_step(&w, &in, 0x00000010u));
	in.line_mv = 0;
	zassert_true(nova_wake_step(&w, &in, 0x00000020u));
	zassert_false(nova_wake_step(&w, &in, 0x00000010u + NOVA_WAKE_LOW_MS));
}

/* a failed read-back (ADC not up, conversion error) is not a short: the output stays on for as long as the
 * readings fail, no fault is raised and the line is not reported high; a real short afterwards still gets
 * its full NOVA_WAKE_LOW_MS before the output backs off */
ZTEST(wake, test_failed_readback_is_not_a_short)
{
	struct nova_wake_in in = SHOWN;
	uint32_t t = 0;

	in.line_mv = 0;
	in.line_valid = false;
	for (; t < 20 * NOVA_WAKE_RETRY_MS; t += 20) {
		zassert_true(nova_wake_step(&w, &in, t), "t=%u", t);
		zassert_equal(nova_wake_status(&w, &in), NOVA_WAKE_ST_DRIVEN, "t=%u", t);
	}
	in.line_valid = true; /* readings are back and the wire really is low */
	zassert_true(nova_wake_step(&w, &in, t)); /* the low timer runs from the last failed reading, t - 20 */
	zassert_true(nova_wake_step(&w, &in, t + NOVA_WAKE_LOW_MS - 40));
	zassert_false(nova_wake_step(&w, &in, t + NOVA_WAKE_LOW_MS - 20));
	zassert_equal(nova_wake_status(&w, &in), NOVA_WAKE_ST_FAULT);
	/* a reported fault is not cleared by a failed reading, only by seeing the line high */
	t += NOVA_WAKE_LOW_MS + NOVA_WAKE_RETRY_MS;
	in.line_valid = false;
	zassert_true(nova_wake_step(&w, &in, t));
	zassert_equal(nova_wake_status(&w, &in), NOVA_WAKE_ST_DRIVEN | NOVA_WAKE_ST_FAULT);
	in.line_valid = true;
	in.line_mv = 3300;
	zassert_true(nova_wake_step(&w, &in, t + 20));
	zassert_equal(nova_wake_status(&w, &in), NOVA_WAKE_ST_DRIVEN | NOVA_WAKE_ST_HIGH);
}

ZTEST_SUITE(wake, NULL, NULL, before, NULL, NULL);
