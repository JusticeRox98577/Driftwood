/* Video-select rules. See include/nova_safety.h. Times are uint32 ms and wrap safely. */
#include "nova_safety.h"

#include <string.h>

/* Other threads write the times, so one can be a little newer than the loop's `now`: up to
 * NOVA_SAFETY_AHEAD_MS ahead counts as "just now", not as 49 days ago. */
static bool older_than(uint32_t now, uint32_t then, uint32_t ms)
{
	uint32_t age = now - then;

	return age < UINT32_MAX - NOVA_SAFETY_AHEAD_MS && age >= ms;
}

void nova_safety_init(struct nova_safety *s)
{
	memset(s, 0, sizeof(*s));
}

void nova_safety_running(struct nova_safety *s, bool running, uint32_t now_ms)
{
	if (running && !s->running) {
		/* a fresh start: no gear or heartbeat is trusted from before */
		s->gear = NOVA_GEAR_UNKNOWN;
		s->gear_seen = false;
		s->hb_seen = false;
		s->gear_ms = now_ms;
		s->hb_ms = now_ms;
	}
	s->running = running;
}

void nova_safety_gear(struct nova_safety *s, enum nova_gear gear, uint32_t now_ms)
{
	if (gear == NOVA_GEAR_UNKNOWN) {
		return; /* a value we can't read is not a gear: the last known one goes stale (factory picture) */
	}
	if (s->gear == NOVA_GEAR_R && gear != NOVA_GEAR_R) {
		s->reverse_left_ms = now_ms;
		s->reverse_hold = true;
	}
	s->gear = gear;
	s->gear_seen = true;
	s->gear_ms = now_ms;
}

void nova_safety_heartbeat(struct nova_safety *s, bool wants_nova, uint32_t now_ms)
{
	s->hb_seen = true;
	s->hb_ms = now_ms;
	s->wants_nova = wants_nova;
}

void nova_safety_card(struct nova_safety *s, uint8_t status)
{
	s->card = status;
	s->card_seen = true;
}

enum nova_gear nova_safety_gear_now(const struct nova_safety *s, uint32_t now_ms)
{
	return s->gear_seen && !older_than(now_ms, s->gear_ms, NOVA_GEAR_STALE_MS) ? s->gear : NOVA_GEAR_UNKNOWN;
}

/* The card can only see the display once its relays have closed, so a takeover starts without SER_LOCK and
 * must have it NOVA_SER_LOCK_MS later. Without it: factory picture, and no new try for NOVA_SER_RETRY_MS. */
static bool display_ok(struct nova_safety *s, uint32_t now_ms)
{
	if (s->card & NOVA_CARD_SER_LOCK) {
		return true;
	}
	if (!s->vid_sel) {
		return !s->ser_wait || older_than(now_ms, s->ser_wait_ms, NOVA_SER_RETRY_MS);
	}
	if (!older_than(now_ms, s->take_ms, NOVA_SER_LOCK_MS)) {
		return true;
	}
	s->ser_wait = true;
	s->ser_wait_ms = now_ms;
	return false;
}

enum nova_why nova_safety_eval(struct nova_safety *s, uint32_t now_ms)
{
	enum nova_why why = NOVA_WHY_NONE;

	if (!s->running) {
		why = NOVA_WHY_NOT_RUNNING;
	} else if (s->gear == NOVA_GEAR_R && s->gear_seen) {
		why = NOVA_WHY_REVERSE;
	} else if (!s->gear_seen || older_than(now_ms, s->gear_ms, NOVA_GEAR_STALE_MS)) {
		why = NOVA_WHY_GEAR_STALE;
	} else if (s->reverse_hold && !older_than(now_ms, s->reverse_left_ms, NOVA_REVERSE_HOLD_MS)) {
		why = NOVA_WHY_REVERSE_HOLD;
	} else if (!s->hb_seen || older_than(now_ms, s->hb_ms, NOVA_HEARTBEAT_TIMEOUT_MS)) {
		why = NOVA_WHY_NO_HEARTBEAT;
	} else if (!s->wants_nova) {
		why = NOVA_WHY_NOT_REQUESTED;
	} else if (s->card_seen && (s->card & NOVA_CARD_DIP_OFF)) {
		why = NOVA_WHY_DIP_DISABLED;
	} else if (!s->card_seen || !(s->card & NOVA_CARD_READY)) {
		why = NOVA_WHY_CARD_NOT_READY;
	} else if (!display_ok(s, now_ms)) {
		why = NOVA_WHY_DISPLAY_UNLOCKED;
	}
	if (s->reverse_hold && older_than(now_ms, s->reverse_left_ms, NOVA_REVERSE_HOLD_MS)) {
		s->reverse_hold = false;
	}
	if (why == NOVA_WHY_NONE && !s->vid_sel) {
		s->take_ms = now_ms;
		s->ser_wait = false;
	}
	s->vid_sel = (why == NOVA_WHY_NONE);
	return why;
}

int nova_tx_gate(const struct nova_tx_in *in, uint32_t now_ms)
{
	if (!in->gear_seen || older_than(now_ms, in->gear_ms, NOVA_GEAR_STALE_MS) || in->gear != NOVA_GEAR_P ||
	    !in->speed_seen || older_than(now_ms, in->speed_ms, NOVA_GEAR_STALE_MS) || in->speed_centikmh != 0) {
		return 1; /* NL_TX_NOT_PARKED: also when gear or speed is unknown or old */
	}
	if (in->v12_mv < NOVA_TX_MIN_MV) {
		return 2; /* NL_TX_LOW_BATTERY: also when the 12 V isn't measured yet */
	}
	if (!in->frames_configured) {
		return 3; /* NL_TX_NOT_CONFIGURED */
	}
	return 0; /* NL_TX_SENT */
}
