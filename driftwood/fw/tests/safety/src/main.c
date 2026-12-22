#include <zephyr/ztest.h>
#include "nova_safety.h"

static struct nova_safety s;
static const uint8_t CARD_OK = NOVA_CARD_READY | NOVA_CARD_DES_LOCK | NOVA_CARD_SER_LOCK;

/* a running system, in Drive, module asking for Nova, card ready: Nova shown */
static uint32_t happy(void)
{
	nova_safety_init(&s);
	nova_safety_running(&s, true, 1000);
	nova_safety_gear(&s, NOVA_GEAR_D, 1000);
	nova_safety_heartbeat(&s, true, 1000);
	nova_safety_card(&s, CARD_OK);
	zassert_equal(nova_safety_eval(&s, 1010), NOVA_WHY_NONE);
	return 1010;
}

ZTEST(safety, test_happy_path)
{
	happy();
	zassert_true(s.vid_sel);
}

ZTEST(safety, test_not_running)
{
	nova_safety_init(&s);
	zassert_equal(nova_safety_eval(&s, 0), NOVA_WHY_NOT_RUNNING);
}

ZTEST(safety, test_reverse_is_immediate_and_held)
{
	uint32_t t = happy();

	nova_safety_gear(&s, NOVA_GEAR_R, t + 5);
	nova_safety_heartbeat(&s, true, t + 5);
	zassert_equal(nova_safety_eval(&s, t + 5), NOVA_WHY_REVERSE);
	zassert_false(s.vid_sel);
	/* back to drive: held for NOVA_REVERSE_HOLD_MS */
	nova_safety_gear(&s, NOVA_GEAR_D, t + 100);
	nova_safety_heartbeat(&s, true, t + 100);
	zassert_equal(nova_safety_eval(&s, t + 100), NOVA_WHY_REVERSE_HOLD);
	for (uint32_t k = t + 100; k < t + 100 + NOVA_REVERSE_HOLD_MS; k += 100) {
		nova_safety_gear(&s, NOVA_GEAR_D, k);
		nova_safety_heartbeat(&s, true, k);
		zassert_equal(nova_safety_eval(&s, k), NOVA_WHY_REVERSE_HOLD);
	}
	uint32_t after = t + 100 + NOVA_REVERSE_HOLD_MS;

	nova_safety_gear(&s, NOVA_GEAR_D, after);
	nova_safety_heartbeat(&s, true, after);
	zassert_equal(nova_safety_eval(&s, after), NOVA_WHY_NONE);
}

ZTEST(safety, test_gear_stale_fails_safe)
{
	uint32_t t = happy();

	nova_safety_heartbeat(&s, true, t + NOVA_GEAR_STALE_MS);
	zassert_equal(nova_safety_eval(&s, t + NOVA_GEAR_STALE_MS), NOVA_WHY_GEAR_STALE);
}

ZTEST(safety, test_heartbeat_timeout)
{
	uint32_t t = happy();

	nova_safety_gear(&s, NOVA_GEAR_D, t + NOVA_HEARTBEAT_TIMEOUT_MS);
	zassert_equal(nova_safety_eval(&s, t + NOVA_HEARTBEAT_TIMEOUT_MS), NOVA_WHY_NO_HEARTBEAT);
}

ZTEST(safety, test_module_asks_factory)
{
	uint32_t t = happy();

	nova_safety_heartbeat(&s, false, t + 10);
	zassert_equal(nova_safety_eval(&s, t + 10), NOVA_WHY_NOT_REQUESTED);
}

ZTEST(safety, test_card_conditions)
{
	uint32_t t = happy();

	nova_safety_card(&s, CARD_OK | NOVA_CARD_DIP_OFF);
	zassert_equal(nova_safety_eval(&s, t), NOVA_WHY_DIP_DISABLED);
	nova_safety_card(&s, NOVA_CARD_DES_LOCK);
	zassert_equal(nova_safety_eval(&s, t), NOVA_WHY_CARD_NOT_READY);
}

