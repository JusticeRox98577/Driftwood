/* CARD_READY rules (nova_takeover.h). */
#include "nova_takeover.h"

#include <string.h>

void nova_takeover_init(struct nova_takeover *t)
{
	memset(t, 0, sizeof(*t));
}

/* give the display back; wait: don't try again at once */
static bool give_back(struct nova_takeover *t, bool wait, uint32_t now)
{
	t->ready = false;
	t->on = false;
	t->linked = false;
	t->bad = 0;
	if (wait) {
		t->waiting = true;
		t->wait_ms = now;
	}
	return false;
}

bool nova_takeover_step(struct nova_takeover *t, const struct nova_takeover_in *in, uint32_t now)
{
	if (t->waiting && now - t->wait_ms >= NOVA_TO_RETRY_MS) {
		t->waiting = false;
	}
	if (!in->init_ok || in->off) {
		return give_back(t, false, now); /* at once */
	}
	if (!t->ready) {
		t->ready = in->pclk && !t->waiting;
		return t->ready;
	}
	if (!in->select) {
		/* the relays are off: the display link says nothing about the card */
		t->on = false;
		t->linked = false;
	} else if (!t->on) {
		t->on = true;
		t->on_ms = now;
	}
	if (t->on && in->link) {
		t->linked = true;
	}
	/* one disturbed reading doesn't blank the screen; three in a row are real */
	t->bad = in->pclk && (!t->linked || in->link) ? 0 : (uint8_t)(t->bad + 1u);
	if (t->bad >= NOVA_TO_BAD_READS) {
		return give_back(t, t->on, now);
	}
	if (t->on && !t->linked && now - t->on_ms >= NOVA_TO_LINK_MS) {
		return give_back(t, true, now);
	}
	return true;
}
