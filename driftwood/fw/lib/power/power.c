/* Supervisor power state machine. See include/nova_power.h. */
#include "nova_power.h"

#include <string.h>

/* true when `then` is at least ms ago. Other threads write the times, so one can be a little newer than the
 * loop's `now`: up to NOVA_TIME_AHEAD_MS ahead counts as "just now", not as 49 days ago. */
static bool since(uint32_t now, uint32_t then, uint32_t ms)
{
	uint32_t age = now - then;

	return age < UINT32_MAX - NOVA_TIME_AHEAD_MS && age >= ms;
}

static bool car_awake(const struct nova_power_in *in, uint32_t now)
{
	return in->sw12_on || (in->can_seen && !since(now, in->last_can_ms, NOVA_WAKE_CAN_MS));
}

static void enter(struct nova_power *p, enum nova_pstate s, uint32_t now)
{
	p->state = s;
	p->entered_ms = now;
}

static void pulse(struct nova_power *p, bool reset, uint32_t now)
{
	p->pulse_is_reset = reset;
	p->pulse_active = true;
	p->pulse_start_ms = now;
}

void nova_power_init(struct nova_power *p, uint32_t now_ms)
{
	memset(p, 0, sizeof(*p));
	enter(p, NOVA_P_SLEEP, now_ms);
}

void nova_power_resume(struct nova_power *p, uint32_t now_ms)
{
	memset(p, 0, sizeof(*p));
	enter(p, NOVA_P_BOOT, now_ms);
}

void nova_power_step(struct nova_power *p, const struct nova_power_in *in, uint32_t now,
		     struct nova_power_out *out)
{
	memset(out, 0, sizeof(*out));

	switch (p->state) {
	case NOVA_P_SLEEP:
		/* after a shutdown the rails stay off long enough for the module to really lose power */
		if (p->min_off && since(now, p->entered_ms, NOVA_MIN_OFF_MS)) {
			p->min_off = false;
		}
		if (!p->min_off && car_awake(in, now)) {
			enter(p, NOVA_P_BOOT, now);
			p->resets = 0;
			pulse(p, false, now);
		}
		break;
	case NOVA_P_BOOT:
		if (in->hb_seen && !since(now, in->last_hb_ms, NOVA_RUN_LOST_MS)) {
			enter(p, NOVA_P_RUN, now);
		} else if (!car_awake(in, now) && since(now, p->entered_ms, NOVA_BOOT_TIMEOUT_MS)) {
			/* a short wake (one CAN burst): the module still gets the time to start, and is then shut
			 * down from RUN; its power is never cut while its OS is starting */
			enter(p, NOVA_P_SHUTDOWN, now);
			p->acked = false;
			p->req_sent_ms = now;
		} else if (since(now, p->entered_ms, NOVA_BOOT_TIMEOUT_MS) && p->resets < NOVA_MAX_RESETS) {
			p->resets++;
			p->entered_ms = now;
			pulse(p, true, now);
		}
		break;
	case NOVA_P_RUN:
		if (!in->sw12_on && (!in->can_seen || since(now, in->last_can_ms, NOVA_SLEEP_QUIET_MS))) {
			enter(p, NOVA_P_SHUTDOWN, now);
			p->acked = false;
			p->req_sent_ms = now;
		} else if (since(now, in->last_hb_ms, NOVA_RUN_LOST_MS) && p->resets < NOVA_MAX_RESETS) {
			p->resets++;
			enter(p, NOVA_P_BOOT, now);
			pulse(p, true, now);
		} else if (since(now, in->last_hb_ms, NOVA_RUN_LOST_MS)) {
			p->entered_ms = now; /* out of resets: the healthy time below starts again */
		} else if (since(now, p->entered_ms, NOVA_HEALTHY_MS)) {
			p->resets = 0; /* running well: the resets it took to get here are forgotten */
		}
		break;
	case NOVA_P_SHUTDOWN:
		if (in->shutdown_ack && !p->acked) {
			p->acked = true;
			p->ack_ms = now;
		}
		if (p->acked ? since(now, p->ack_ms, NOVA_SHUTDOWN_GRACE_MS) :
			       since(now, p->entered_ms, NOVA_SHUTDOWN_MAX_MS)) {
			enter(p, NOVA_P_SLEEP, now);
			p->min_off = true;
		} else if (!p->acked && in->sw12_on) {
			/* the driver came back before the module agreed: keep going. A module that hasn't been
			 * heard from lately gets a full boot time, not an instant reset. */
			enter(p, in->hb_seen && !since(now, in->last_hb_ms, NOVA_RUN_LOST_MS) ? NOVA_P_RUN : NOVA_P_BOOT,
			      now);
		}
		break;
	}

	bool on = p->state != NOVA_P_SLEEP;

	out->rail_5v = on;
	out->rail_3v3m = on;
	out->card_run = on;
	out->vid_active = p->state == NOVA_P_RUN;
	if (p->pulse_active &&
	    (!on || since(now, p->pulse_start_ms, p->pulse_is_reset ? NOVA_RESET_MS : NOVA_PWRBTN_MS))) {
		p->pulse_active = false;
	}
	if (p->pulse_active) {
		out->smarc_pwrbtn = !p->pulse_is_reset;
		out->smarc_reset = p->pulse_is_reset;
	}
	if (p->state == NOVA_P_SHUTDOWN) {
		out->smarc_sleep = true;
		/* repeat the request once a second until acknowledged */
		if (!p->acked && (since(now, p->req_sent_ms, 1000u) || p->entered_ms == now)) {
			out->send_shutdown_req = true;
			p->req_sent_ms = now;
		}
	}
}
