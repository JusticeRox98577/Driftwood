/* CARD_READY rules (nova_takeover.h). */
#include "nova_takeover.h"

#include <string.h>

void nova_takeover_init(struct nova_takeover *t)
{
	memset(t, 0, sizeof(*t));
	t->next_pause_ms = NOVA_TO_RETRY_MS;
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
		t->pause_ms = t->next_pause_ms;
		t->next_pause_ms = t->pause_ms >= NOVA_TO_RETRY_MAX_MS / 2u ? NOVA_TO_RETRY_MAX_MS : t->pause_ms * 2u;
	}
	return false;
}

bool nova_takeover_step(struct nova_takeover *t, const struct nova_takeover_in *in, uint32_t now)
{
	if (t->waiting && now - t->wait_ms >= t->pause_ms) {
		t->waiting = false;
	}
	if (!in->init_ok || in->off) {
		/* at once. With the display on the card it also waits: the relays' own load can be what made the
		 * chips drop out, and trying again right away would make the relays chatter */
		return give_back(t, t->on, now);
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
	if (t->on && in->link && !t->linked) {
		t->linked = true;
		t->link_ms = now;
	}
	if (t->linked && now - t->link_ms >= NOVA_TO_GOOD_MS) {
		t->next_pause_ms = NOVA_TO_RETRY_MS;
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

bool nova_takeover_link(const struct nova_takeover *t, bool link)
{
	return link || (t->ready && t->linked);
}
