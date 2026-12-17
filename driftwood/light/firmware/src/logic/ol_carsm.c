#include "ol_carsm.h"

void ol_carsm_init(ol_carsm_t *sm)
{
	sm->state = OL_CAR_BOOT;
	sm->below_n = 0;
	sm->asleep_ref = false;
	sm->asleep_since_up = 0;
	sm->awake_since_up = 0;
	sm->first_after_reset = true;
	sm->ov_skip_next = false;
	sm->can_on = false;
	sm->can_latched_off = false;
	sm->can_on_since_up = 0;
	sm->can_last_activity_up = 0;
	sm->can_dip_off = false;
	sm->can_dip_ok = 0;
}

bool ol_carsm_should_measure(const ol_carsm_t *sm)
{
	return !sm->ov_skip_next;
}

static void clear_out(ol_carsm_out_t *out)
{
	out->flags = 0;
	out->awake_start = false;
	out->awake_end = false;
	out->awake_secs = 0;
	out->protect_enter = false;
	out->protect_exit = false;
	out->can_on = false;
	out->can_off = false;
	out->can_on_secs = 0;
	out->flush_upload = false;
	out->protect_upload = false;
	out->next_measure_s = 0;
}

static void enter_awake(ol_carsm_t *sm, uint32_t up, ol_carsm_out_t *out)
{
	sm->state = OL_CAR_AWAKE;
	sm->awake_since_up = up;
	sm->below_n = 0;
	sm->can_latched_off = false; /* a new wake gets a new chance to power CAN */
	sm->can_dip_off = false;
	sm->can_dip_ok = 0;
	out->awake_start = true;
}

static void enter_protect(ol_carsm_t *sm, ol_carsm_out_t *out)
{
	sm->state = OL_CAR_PROTECT;
	out->protect_enter = true;
	out->protect_upload = true;
}

/* PARKED rules (also used for the first reading after boot and after leaving PROTECT). */
static void eval_parked(ol_carsm_t *sm, const ol_settings_t *s, uint32_t up, int32_t mv, ol_carsm_out_t *out)
{
	if (mv >= s->awake_mv) {
		enter_awake(sm, up, out);
	} else if (mv < s->protect_mv) {
		enter_protect(sm, out);
	} else {
		sm->state = OL_CAR_PARKED;
	}
}

static void step_measured(ol_carsm_t *sm, const ol_settings_t *s, const ol_carsm_in_t *in, ol_carsm_out_t *out)
{
	const int32_t mv = in->mv;
	const bool reading_awake = mv >= s->awake_mv;

	if (mv >= OL_OV_GUARD_MV) {
		sm->ov_skip_next = true;
	}

	switch (sm->state) {
	case OL_CAR_BOOT:
	case OL_CAR_PARKED:
		eval_parked(sm, s, in->up, mv, out);
		break;
	case OL_CAR_AWAKE:
		if (reading_awake) {
			sm->below_n = 0;
		} else {
			sm->below_n++;
			if (sm->below_n >= OL_AWAKE_EXIT_READINGS) {
				out->awake_end = true;
				out->awake_secs = ol_elapsed(in->up, sm->awake_since_up);
				sm->below_n = 0;
				if (mv < s->protect_mv) {
					enter_protect(sm, out);
				} else {
					sm->state = OL_CAR_PARKED;
					out->flush_upload = true;
				}
			}
		}
		break;
	case OL_CAR_PROTECT:
		if (mv >= s->protect_mv + OL_PROTECT_RESUME_MV) {
			out->protect_exit = true;
			sm->state = OL_CAR_PARKED;
			eval_parked(sm, s, in->up, mv, out);
		}
		break;
	default:
		sm->state = OL_CAR_PARKED;
		break;
	}

	/* Resting: below the awake threshold for at least 30 min of observation. */
	if (reading_awake) {
		sm->asleep_ref = false;
		out->flags |= OL_FL_AWAKE;
	} else {
		if (!sm->asleep_ref) {
			sm->asleep_ref = true;
			sm->asleep_since_up = in->up;
		}
		if (ol_elapsed(in->up, sm->asleep_since_up) >= OL_RESTING_AFTER_S) {
			out->flags |= OL_FL_RESTING;
		}
	}
}

/*
 * A reading below the awake threshold while AWAKE means the DC-DC is not
 * charging right now: the CAN domain goes off at once (OL_CAN_WATCH_S in
 * ol_common.h) and comes back after OL_CAN_DIP_RESUME_READINGS stored readings
 * in a row above the threshold (watch readings only ever cut).
 */
