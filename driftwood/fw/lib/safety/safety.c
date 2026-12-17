/* Video-select rules. See include/nova_safety.h. Times are uint32 ms and wrap safely. */
#include "nova_safety.h"

#include <string.h>

static bool older_than(uint32_t now, uint32_t then, uint32_t ms)
{
	return (uint32_t)(now - then) >= ms;
}

void nova_safety_init(struct nova_safety *s)
{
	memset(s, 0, sizeof(*s));
}

void nova_safety_running(struct nova_safety *s, bool running, uint32_t now_ms)
{
	if (running && !s->running) {
		/* a fresh start: no gear or heartbeat is trusted from before */
		s->gear_seen = false;
		s->hb_seen = false;
		s->gear_ms = now_ms;
		s->hb_ms = now_ms;
	}
	s->running = running;
}

void nova_safety_gear(struct nova_safety *s, enum nova_gear gear, uint32_t now_ms)
{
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
	} else if (!(s->card & NOVA_CARD_SER_LOCK)) {
		why = NOVA_WHY_DISPLAY_UNLOCKED;
	}
	if (s->reverse_hold && older_than(now_ms, s->reverse_left_ms, NOVA_REVERSE_HOLD_MS)) {
		s->reverse_hold = false;
	}
	s->vid_sel = (why == NOVA_WHY_NONE);
	return why;
}

int nova_tx_gate(enum nova_gear gear, uint16_t speed_centikmh, uint16_t v12_mv, bool frames_configured)
{
	if (gear != NOVA_GEAR_P || speed_centikmh != 0) {
		return 1; /* NL_TX_NOT_PARKED */
	}
	if (v12_mv < NOVA_TX_MIN_MV) {
		return 2; /* NL_TX_LOW_BATTERY: also when the 12 V isn't measured yet */
	}
	if (!frames_configured) {
		return 3; /* NL_TX_NOT_CONFIGURED */
	}
	return 0; /* NL_TX_SENT */
}
