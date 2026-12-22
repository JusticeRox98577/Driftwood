#include <zephyr/ztest.h>
#include "nova_safety.h"
#include "nova_takeover.h"

static struct nova_takeover t;
/* everything good on the card's side, the supervisor shows the factory picture */
static const struct nova_takeover_in IDLE = {.init_ok = true, .pclk = true};

static void before(void *f)
{
	ARG_UNUSED(f);
	nova_takeover_init(&t);
}

/* steps of 20 ms from *now for ms; true while CARD_READY stayed high */
static bool run(struct nova_takeover_in in, uint32_t *now, uint32_t ms)
{
	bool all = true;

	for (uint32_t k = 0; k < ms; k += 20) {
		*now += 20;
		all = nova_takeover_step(&t, &in, *now) && all;
	}
	return all;
}

/* the display is only connected to the card once the relays are on: no link is needed before that */
ZTEST(takeover, test_ready_before_the_display_link)
{
	uint32_t now = 0;
	struct nova_takeover_in in = IDLE;

	zassert_true(run(in, &now, 10000));
	in.select = true;
	zassert_true(run(in, &now, 200));
	in.link = true;
	zassert_true(run(in, &now, 60000));
}

ZTEST(takeover, test_not_ready_without_the_cards_own_side)
{
	for (int m = 0; m < 8; m++) {
		struct nova_takeover_in in = {.init_ok = m & 1, .pclk = m & 2, .off = m & 4, .link = true};

		nova_takeover_init(&t);
		zassert_equal(nova_takeover_step(&t, &in, 100), m == 3, "inputs %d", m);
	}
}

/* no display behind the relays: the factory picture comes back, and the next try waits, longer each time */
ZTEST(takeover, test_display_never_answers)
{
	uint32_t now = 0, high = 0, drops = 0;
	struct nova_takeover_in in = IDLE;
	bool last = false;

	in.select = true;
	for (int k = 0; k < 30000; k++) { /* 10 min */
		bool r = nova_takeover_step(&t, &in, now);

		high += r ? 20 : 0;
		drops += last && !r;
		last = r;
		now += 20;
	}
	/* waits of 3, 6, 12, 24, 48, then 60 s: 0.5 s each time, not every 3.5 s for as long as the car is on */
	zassert_within(drops, 14, 1);
	zassert_within(high, 14 * NOVA_TO_LINK_MS, 1000);
}

/* a link that held is a display that works: the waits start at 3 s again */
ZTEST(takeover, test_waits_start_again_after_a_good_link)
{
	uint32_t now = 0, wait;
	struct nova_takeover_in in = IDLE;

	in.select = true;
	for (int round = 0; round < 2; round++) {
		for (uint32_t want = NOVA_TO_RETRY_MS; want <= 4 * NOVA_TO_RETRY_MS; want *= 2) {
			in.link = false;
			while (nova_takeover_step(&t, &in, now += 20)) {
			}
			for (wait = 0; !nova_takeover_step(&t, &in, now += 20); wait += 20) {
			}
			zassert_within(wait, want, 40, "%u ms", wait);
		}
		in.link = true;
		zassert_true(run(in, &now, NOVA_TO_GOOD_MS + 100));
	}
}

ZTEST(takeover, test_link_lost_while_shown)
{
	uint32_t now = 0;
	struct nova_takeover_in in = IDLE, bad;

	in.select = true;
	in.link = true;
	zassert_true(run(in, &now, 1000));
	bad = in;
	bad.link = false;
	/* two bad readings (40 ms) are ridden through, also again and again */
	for (int k = 0; k < 5; k++) {
		zassert_true(run(bad, &now, 40));
		zassert_true(run(in, &now, 20));
	}
	zassert_true(run(bad, &now, 40));
	zassert_false(nova_takeover_step(&t, &bad, now += 20));
	/* and it stays away for 3 s, even with the link shown as good */
	for (uint32_t k = 0; k < NOVA_TO_RETRY_MS - 20; k += 20) {
		zassert_false(nova_takeover_step(&t, &in, now += 20));
	}
	zassert_true(run(in, &now, 40));
}

/* the DSI clock stops (compute module restarts): lost the same way; without the relays on, no waiting time */
ZTEST(takeover, test_pixel_clock_lost)
{
	uint32_t now = 0;
	struct nova_takeover_in in = IDLE, bad = IDLE;

	bad.pclk = false;
	zassert_true(run(in, &now, 100));
	zassert_true(run(bad, &now, 40));
	zassert_false(nova_takeover_step(&t, &bad, now += 20));
	zassert_true(nova_takeover_step(&t, &in, now += 20));
}

