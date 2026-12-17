#include <zephyr/ztest.h>
#include <string.h>
#include "nova_power.h"

static struct nova_power p;
static struct nova_power_in in;
static struct nova_power_out out;
static uint32_t now;

static void run_for(uint32_t ms)
{
	for (uint32_t k = 0; k < ms; k += 10) {
		now += 10;
		nova_power_step(&p, &in, now, &out);
	}
}

static void before(void *f)
{
	ARG_UNUSED(f);
	now = 0;
	memset(&in, 0, sizeof(in));
	nova_power_init(&p, now);
}

ZTEST(power, test_sleeps_until_woken)
{
	run_for(5000);
	zassert_equal(p.state, NOVA_P_SLEEP);
	zassert_false(out.rail_5v);
	zassert_false(out.vid_active);
}

ZTEST(power, test_wake_on_switched_12v_and_boot_to_run)
{
	in.sw12_on = true;
	run_for(20);
	zassert_equal(p.state, NOVA_P_BOOT);
	zassert_true(out.rail_5v && out.rail_3v3m && out.card_run);
	zassert_true(out.smarc_pwrbtn, "power button pulse at boot");
	zassert_false(out.vid_active);
	run_for(NOVA_PWRBTN_MS);
	zassert_false(out.smarc_pwrbtn);
	in.hb_seen = true;
	in.last_hb_ms = now;
	run_for(10);
	zassert_equal(p.state, NOVA_P_RUN);
	zassert_true(out.vid_active);
}

ZTEST(power, test_wake_on_can)
{
	in.can_seen = true;
	in.last_can_ms = now;
	run_for(10);
	zassert_equal(p.state, NOVA_P_BOOT);
}

ZTEST(power, test_boot_timeout_resets_module_limited_times)
{
	in.sw12_on = true;
	run_for(20);
	int resets = 0;
	bool was = false;

	for (int k = 0; k < 6; k++) {
		for (uint32_t t = 0; t < NOVA_BOOT_TIMEOUT_MS + 200; t += 10) {
			run_for(10);
			if (out.smarc_reset && !was) {
				resets++;
			}
			was = out.smarc_reset;
		}
	}
	zassert_equal(resets, NOVA_MAX_RESETS);
	zassert_equal(p.state, NOVA_P_BOOT);
}

ZTEST(power, test_shutdown_after_quiet_and_ack)
{
	in.sw12_on = true;
	run_for(20);
	in.hb_seen = true;
	in.last_hb_ms = now;
	run_for(10);
	zassert_equal(p.state, NOVA_P_RUN);
	/* driver leaves: switched 12 V off, CAN stops */
	in.sw12_on = false;
	in.can_seen = true;
	in.last_can_ms = now;
	for (uint32_t t = 0; t < NOVA_SLEEP_QUIET_MS - 100; t += 10) {
		in.last_hb_ms = now;
		run_for(10);
	}
	zassert_equal(p.state, NOVA_P_RUN);
	bool asked = false;

	for (uint32_t t = 0; t < 200; t += 10) {
		in.last_hb_ms = now;
		run_for(10);
		asked |= out.send_shutdown_req;
	}
	zassert_equal(p.state, NOVA_P_SHUTDOWN);
	zassert_true(asked);
	zassert_true(out.smarc_sleep);
	zassert_false(out.vid_active);
	in.shutdown_ack = true;
	run_for(NOVA_SHUTDOWN_GRACE_MS + 20);
	zassert_equal(p.state, NOVA_P_SLEEP);
	zassert_false(out.rail_5v);
}

ZTEST(power, test_shutdown_gives_up_waiting)
{
	in.sw12_on = true;
	run_for(20);
	in.hb_seen = true;
	in.last_hb_ms = now;
	run_for(10);
	in.sw12_on = false;
	run_for(NOVA_SLEEP_QUIET_MS + 20);
	zassert_equal(p.state, NOVA_P_SHUTDOWN);
	run_for(NOVA_SHUTDOWN_MAX_MS + 20);
	zassert_equal(p.state, NOVA_P_SLEEP);
}

ZTEST(power, test_driver_returns_during_shutdown)
{
	in.sw12_on = true;
	run_for(20);
	in.hb_seen = true;
	in.last_hb_ms = now;
	run_for(10);
	in.sw12_on = false;
	run_for(NOVA_SLEEP_QUIET_MS + 20);
	zassert_equal(p.state, NOVA_P_SHUTDOWN);
	in.sw12_on = true;
	in.last_hb_ms = now;
	run_for(10);
	zassert_equal(p.state, NOVA_P_RUN);
}

ZTEST_SUITE(power, NULL, NULL, before, NULL, NULL);
