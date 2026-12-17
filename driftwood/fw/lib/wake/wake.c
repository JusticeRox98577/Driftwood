/* Display wake line rules (nova_wake.h). */
#include "nova_wake.h"

void nova_wake_init(struct nova_wake *w)
{
	w->state = NOVA_WAKE_OFF;
	w->since = 0;
	w->fault = false;
}

bool nova_wake_step(struct nova_wake *w, const struct nova_wake_in *in, uint32_t now_ms)
{
	/* the relays are on only with all three lines high (the AND gate on the card) */
	if (!in->ready || !in->vid_sel || !in->vid_active) {
		w->state = NOVA_WAKE_OFF;
		w->fault = false;
		return false;
	}
	switch (w->state) {
	case NOVA_WAKE_ON:
		if (!in->line_valid) {
			/* No reading: not proof of a short. Keep the output on (the switch on the Nova Core
			 * limits the current on its own) and start the low timer again, so a real short is
			 * still given its full time once readings come back. A fault already reported stays. */
			w->since = now_ms;
		} else if (in->line_mv >= NOVA_WAKE_HIGH_MV) {
			w->since = now_ms;
			w->fault = false;
		} else if ((uint32_t)(now_ms - w->since) >= NOVA_WAKE_LOW_MS) {
			w->state = NOVA_WAKE_BACKOFF;
			w->since = now_ms;
			w->fault = true;
		}
		break;
	case NOVA_WAKE_BACKOFF:
		if ((uint32_t)(now_ms - w->since) >= NOVA_WAKE_RETRY_MS) {
			w->state = NOVA_WAKE_ON; /* the fault flag stays until the line is seen high */
			w->since = now_ms;
		}
		break;
	default:
		w->state = NOVA_WAKE_ON;
		w->since = now_ms;
		break;
	}
	return w->state == NOVA_WAKE_ON;
}

uint8_t nova_wake_status(const struct nova_wake *w, const struct nova_wake_in *in)
{
	return (uint8_t)((w->state == NOVA_WAKE_ON ? NOVA_WAKE_ST_DRIVEN : 0u) |
			 (in->line_valid && in->line_mv >= NOVA_WAKE_HIGH_MV ? NOVA_WAKE_ST_HIGH : 0u) |
			 (w->fault ? NOVA_WAKE_ST_FAULT : 0u));
}