/* Drive, heartbeats and card status kept fresh; returns the reason at t */
static enum nova_why at(uint32_t t, uint8_t card)
{
	nova_safety_gear(&s, NOVA_GEAR_D, t);
	nova_safety_heartbeat(&s, true, t);
	nova_safety_card(&s, card);
	return nova_safety_eval(&s, t);
}

ZTEST(safety, test_display_link_comes_up_after_the_relays)
{
	nova_safety_init(&s);
	nova_safety_running(&s, true, 1000);
	/* the card can't see the display before its relays close: the takeover starts without SER_LOCK */
	zassert_equal(at(1000, NOVA_CARD_READY), NOVA_WHY_NONE);
	zassert_equal(at(1000 + NOVA_SER_LOCK_MS - 10, NOVA_CARD_READY), NOVA_WHY_NONE);
	zassert_equal(at(1000 + NOVA_SER_LOCK_MS, CARD_OK), NOVA_WHY_NONE, "link up in time");
	/* lost later: factory picture at once, and no flapping */
	uint32_t lost = 60000;

	zassert_equal(at(lost, NOVA_CARD_READY), NOVA_WHY_DISPLAY_UNLOCKED);
	zassert_false(s.vid_sel);
	zassert_equal(at(lost + NOVA_SER_RETRY_MS - 10, NOVA_CARD_READY), NOVA_WHY_DISPLAY_UNLOCKED);
	zassert_equal(at(lost + NOVA_SER_RETRY_MS, NOVA_CARD_READY), NOVA_WHY_NONE, "tries again");
	/* and this time it never comes up */
	zassert_equal(at(lost + NOVA_SER_RETRY_MS + NOVA_SER_LOCK_MS, NOVA_CARD_READY), NOVA_WHY_DISPLAY_UNLOCKED);
}

ZTEST(safety, test_display_grace_never_delays_reverse)
{
	nova_safety_init(&s);
	nova_safety_running(&s, true, 1000);
	zassert_equal(at(1000, NOVA_CARD_READY), NOVA_WHY_NONE);
	nova_safety_gear(&s, NOVA_GEAR_R, 1100);
	zassert_equal(nova_safety_eval(&s, 1100), NOVA_WHY_REVERSE);
	zassert_false(s.vid_sel);
}

ZTEST(safety, test_unknown_gear_is_not_a_gear)
{
	uint32_t t = happy();

	/* values we can't read keep arriving: the last known gear goes stale */
	for (uint32_t k = 0; k <= NOVA_GEAR_STALE_MS; k += 10) {
		nova_safety_gear(&s, NOVA_GEAR_UNKNOWN, t + k);
		nova_safety_heartbeat(&s, true, t + k);
		nova_safety_eval(&s, t + k);
	}
	zassert_equal(nova_safety_eval(&s, t + NOVA_GEAR_STALE_MS), NOVA_WHY_GEAR_STALE);
	zassert_equal(nova_safety_gear_now(&s, t + NOVA_GEAR_STALE_MS), NOVA_GEAR_UNKNOWN);
	/* reverse, then unreadable: still reverse, and the hold starts when a real gear follows */
	nova_safety_gear(&s, NOVA_GEAR_R, t + 1000);
	nova_safety_gear(&s, NOVA_GEAR_UNKNOWN, t + 1100);
	nova_safety_heartbeat(&s, true, t + 1100);
	zassert_equal(nova_safety_eval(&s, t + 1100), NOVA_WHY_REVERSE);
	nova_safety_gear(&s, NOVA_GEAR_D, t + 1200);
	nova_safety_heartbeat(&s, true, t + 1200);
	zassert_equal(nova_safety_eval(&s, t + 1200), NOVA_WHY_REVERSE_HOLD);
	/* unreadable from the start: never seen */
	nova_safety_init(&s);
	nova_safety_running(&s, true, 0);
	nova_safety_gear(&s, NOVA_GEAR_UNKNOWN, 0);
	nova_safety_heartbeat(&s, true, 0);
	nova_safety_card(&s, CARD_OK);
	zassert_equal(nova_safety_eval(&s, 0), NOVA_WHY_GEAR_STALE);
}

