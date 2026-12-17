/* Display wake line (cable #28): when the video card holds it at 12 V.
 *
 * The centre display stays awake while cable #28 is at 12 V. The ICC drives it; while Nova has the screen the
 * ICC cannot talk to the display and toggles the line, so the card has to hold it up itself
 * (docs/nova-design.md 4.4). Hardware (hw/tools/card_design.py and design.py): WAKE_ON = RLY_ON AND WAKE_EN
 * switches a current-limited 12 V through a Schottky diode onto J4 pin 1; RLY_ON is the relay gate's output,
 * so the 12 V cannot be on while the relays are released, whatever this code does. This code drives WAKE_EN.
 *
 * Pure C: the card firmware feeds it what it sees every loop and writes the result to the pin. */
#ifndef NOVA_WAKE_H
#define NOVA_WAKE_H

#include <stdbool.h>
#include <stdint.h>

/* card STATUS register bits for the wake line (docs/software.md, card link): bits 5-7, spare before */
#define NOVA_WAKE_ST_DRIVEN 0x20u /* the card is putting 12 V on cable #28 */
#define NOVA_WAKE_ST_HIGH 0x40u   /* cable #28 reads high at the card (ours or the ICC's 12 V) */
#define NOVA_WAKE_ST_FAULT 0x80u  /* driven but the line stayed low: short to ground, or something pulls it down */
/* Driven, not high and no fault for longer than NOVA_WAKE_LOW_MS: the read-back is not working (the output
 * stays on; the switch on the Nova Core still limits the current by itself). */

/* The line reads high above this at the MCU pin. The pin sits behind 100k and a clamp to 3.3 V, so 5 V and
 * 12 V both read as full scale (3300 mV). A wire nobody drives reads near 0 V: the card puts no bias on it
 * (100k to the clamp, nothing else; the CAN receiver is on the spare inputs, J4 pins 2 and 3). */
#define NOVA_WAKE_HIGH_MV 3000u
/* driven and still low after this long: give up for a while (the switch itself limits the current to
 * about 145 mA and retries on its own; this only keeps a shorted wire from being pulsed for ever) */
#define NOVA_WAKE_LOW_MS 300u
#define NOVA_WAKE_RETRY_MS 2000u

enum nova_wake_state {
	NOVA_WAKE_OFF = 0, /* the card does not have the display */
	NOVA_WAKE_ON,      /* driving 12 V */
	NOVA_WAKE_BACKOFF, /* the line stayed low while driven: off, try again later */
};

struct nova_wake_in {
	bool ready;      /* the card raises CARD_READY: set-up ok, DIP 4 off, display link and pixel clock up */
	bool vid_sel;    /* supervisor: show Nova */
	bool vid_active; /* supervisor: video path allowed */
	uint16_t line_mv; /* cable #28 as read at the MCU pin (TAP_A) */
	bool line_valid;  /* line_mv is a real reading. False (ADC not up, conversion failed): the level is not
			   * known, so it counts neither as high nor as a shorted wire */
};

struct nova_wake {
	uint8_t state;
	uint32_t since; /* when the line was last seen high while driving (ON), or when BACKOFF started */
	bool fault;
};

void nova_wake_init(struct nova_wake *w);
/* One step. Returns the level for WAKE_EN: true only while the card has the display (relays on).
 * When this turns false the caller must write WAKE_EN before it lowers CARD_READY. */
bool nova_wake_step(struct nova_wake *w, const struct nova_wake_in *in, uint32_t now_ms);
/* STATUS bits for the last step */
uint8_t nova_wake_status(const struct nova_wake *w, const struct nova_wake_in *in);

#endif
