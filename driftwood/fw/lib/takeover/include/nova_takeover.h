/* When the video card may take the display over: the CARD_READY rules.
 *
 * CARD_READY is the card's input of the hardware AND gate for the relays (with VID_SEL and VID_ACTIVE from the
 * supervisor). The relays connect the display either to the ICC (off) or to the card's DS90UB941AS (on), so the
 * 941AS can only see the display once they have closed. Waiting for the display link first would wait for
 * ever: CARD_READY goes up when everything on the card's side is good, and the display then has
 * NOVA_TO_LINK_MS to answer. If it doesn't, or the link is lost later, CARD_READY goes away (factory
 * picture) and the next try waits NOVA_TO_RETRY_MS.
 *
 * Pure C: the card firmware feeds it what it reads every loop (20 ms) and writes the result to the pin. */
#ifndef NOVA_TAKEOVER_H
#define NOVA_TAKEOVER_H

#include <stdbool.h>
#include <stdint.h>

#define NOVA_TO_LINK_MS 500u   /* relays on to LINK_DETECT (the supervisor waits longer: NOVA_SER_LOCK_MS) */
#define NOVA_TO_RETRY_MS 3000u /* factory picture this long after a takeover that failed */
#define NOVA_TO_BAD_READS 3u   /* a link that was up is lost after this many bad readings in a row */

struct nova_takeover_in {
	bool init_ok; /* both FPD-Link chips are set up */
	bool off;     /* DIP 4: takeover off */
	bool pclk;    /* the 941AS sees the compute module's DSI pixel clock (false when it can't be read) */
	bool link;    /* the 941AS sees the display, LINK_DETECT (false when it can't be read) */
	bool select;  /* VID_SEL and VID_ACTIVE are high: with CARD_READY the relays are on */
};

struct nova_takeover {
	bool ready;
	bool on;          /* ready and selected: the display is connected to the card */
	bool linked;      /* the display answered since then */
	bool waiting;     /* after a failed takeover, since wait_ms */
	uint8_t bad;      /* bad readings in a row */
	uint32_t on_ms;
	uint32_t wait_ms;
};

void nova_takeover_init(struct nova_takeover *t);
/* One step. Returns the level for CARD_READY. */
bool nova_takeover_step(struct nova_takeover *t, const struct nova_takeover_in *in, uint32_t now_ms);

#endif
