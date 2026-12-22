/* Supervisor internals shared between modules. */
#ifndef NOVA_SUP_H
#define NOVA_SUP_H

#include <zephyr/kernel.h>
#include <stdbool.h>
#include <stdint.h>

#include "novalink.h"
#include "nova_power.h"
#include "nova_safety.h"

/* inputs gathered by the drivers, read by the control loop */
struct nova_inputs {
	atomic_t last_can_ms;
	atomic_t can_seen;
	atomic_t last_hb_ms;
	atomic_t hb_seen;
	atomic_t wants_nova;
	atomic_t shutdown_ack;
	atomic_t gear;      /* enum nova_gear, the last one we could read (nova_gear_last()) */
	atomic_t gear_ms;
	atomic_t gear_seen;
	atomic_t gear_new;  /* set by the CAN path, cleared by the control loop */
	atomic_t can_up;    /* bits 0-3: the controllers that are listening */
	atomic_t power;     /* enum nova_pstate, set by the control loop */
	atomic_t card_ok;   /* last card read succeeded */
	atomic_t speed_centikmh; /* with speed_ms, once speed_seen: not until the speed frame is decoded */
	atomic_t speed_ms;
	atomic_t speed_seen;
	atomic_t v12_mv;         /* 0 until the 12 V is measured */
	atomic_t kl30;           /* the always-on 12 V divider (SuperNova): 0 not measured yet, 1 fitted, 2 not fitted */
	atomic_t card_reset;     /* pulse CARD_RST_N (card bootloader relay): set by the relay, cleared when done */
	atomic_t card_reset_ms;  /* when it was asked for */
	atomic_t tap_ctl;   /* 0x100 | NL_TAPC_* bits when the compute module sent TAP_CTL */
};
extern struct nova_inputs nova_in;

/* The last gear and its time. The time is read first: the CAN thread writes the gear first, so an old gear
 * never comes with a new time. */
static inline enum nova_gear nova_gear_last(uint32_t *ms)
{
	*ms = (uint32_t)atomic_get(&nova_in.gear_ms);
	return (enum nova_gear)atomic_get(&nova_in.gear);
}

/* gear.c: decode the configured gear frame (Kconfig NOVA_GEAR_*). bus = 0-3 */
bool nova_gear_decode(uint8_t bus, uint32_t id, const uint8_t *data, uint8_t len, enum nova_gear *out);

/* canbus.c */
int nova_can_start(void);
/* the CAN controllers' and transceivers' supply (CAN_PWR_EN); on from nova_can_start() */
void nova_can_power(bool on);
/* move queued frames that pass the compute module's filters into a CAN_FRAMES payload */
size_t nova_can_take_batch(uint8_t *payload, size_t cap);
void nova_can_set_filter(const uint8_t *payload, size_t len);

/* link.c: the Nova link to the compute module */
int nova_link_start(void);
void nova_link_send(uint8_t type, const uint8_t *payload, size_t len);

/* card.c: the video card over I2C, in its own thread (a stuck bus must not hold up the control loop): its
 * registers, and tap discovery (its live data as CAN_FRAMES and, every 500 ms, its result as TAP) */
void nova_card_start(void);
/* The card's registers as last read. false, and *out all 0, when the card isn't answering. */
bool nova_card_get(struct nl_card *out, uint32_t now);

/* nrf_link.c: SuperNova's nRF9151 */
void nova_nrf_send(uint8_t type, const uint8_t *p, size_t len);

/* card_bl.c: relay to the video card's bootloader */
#define NL_CARD_BL 0x5A
#define NL_CARD_BL_REPLY 0x5B
#define NOVA_CARD_RESET_MS 20
void nova_card_bl_request(const uint8_t *p, size_t len);

#endif
