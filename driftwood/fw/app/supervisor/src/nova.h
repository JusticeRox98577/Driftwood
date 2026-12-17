/* Supervisor internals shared between modules. */
#ifndef NOVA_SUP_H
#define NOVA_SUP_H

#include <zephyr/kernel.h>
#include <stdbool.h>
#include <stdint.h>

#include "novalink.h"
#include "nova_safety.h"

/* inputs gathered by the drivers, read by the control loop */
struct nova_inputs {
	atomic_t last_can_ms;
	atomic_t can_seen;
	atomic_t last_hb_ms;
	atomic_t hb_seen;
	atomic_t wants_nova;
	atomic_t shutdown_ack;
	atomic_t gear;      /* enum nova_gear */
	atomic_t gear_ms;
	atomic_t gear_new;  /* set by the CAN path, cleared by the control loop */
	atomic_t card_status;
	atomic_t card_ok;   /* last card read succeeded */
	atomic_t speed_centikmh; /* 0 until the speed frame is decoded */
	atomic_t v12_mv;         /* 0 until the 12 V is measured */
	atomic_t card_reset_until; /* hold CARD_RST_N low until this uptime (card bootloader relay) */
	atomic_t tap_ctl;   /* 0x100 | NL_TAPC_* bits when the compute module sent TAP_CTL */
};
extern struct nova_inputs nova_in;

/* gear.c: decode the configured gear frame (Kconfig NOVA_GEAR_*) */
bool nova_gear_decode(uint8_t bus, uint32_t id, const uint8_t *data, uint8_t len, enum nova_gear *out);

/* canbus.c */
int nova_can_start(void);
void nova_can_power(bool on);
/* move queued frames that pass the compute module's filters into a CAN_FRAMES payload */
size_t nova_can_take_batch(uint8_t *payload, size_t cap);
void nova_can_set_filter(const uint8_t *payload, size_t len);

/* link.c: the Nova link to the compute module */
int nova_link_start(void);
void nova_link_send(uint8_t type, const uint8_t *payload, size_t len);

/* card.c: the video card over I2C */
bool nova_card_poll(struct nl_card *out);
/* tap discovery: forward the card's tap page (CAN_FRAMES) and, every 500 ms, its result (TAP) */
void nova_card_tap(uint32_t now);

/* nrf_link.c: SuperNova's nRF9151 */
void nova_nrf_send(uint8_t type, const uint8_t *p, size_t len);

/* card_bl.c: relay to the video card's bootloader */
#define NL_CARD_BL 0x5A
#define NL_CARD_BL_REPLY 0x5B
void nova_card_bl_request(const uint8_t *p, size_t len);

#endif
