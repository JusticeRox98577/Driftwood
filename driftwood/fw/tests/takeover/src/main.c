#include <zephyr/ztest.h>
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

/* no display behind the relays: the factory picture comes back, and the next try waits */
ZTEST(takeover, test_display_never_answers)
{
	uint32_t now = 0, high = 0, drops = 0;
	struct nova_takeover_in in = IDLE;
	bool last = false;

	in.select = true;
	for (int k = 0; k < 1500; k++) { /* 30 s */
		bool r = nova_takeover_step(&t, &in, now);

		high += r ? 20 : 0;
		drops += last && !r;
		last = r;
		now += 20;
	}
	/* about 0.5 s of every 3.5 s */
	zassert_within(high, 30000 / 7, 600);
	zassert_within(drops, 8, 1);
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

/* set-up lost (or a new one asked for) and DIP 4 act at once */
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
	zassert_true(nova_takeover_step(&t, &in, now += 20));
	x = in;
	x.off = true;
	zassert_false(nova_takeover_step(&t, &x, now += 20));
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

ZTEST_SUITE(takeover, NULL, NULL, before, NULL, NULL);