/* set-up lost (or a new one asked for) and DIP 4 act at once, and with the display on the card the next try waits */
ZTEST(takeover, test_setup_lost_and_dip_off)
{
	uint32_t now = 0;
	struct nova_takeover_in in = IDLE, x;

	in.select = true;
	in.link = true;
	zassert_true(run(in, &now, 1000));
	x = in;
	x.init_ok = false;
	zassert_false(nova_takeover_step(&t, &x, now += 20));
	for (uint32_t k = 0; k < NOVA_TO_RETRY_MS - 20; k += 20) {
		zassert_false(nova_takeover_step(&t, &in, now += 20));
	}
	zassert_true(run(in, &now, 40));
	x = in;
	x.off = true;
	zassert_false(nova_takeover_step(&t, &x, now += 20));
}

/* the set-up at the start of RUN, with the factory picture on: no waiting time */
ZTEST(takeover, test_setup_with_the_relays_off)
{
	uint32_t now = 0;
	struct nova_takeover_in in = IDLE;

	zassert_true(run(in, &now, 1000));
	in.init_ok = false;
	zassert_false(nova_takeover_step(&t, &in, now += 20));
	in.init_ok = true;
	zassert_true(nova_takeover_step(&t, &in, now += 20));
}

/* reverse gear and back: the display gets its full time to answer again */
ZTEST(takeover, test_each_takeover_gets_the_full_time)
{
	uint32_t now = 0xFFFFFC00u; /* across the 32-bit wrap */
	struct nova_takeover_in in = IDLE;

	for (int k = 0; k < 4; k++) {
		in.select = true;
		in.link = false;
		zassert_true(run(in, &now, 460));
		in.link = true;
		zassert_true(run(in, &now, 200));
		in.select = false;
		in.link = false;
		zassert_true(run(in, &now, 2000));
	}
}

/* ---- the card (every 20 ms) and the supervisor (every 10 ms, reading the card every 100 ms) together ---- */

static struct nova_safety s;
static uint32_t sim_now, takes, sel_ms;
static bool vid_sel;

static void sim_start(void)
{
	nova_takeover_init(&t);
	nova_safety_init(&s);
	nova_safety_running(&s, true, sim_now);
	vid_sel = false;
	takes = 0;
}

/* 10 ms. link: what the 941AS says; phase: when in 100 ms the supervisor reads the card */
static void sim_step(bool init_ok, bool pclk, bool link, uint32_t phase)
{
	static uint8_t status;

	sim_now += 10;
	if (sim_now % 20 == 0) {
		struct nova_takeover_in in = {.init_ok = init_ok, .pclk = pclk, .link = link, .select = vid_sel};
		bool ready = nova_takeover_step(&t, &in, sim_now);

		status = (ready ? NOVA_CARD_READY : 0) | (nova_takeover_link(&t, link) ? NOVA_CARD_SER_LOCK : 0);
	}
	if (sim_now % 100 == phase) {
		nova_safety_card(&s, status);
	}
	nova_safety_gear(&s, NOVA_GEAR_D, sim_now);
	nova_safety_heartbeat(&s, true, sim_now);
	bool sel = nova_safety_eval(&s, sim_now) == NOVA_WHY_NONE;

	takes += sel && !vid_sel;
	sel_ms += sel ? 10 : 0;
	vid_sel = sel;
}

/* one or two disturbed readings, wherever they fall between the supervisor's: nobody sees them */
ZTEST(takeover, test_disturbed_reading_with_the_supervisor)
{
	for (uint32_t bad = 20; bad <= 40; bad += 20) {
		for (uint32_t phase = 0; phase < 100; phase += 10) {
			sim_now = 0;
			sim_start();
			for (int k = 0; k < 500; k++) {
				sim_step(true, true, t.on, phase);
			}
			zassert_true(vid_sel);
			for (uint32_t k = 0; k < bad; k += 10) {
				sim_step(true, true, false, phase);
			}
			for (int k = 0; k < 1000; k++) {
				sim_step(true, true, true, phase);
			}
			zassert_equal(takes, 1, "%u ms bad, read at %u: %u takeovers", bad, phase, takes);
			/* a real loss still ends it, within the three readings and the supervisor's next one */
			for (int k = 0; k < 16; k++) {
				sim_step(true, true, false, phase);
			}
			zassert_false(vid_sel);
		}
	}
}

/* the chips drop out each time the relays close (their coils load the same supply): no chattering relays */
ZTEST(takeover, test_supply_dips_when_the_relays_close)
{
	uint32_t closed_ms = 0;

	sim_now = 0;
	sim_start();
	for (int k = 0; k < 6000; k++) { /* 60 s */
		closed_ms = vid_sel && t.ready ? closed_ms + 10 : 0;
		sim_step(closed_ms < 60, closed_ms < 20, false, 0);
	}
	zassert_true(takes <= 6, "%u takeovers", takes);
}

ZTEST_SUITE(takeover, NULL, NULL, before, NULL, NULL);
