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

/* wake, first heartbeat, RUN */
static void to_run(void)
{
	in.sw12_on = true;
	run_for(20);
	in.hb_seen = true;
	in.last_hb_ms = now;
	run_for(10);
	zassert_equal(p.state, NOVA_P_RUN);
}

ZTEST(power, test_input_newer_than_the_loop_time)
{
	to_run();
	/* the UART thread stamped a heartbeat 1 ms after the loop read the clock */
	now += 10;
	in.last_hb_ms = now + 1;
	nova_power_step(&p, &in, now, &out);
	zassert_equal(p.state, NOVA_P_RUN, "no reset of a running module");
	zassert_false(out.smarc_reset);
	/* the same for a CAN frame */
	in.sw12_on = false;
	in.can_seen = true;
	in.last_can_ms = now + 11;
	in.last_hb_ms = now;
	run_for(10);
	zassert_equal(p.state, NOVA_P_RUN);
	/* and in BOOT */
	before(NULL);
	in.sw12_on = true;
	run_for(20);
	in.hb_seen = true;
	in.last_hb_ms = now + 11;
	run_for(10);
	zassert_equal(p.state, NOVA_P_RUN);
}

ZTEST(power, test_driver_returns_to_a_silent_module)
{
	to_run();
	in.can_seen = true;
	in.last_can_ms = now; /* the car goes quiet now: SHUTDOWN in 10 s */
	in.sw12_on = false;
	run_for(NOVA_SLEEP_QUIET_MS + 20);
	zassert_equal(p.state, NOVA_P_SHUTDOWN);
	run_for(NOVA_SHUTDOWN_MAX_MS - 5000); /* no heartbeat since the last one, 35 s ago, and no ack */
	zassert_equal(p.state, NOVA_P_SHUTDOWN, "the driver comes back before the rails go off");
	in.sw12_on = true;
	run_for(10);
	zassert_equal(p.state, NOVA_P_BOOT, "a full boot time");
	zassert_false(out.smarc_reset, "not reset at once");
	run_for(NOVA_BOOT_TIMEOUT_MS - 1000);
	zassert_false(out.smarc_reset);
	run_for(1100);
	zassert_equal(p.resets, 1);
}

ZTEST(power, test_short_can_wake_never_cuts_a_booting_module)
{
	in.can_seen = true;
	in.last_can_ms = now;
	run_for(10);
	zassert_equal(p.state, NOVA_P_BOOT);
	run_for(40000); /* one burst, then quiet: the module takes 40 s to start */
	zassert_equal(p.state, NOVA_P_BOOT);
	zassert_true(out.rail_5v);
	in.hb_seen = true;
	in.last_hb_ms = now;
	run_for(20);
	zassert_equal(p.state, NOVA_P_SHUTDOWN, "up, and the car is quiet: an orderly shutdown");
	/* and without a module the rails still go off again, without resets */
	before(NULL);
	in.can_seen = true;
	in.last_can_ms = now;
	run_for(NOVA_BOOT_TIMEOUT_MS + NOVA_SHUTDOWN_MAX_MS + 100);
	zassert_equal(p.state, NOVA_P_SLEEP);
	zassert_equal(p.resets, 0);
}

ZTEST(power, test_late_ack_still_gets_its_halt_time)
{
	to_run();
	in.sw12_on = false; /* no CAN was seen: the shutdown starts at once */
	run_for(NOVA_SHUTDOWN_MAX_MS - 1000);
	in.shutdown_ack = true;
	run_for(NOVA_SHUTDOWN_GRACE_MS - 100);
	zassert_equal(p.state, NOVA_P_SHUTDOWN);
	zassert_true(out.rail_5v);
	run_for(200);
	zassert_equal(p.state, NOVA_P_SLEEP);
}

ZTEST(power, test_rails_stay_off_between_shutdown_and_boot)
{
	to_run();
	in.sw12_on = false;
	run_for(NOVA_SLEEP_QUIET_MS + 20);
	in.shutdown_ack = true;
	run_for(10);
	in.sw12_on = true; /* the driver is back after the module agreed to halt */
	run_for(NOVA_SHUTDOWN_GRACE_MS);
	zassert_equal(p.state, NOVA_P_SLEEP);
	in.shutdown_ack = false;
	in.hb_seen = false;
	run_for(NOVA_MIN_OFF_MS - 100);
	zassert_equal(p.state, NOVA_P_SLEEP);
	zassert_false(out.rail_5v);
	run_for(200);
	zassert_equal(p.state, NOVA_P_BOOT);
	zassert_true(out.smarc_pwrbtn);
}

ZTEST(power, test_resets_forgotten_after_a_healthy_run)
{
	to_run();
	for (uint32_t k = 0; k < 2 * NOVA_MAX_RESETS; k++) {
		run_for(NOVA_RUN_LOST_MS + 20); /* the module hangs */
		zassert_equal(p.state, NOVA_P_BOOT, "reset %u", k);
		for (uint32_t t = 0; t < NOVA_HEALTHY_MS + 100; t += 100) { /* comes back and runs well */
			in.last_hb_ms = now;
			run_for(100);
		}
		zassert_equal(p.state, NOVA_P_RUN);
		zassert_equal(p.resets, 0);
	}
}

ZTEST(power, test_pulse_does_not_come_back)
{
	in.sw12_on = true;
	run_for(NOVA_PWRBTN_MS + 50);
	zassert_false(out.smarc_pwrbtn);
	in.hb_seen = true;
	in.last_hb_ms = now;
	run_for(10);
	now += 0x80000000u; /* 25 days on */
	in.last_hb_ms = now;
	run_for(10);
	zassert_equal(p.state, NOVA_P_RUN);
	zassert_false(out.smarc_pwrbtn);
}

ZTEST(power, test_resume_with_the_rails_on)
{
	nova_power_resume(&p, now);
	in.sw12_on = true;
	run_for(10);
	zassert_equal(p.state, NOVA_P_BOOT);
	zassert_true(out.rail_5v && out.rail_3v3m && out.card_run);
	zassert_false(out.smarc_pwrbtn, "the module is running: no button press");
	in.hb_seen = true;
	in.last_hb_ms = now;
	run_for(10);
	zassert_equal(p.state, NOVA_P_RUN);
}

ZTEST_SUITE(power, NULL, NULL, before, NULL, NULL);