static void can_dip(ol_carsm_t *sm, const ol_settings_t *s, bool measured, int32_t mv, bool stored)
{
	if (!measured || sm->state != OL_CAR_AWAKE) {
		return;
	}
	if (mv < s->awake_mv) {
		sm->can_dip_off = true;
		sm->can_dip_ok = 0;
	} else if (stored && sm->can_dip_off) {
		sm->can_dip_ok++;
		if (sm->can_dip_ok >= OL_CAN_DIP_RESUME_READINGS) {
			sm->can_dip_off = false;
			sm->can_dip_ok = 0;
		}
	}
}

static void step_can(ol_carsm_t *sm, const ol_settings_t *s, const ol_carsm_in_t *in, ol_carsm_out_t *out)
{
	bool want;

	can_dip(sm, s, in->measured, in->mv, true);
	/* The only condition under which the domain may be on (D7.4 path (a)). */
	want = in->can_fitted && sm->state == OL_CAR_AWAKE && !sm->can_latched_off && !sm->can_dip_off;

	if (sm->can_on) {
		if (in->can_activity > 0) {
			sm->can_last_activity_up = in->up;
		}
		if (!want) {
			sm->can_on = false;
			out->can_off = true;
			out->can_on_secs = ol_elapsed(in->up, sm->can_on_since_up);
		} else if (ol_elapsed(in->up, sm->can_last_activity_up) >= OL_CAN_SILENT_OFF_S) {
			sm->can_on = false;
			sm->can_latched_off = true;
			out->can_off = true;
			out->can_on_secs = ol_elapsed(in->up, sm->can_on_since_up);
		}
	} else if (want) {
		sm->can_on = true;
		sm->can_on_since_up = in->up;
		sm->can_last_activity_up = in->up;
		out->can_on = true;
	}
}

void ol_carsm_step(ol_carsm_t *sm, const ol_settings_t *s, const ol_carsm_in_t *in, ol_carsm_out_t *out)
{
	clear_out(out);

	if (sm->first_after_reset) {
		out->flags |= OL_FL_RESET;
		sm->first_after_reset = false;
	}
	if (in->cal_pending) {
		out->flags |= OL_FL_CALPEND;
	}

	if (in->measured) {
		step_measured(sm, s, in, out);
	} else {
		/* Skipped: no voltage, no state change. Measure again next time. */
		sm->ov_skip_next = false;
		out->flags |= OL_FL_SKIPPED;
		if (sm->state == OL_CAR_AWAKE) {
			out->flags |= OL_FL_AWAKE;
		}
	}
	if (sm->state == OL_CAR_PROTECT) {
		out->flags |= OL_FL_PROTECT;
	}

	step_can(sm, s, in, out);

	switch (sm->state) {
	case OL_CAR_AWAKE:
		out->next_measure_s = s->measure_awake_s;
		break;
	case OL_CAR_PROTECT:
		out->next_measure_s = s->measure_asleep_s;
		break;
	default:
		out->next_measure_s = s->measure_asleep_s;
		if (in->measured && in->mv >= s->awake_mv - OL_NEAR_AWAKE_MARGIN_MV) {
			out->next_measure_s = ol_min_u32(out->next_measure_s, OL_NEAR_AWAKE_MEASURE_S);
		}
		break;
	}
}

bool ol_carsm_can_watch(ol_carsm_t *sm, const ol_settings_t *s, const ol_carsm_watch_t *in, uint32_t *secs)
{
	*secs = 0;
	if (!sm->can_on) {
		return false;
	}
	if (in->measured && in->mv >= OL_OV_GUARD_MV) {
		sm->ov_skip_next = true; /* the next stored measurement is skipped, as after a stored reading */
	}
	if (in->can_activity > 0u) {
		sm->can_last_activity_up = in->up;
	}
	can_dip(sm, s, in->measured, in->mv, false);
	if (sm->state != OL_CAR_AWAKE || sm->can_dip_off) {
		sm->can_on = false;
	} else if (ol_elapsed(in->up, sm->can_last_activity_up) >= OL_CAN_SILENT_OFF_S) {
		sm->can_on = false;
		sm->can_latched_off = true;
	} else {
		return false;
	}
	*secs = ol_elapsed(in->up, sm->can_on_since_up);
	return true;
}

bool ol_carsm_can_pause(ol_carsm_t *sm, uint32_t up, uint32_t *secs)
{
	if (!sm->can_on) {
		*secs = 0;
		return false;
	}
	sm->can_on = false; /* not latched: the next AWAKE reading powers it again */
	*secs = ol_elapsed(up, sm->can_on_since_up);
	return true;
}

bool ol_carsm_can_force_off(ol_carsm_t *sm, uint32_t up, uint32_t *secs)
{
	if (!sm->can_on) {
		sm->can_latched_off = true;
		*secs = 0;
		return false;
	}
	sm->can_on = false;
	sm->can_latched_off = true;
	*secs = ol_elapsed(up, sm->can_on_since_up);
	return true;
}
