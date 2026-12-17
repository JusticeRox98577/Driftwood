#include "ol_alerts.h"

void ol_dropwin_reset(ol_dropwin_t *w)
{
	uint32_t i;

	for (i = 0; i < OL_DROP_NBUCKETS; i++) {
		w->b[i].used = false;
		w->b[i].slot = 0;
		w->b[i].t_max = 0;
		w->b[i].mv_max = 0;
	}
}

void ol_dropwin_add(ol_dropwin_t *w, uint32_t up, int32_t mv)
{
	uint32_t slot = up / OL_DROP_BUCKET_S;
	ol_drop_bucket_t *b = &w->b[slot % OL_DROP_NBUCKETS];

	if (!b->used || b->slot != slot) {
		b->used = true;
		b->slot = slot;
		b->t_max = up;
		b->mv_max = mv;
	} else if (mv >= b->mv_max) {
		b->t_max = up;
		b->mv_max = mv;
	}
}

bool ol_dropwin_max(const ol_dropwin_t *w, uint32_t now, uint32_t window_s, int32_t *mv)
{
	bool found = false;
	int32_t best = 0;
	uint32_t i;

	for (i = 0; i < OL_DROP_NBUCKETS; i++) {
		const ol_drop_bucket_t *b = &w->b[i];
		uint32_t age;

		if (!b->used || !ol_time_reached(now, b->t_max) || b->t_max == now) {
			continue;
		}
		age = now - b->t_max;
		if (age > window_s) {
			continue;
		}
		if (!found || b->mv_max > best) {
			best = b->mv_max;
			found = true;
		}
	}
	*mv = best;
	return found;
}

void ol_alerts_init(ol_alerts_t *a)
{
	int i;

	for (i = 0; i < OL_ALERT_COUNT; i++) {
		a->open[i] = false;
		a->upload_used[i] = false;
		a->upload_up[i] = 0;
	}
	a->drop_ref_mv = 0;
	ol_dropwin_reset(&a->win);
}

bool ol_alerts_upload_allowed(ol_alerts_t *a, int code, uint32_t up)
{
	if (code <= 0 || code >= OL_ALERT_COUNT) {
		return false;
	}
	if (a->upload_used[code] && ol_elapsed(up, a->upload_up[code]) < OL_ALERT_UPLOAD_GAP_S) {
		return false;
	}
	a->upload_used[code] = true;
	a->upload_up[code] = up;
	return true;
}

static void do_open(ol_alerts_t *a, int code, uint32_t up, ol_alerts_out_t *out)
{
	a->open[code] = true;
	out->opened |= (uint8_t)(1u << code);
	if (ol_alerts_upload_allowed(a, code, up)) {
		out->upload |= (uint8_t)(1u << code);
	}
}

static void do_clear(ol_alerts_t *a, int code, ol_alerts_out_t *out)
{
	a->open[code] = false;
	out->cleared |= (uint8_t)(1u << code);
}

static void step_low(ol_alerts_t *a, const ol_settings_t *s, uint32_t up, int32_t mv, ol_alerts_out_t *out)
{
	if (a->open[OL_ALERT_LOW_CRIT]) {
		if (mv >= s->low_crit_mv + OL_HYST_MV) {
			do_clear(a, OL_ALERT_LOW_CRIT, out);
		}
	} else if (mv < s->low_crit_mv) {
		do_open(a, OL_ALERT_LOW_CRIT, up, out);
		if (a->open[OL_ALERT_LOW_WARN]) {
			do_clear(a, OL_ALERT_LOW_WARN, out); /* crit closes an open warn */
		}
	}
	if (!a->open[OL_ALERT_LOW_CRIT]) {
		if (a->open[OL_ALERT_LOW_WARN]) {
			if (mv >= s->low_warn_mv + OL_HYST_MV) {
				do_clear(a, OL_ALERT_LOW_WARN, out);
			}
		} else if (mv < s->low_warn_mv) {
			/* mv >= low_crit_mv here: below it, crit would be open. */
			do_open(a, OL_ALERT_LOW_WARN, up, out);
		}
	}
}

static void step_drop(ol_alerts_t *a, const ol_settings_t *s, uint32_t up, int32_t mv, ol_alerts_out_t *out)
{
	int32_t hi;

	if (a->open[OL_ALERT_FAST_DROP]) {
		if (mv >= a->drop_ref_mv + OL_HYST_MV) {
			do_clear(a, OL_ALERT_FAST_DROP, out);
			/* Start the comparison base again from here so that a partial
			 * recovery does not reopen the alert straight away. */
			ol_dropwin_reset(&a->win);
		}
	} else if (ol_dropwin_max(&a->win, up, s->drop_window_s, &hi) && hi - mv >= s->drop_mv) {
		a->drop_ref_mv = mv;
		do_open(a, OL_ALERT_FAST_DROP, up, out);
	}
	ol_dropwin_add(&a->win, up, mv);
}

void ol_alerts_step(ol_alerts_t *a, const ol_settings_t *s, uint32_t up, int32_t mv, uint8_t flags,
		    ol_alerts_out_t *out)
{
	out->opened = 0;
	out->cleared = 0;
	out->upload = 0;

	if (flags & OL_FL_SKIPPED) {
		return; /* not measured */
	}
	if (flags & OL_FL_AWAKE) {
		/* Fast drop is only judged while asleep; an awake reading clears it
		 * and starts a new asleep run. */
		if (a->open[OL_ALERT_FAST_DROP]) {
			do_clear(a, OL_ALERT_FAST_DROP, out);
		}
		ol_dropwin_reset(&a->win);
		return;
	}
	step_drop(a, s, up, mv, out);

	/* Low resting voltage: resting readings only, never while calibration is pending. */
	if ((flags & OL_FL_RESTING) && !(flags & OL_FL_CALPEND)) {
		step_low(a, s, up, mv, out);
	}
}
