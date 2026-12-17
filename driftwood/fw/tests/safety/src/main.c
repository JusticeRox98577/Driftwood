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
	nova_safety_card(&s, NOVA_CARD_READY);
	zassert_equal(nova_safety_eval(&s, t), NOVA_WHY_DISPLAY_UNLOCKED);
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

ZTEST(safety, test_tx_gate)
{
	zassert_equal(nova_tx_gate(NOVA_GEAR_P, 0, 12600, true), 0);
	zassert_equal(nova_tx_gate(NOVA_GEAR_D, 0, 12600, true), 1, "not in Park");
	zassert_equal(nova_tx_gate(NOVA_GEAR_P, 50, 12600, true), 1, "rolling");
	zassert_equal(nova_tx_gate(NOVA_GEAR_UNKNOWN, 0, 12600, true), 1, "gear unknown");
	zassert_equal(nova_tx_gate(NOVA_GEAR_P, 0, 11900, true), 2, "12 V low");
	zassert_equal(nova_tx_gate(NOVA_GEAR_P, 0, 0, true), 2, "12 V not measured");
	zassert_equal(nova_tx_gate(NOVA_GEAR_P, 0, 12600, false), 3, "no frames for this car");
}

ZTEST_SUITE(safety, NULL, NULL, NULL, NULL, NULL);