ZTEST(safety, test_gear_for_reports)
{
	uint32_t t = happy();

	zassert_equal(nova_safety_gear_now(&s, t), NOVA_GEAR_D);
	zassert_equal(nova_safety_gear_now(&s, 1000 + NOVA_GEAR_STALE_MS), NOVA_GEAR_UNKNOWN, "stale");
	nova_safety_running(&s, false, t);
	nova_safety_running(&s, true, t + 10);
	zassert_equal(nova_safety_gear_now(&s, t + 10), NOVA_GEAR_UNKNOWN, "nothing kept from before a restart");
}

ZTEST(safety, test_input_newer_than_the_loop_time)
{
	uint32_t t = happy();

	/* a CAN or UART thread stamped its input 1 ms after the loop read the clock */
	nova_safety_gear(&s, NOVA_GEAR_D, t + 1);
	nova_safety_heartbeat(&s, true, t + 1);
	zassert_equal(nova_safety_eval(&s, t), NOVA_WHY_NONE);
	zassert_equal(nova_safety_gear_now(&s, t), NOVA_GEAR_D);
}

ZTEST(safety, test_restart_forgets_old_inputs)
{
	uint32_t t = happy();

	nova_safety_running(&s, false, t);
	nova_safety_running(&s, true, t + 10);
	zassert_equal(nova_safety_eval(&s, t + 10), NOVA_WHY_GEAR_STALE);
}

ZTEST(safety, test_time_wrap)
{
	nova_safety_init(&s);
	uint32_t t0 = 0xFFFFFF00u;

	nova_safety_running(&s, true, t0);
	nova_safety_gear(&s, NOVA_GEAR_D, t0);
	nova_safety_heartbeat(&s, true, t0);
	nova_safety_card(&s, CARD_OK);
	zassert_equal(nova_safety_eval(&s, t0 + 0x80), NOVA_WHY_NONE); /* wraps past 0 */
	zassert_equal(nova_safety_eval(&s, t0 + 0x80 + NOVA_GEAR_STALE_MS), NOVA_WHY_GEAR_STALE);
}

static struct nova_tx_in parked(void)
{
	return (struct nova_tx_in){.gear = NOVA_GEAR_P, .gear_seen = true, .gear_ms = 1000, .speed_seen = true,
				   .speed_ms = 1000, .v12_mv = 12600, .frames_configured = true};
}

ZTEST(safety, test_tx_gate)
{
	struct nova_tx_in in = parked();

	zassert_equal(nova_tx_gate(&in, 1100), 0);
	in.gear = NOVA_GEAR_D;
	zassert_equal(nova_tx_gate(&in, 1100), 1, "not in Park");
	in.gear = NOVA_GEAR_UNKNOWN;
	zassert_equal(nova_tx_gate(&in, 1100), 1, "gear unknown");
	in = parked();
	in.speed_centikmh = 50;
	zassert_equal(nova_tx_gate(&in, 1100), 1, "rolling");
	in = parked();
	in.v12_mv = 11900;
	zassert_equal(nova_tx_gate(&in, 1100), 2, "12 V low");
	in.v12_mv = 0;
	zassert_equal(nova_tx_gate(&in, 1100), 2, "12 V not measured");
	in = parked();
	in.frames_configured = false;
	zassert_equal(nova_tx_gate(&in, 1100), 3, "no frames for this car");
}

ZTEST(safety, test_tx_gate_needs_fresh_inputs)
{
	struct nova_tx_in in = parked();

	zassert_equal(nova_tx_gate(&in, 1000 + NOVA_GEAR_STALE_MS), 1, "Park seen too long ago");
	in.gear_ms = in.speed_ms = 1101;
	zassert_equal(nova_tx_gate(&in, 1100), 0, "stamped 1 ms after the clock was read");
	in = parked();
	in.gear_ms = 1500;
	zassert_equal(nova_tx_gate(&in, 1600), 1, "speed too old");
	in = parked();
	in.gear_seen = false;
	zassert_equal(nova_tx_gate(&in, 1100), 1, "no gear yet");
	in = parked();
	in.speed_seen = false;
	zassert_equal(nova_tx_gate(&in, 1100), 1, "no speed yet");
}

ZTEST_SUITE(safety, NULL, NULL, NULL, NULL, NULL);
