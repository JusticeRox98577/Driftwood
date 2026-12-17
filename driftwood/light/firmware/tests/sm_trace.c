/*
 * Trace driver for tests/test_state_machine.py: runs the C car state machine,
 * alerts and upload scheduler on a scenario read from stdin and prints one
 * line per step, so the Python mirror can be compared with the C code.
 *
 *   sm_trace [measure_awake_s]
 *
 * Input lines:  up mv act fitted cal net retry_after kind meas
 *   kind 0: a stored measurement (then a check-in if one is due; the CAN
 *           domain is paused for it, as main.c does)
 *   kind 1: a CAN watch tick (meas 0 = no voltage sample: radio connected)
 *   kind 2: a reset at uptime up (the next lines count uptime from 0 again)
 * Output lines:
 *   kind 0: state flags ev can_on can_off can_secs opened cleared upload why wait next fails paused pause_secs
 *   kind 1: W state off secs can_on ov_skip
 *   kind 2: R unconfirmed up_since_boot_ci protect_done revoked_left_s
 */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "ol_alerts.h"
#include "ol_carsm.h"
#include "ol_sched.h"

static ol_settings_t st;
static ol_carsm_t sm;
static ol_alerts_t al;
static ol_sched_t sc;
static ol_sched_saved_t sv; /* what main.c persists */
static uint32_t up_mark;    /* uptime already added to sv.up_since_boot_ci */

static void boot(void)
{
	ol_carsm_init(&sm);
	ol_alerts_init(&al);
	ol_sched_init(&sc, 0, &sv);
	up_mark = 0;
}

int main(int argc, char **argv)
{
	unsigned long up, act, fitted, cal, net, ra, kind, meas;
	long mv;

	ol_settings_defaults(&st);
	if (argc > 1) {
		st.measure_awake_s = (uint32_t)strtoul(argv[1], NULL, 10);
	}
	memset(&sv, 0, sizeof(sv));
	sv.unconfirmed = 1;
	boot();

	while (scanf("%lu %ld %lu %lu %lu %lu %lu %lu %lu", &up, &mv, &act, &fitted, &cal, &net, &ra, &kind, &meas) ==
	       9) {
		if (kind == 1u) {
			ol_carsm_watch_t wi;
			uint32_t secs = 0;
			bool off;

			wi.up = (uint32_t)up;
			wi.mv = (int32_t)mv;
			wi.measured = meas != 0u && ol_carsm_should_measure(&sm);
			wi.can_activity = (uint32_t)act;
			off = ol_carsm_can_watch(&sm, &st, &wi, &secs);
			printf("W %d %d %lu %d %d\n", (int)sm.state, off ? 1 : 0, (unsigned long)secs, sm.can_on ? 1 : 0,
			       sm.ov_skip_next ? 1 : 0);
		} else if (kind == 2u) {
			ol_sched_save(&sc, (uint32_t)up, &sv);
			sv.up_since_boot_ci += (uint32_t)up - up_mark;
			sv.unconfirmed++;
			printf("R %lu %lu %d %lu\n", (unsigned long)sv.unconfirmed, (unsigned long)sv.up_since_boot_ci,
			       sv.protect_done ? 1 : 0, (unsigned long)sv.revoked_left_s);
			boot();
		} else {
			ol_carsm_in_t in;
			ol_carsm_out_t o;
			ol_alerts_out_t ao;
			ol_sched_in_t si;
			uint8_t why = 0;
			uint32_t wait = 0, psecs = 0;
			int w = -1, paused = 0;
			unsigned ev = 0;

			in.up = (uint32_t)up;
			in.mv = (int32_t)mv;
			in.measured = ol_carsm_should_measure(&sm);
			in.cal_pending = cal != 0u;
			in.can_fitted = fitted != 0u;
			in.can_activity = (uint32_t)act;
			ol_carsm_step(&sm, &st, &in, &o);
			ol_alerts_step(&al, &st, (uint32_t)up, in.measured ? (int32_t)mv : 0, o.flags, &ao);
			if (o.flush_upload) {
				ol_sched_flush(&sc);
			}
			if (o.protect_upload) {
				ol_sched_protect(&sc);
			}
			if (ao.upload != 0u) {
				ol_sched_alert(&sc);
			}
			ev = (o.awake_start ? 1u : 0u) | (o.awake_end ? 2u : 0u) | (o.protect_enter ? 4u : 0u) |
			     (o.protect_exit ? 8u : 0u) | (o.flush_upload ? 16u : 0u) | (o.protect_upload ? 32u : 0u);
			si.now_up = (uint32_t)up;
			si.car = sm.state;
			si.upload_asleep_s = st.upload_asleep_s;
			si.upload_awake_s = st.upload_awake_s;
			si.budget = OL_BUDGET_NORMAL;
			if (ol_sched_poll(&sc, &si, &why, &wait)) {
				const bool boot_now = sc.boot_pending;

				w = why;
				ol_sched_begin(&sc, &si, why);
				if (boot_now) {
					sv.up_since_boot_ci = 0;
					up_mark = (uint32_t)up;
				}
				paused = ol_carsm_can_pause(&sm, (uint32_t)up, &psecs) ? 1 : 0;
				ol_sched_done(&sc, &si, (ol_net_result_t)net, (uint32_t)ra);
				if ((ol_net_result_t)net == OL_NET_OK) {
					sv.unconfirmed = 0;
				}
			}
			printf("%d %u %u %d %d %lu %u %u %u %d %lu %lu %lu %d %lu\n", (int)sm.state, (unsigned)o.flags, ev,
			       o.can_on ? 1 : 0, o.can_off ? 1 : 0, (unsigned long)o.can_on_secs, (unsigned)ao.opened,
			       (unsigned)ao.cleared, (unsigned)ao.upload, w, (unsigned long)wait,
			       (unsigned long)o.next_measure_s, (unsigned long)sc.fails, paused, (unsigned long)psecs);
		}
	}
	return 0;
}
