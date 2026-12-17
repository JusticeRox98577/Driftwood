/* Video-select rules: decides whether the display may show Nova (VID_SEL high) or must show the
 * factory picture. Pure C; the supervisor feeds it CAN gear, heartbeats and card status, and calls
 * nova_safety_eval() every 10 ms. See docs/software.md, "Safety rules". */
#ifndef NOVA_SAFETY_H
#define NOVA_SAFETY_H

#include <stdbool.h>
#include <stdint.h>

#define NOVA_GEAR_STALE_MS 500u      /* no gear frame this long while awake = treat as reverse */
#define NOVA_HEARTBEAT_TIMEOUT_MS 500u
#define NOVA_REVERSE_HOLD_MS 2000u   /* factory picture stays this long after leaving reverse */

enum nova_gear { NOVA_GEAR_UNKNOWN = 0, NOVA_GEAR_P, NOVA_GEAR_R, NOVA_GEAR_N, NOVA_GEAR_D };

/* Why the factory picture is shown (0 = Nova may be shown). Reported to the compute module. */
enum nova_why {
	NOVA_WHY_NONE = 0,
	NOVA_WHY_NOT_RUNNING,
	NOVA_WHY_REVERSE,
	NOVA_WHY_REVERSE_HOLD,
	NOVA_WHY_GEAR_STALE,
	NOVA_WHY_NO_HEARTBEAT,
	NOVA_WHY_NOT_REQUESTED,
	NOVA_WHY_CARD_NOT_READY,
	NOVA_WHY_DISPLAY_UNLOCKED,
	NOVA_WHY_DIP_DISABLED,
};

/* card STATUS register bits (docs/software.md, card link) */
#define NOVA_CARD_READY BIT_U8(0)
#define NOVA_CARD_DES_LOCK BIT_U8(1)
#define NOVA_CARD_SER_LOCK BIT_U8(2)
#define NOVA_CARD_RELAYS BIT_U8(3)
#define NOVA_CARD_DIP_OFF BIT_U8(4)
/* display wake line on cable #28 (fw/lib/wake): not used by the safety rules, passed on to the compute module */
#define NOVA_CARD_WAKE_DRIVEN BIT_U8(5)
#define NOVA_CARD_WAKE_HIGH BIT_U8(6)
#define NOVA_CARD_WAKE_FAULT BIT_U8(7)
#define BIT_U8(n) ((uint8_t)(1u << (n)))

struct nova_safety {
	bool running;
	enum nova_gear gear;
	bool gear_seen;
	uint32_t gear_ms;
	uint32_t reverse_left_ms;
	bool reverse_hold;
	bool hb_seen;
	uint32_t hb_ms;
	bool wants_nova;
	uint8_t card;
	bool card_seen;
	bool vid_sel; /* last decision, for edge reporting */
};

void nova_safety_init(struct nova_safety *s);
void nova_safety_running(struct nova_safety *s, bool running, uint32_t now_ms);
void nova_safety_gear(struct nova_safety *s, enum nova_gear gear, uint32_t now_ms);
void nova_safety_heartbeat(struct nova_safety *s, bool wants_nova, uint32_t now_ms);
void nova_safety_card(struct nova_safety *s, uint8_t status);
/* Returns the reason for the factory picture, or NOVA_WHY_NONE when VID_SEL may be high. */
enum nova_why nova_safety_eval(struct nova_safety *s, uint32_t now_ms);

/* SuperNova CAN transmit gate (docs/nova-design.md 6.4): may a checked remote command be sent?
 * Returns enum nl_tx_result values (novalink.h): 0 sent, 1 not parked, 2 low battery, 3 not configured. */
#define NOVA_TX_MIN_MV 12000u
int nova_tx_gate(enum nova_gear gear, uint16_t speed_centikmh, uint16_t v12_mv, bool frames_configured);

#endif
