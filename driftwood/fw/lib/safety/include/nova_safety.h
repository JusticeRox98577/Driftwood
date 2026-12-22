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
#define NOVA_SER_LOCK_MS 800u        /* the display link must be up this long after a takeover starts */
#define NOVA_SER_RETRY_MS 5000u      /* the display link didn't come up or was lost: wait before trying again */
#define NOVA_SAFETY_AHEAD_MS 1000u   /* a time this little ahead of now_ms counts as now (another thread wrote it) */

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
	uint32_t take_ms;     /* when vid_sel last went high */
	bool ser_wait;        /* no display link: no new takeover until NOVA_SER_RETRY_MS after ser_wait_ms */
	uint32_t ser_wait_ms;
};

void nova_safety_init(struct nova_safety *s);
void nova_safety_running(struct nova_safety *s, bool running, uint32_t now_ms);
/* NOVA_GEAR_UNKNOWN (a gear frame with a value we can't read) is ignored: the last known gear then goes stale */
void nova_safety_gear(struct nova_safety *s, enum nova_gear gear, uint32_t now_ms);
/* the gear for reporting: NOVA_GEAR_UNKNOWN when none was seen or the last one is NOVA_GEAR_STALE_MS old */
enum nova_gear nova_safety_gear_now(const struct nova_safety *s, uint32_t now_ms);
void nova_safety_heartbeat(struct nova_safety *s, bool wants_nova, uint32_t now_ms);
void nova_safety_card(struct nova_safety *s, uint8_t status);
/* Returns the reason for the factory picture, or NOVA_WHY_NONE when VID_SEL may be high. */
enum nova_why nova_safety_eval(struct nova_safety *s, uint32_t now_ms);

/* SuperNova CAN transmit gate (docs/nova-design.md 6.4): may a checked remote command be sent?
 * Gear and speed must be known and at most NOVA_GEAR_STALE_MS old; anything else counts as not parked.
 * Returns enum nl_tx_result values (novalink.h): 0 sent, 1 not parked, 2 low battery, 3 not configured. */
#define NOVA_TX_MIN_MV 12000u
struct nova_tx_in {
	enum nova_gear gear;
	bool gear_seen;
	uint32_t gear_ms;
	uint16_t speed_centikmh;
	bool speed_seen;
	uint32_t speed_ms;
	uint16_t v12_mv;        /* 0 = not measured */
	bool frames_configured; /* the action has CAN frames for this car */
};
int nova_tx_gate(const struct nova_tx_in *in, uint32_t now_ms);

#endif
