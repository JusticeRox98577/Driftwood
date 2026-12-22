/* Video card firmware internals. Register map: docs/software.md, "Card link". */
#ifndef NOVA_CARD_H
#define NOVA_CARD_H

#include <stdbool.h>
#include <stdint.h>

#define CARD_I2C_ADDR 0x40
#define CARD_ID 0x4E
#define CARD_FW_VERSION 0x01

enum card_reg {
	REG_ID = 0x00,
	REG_VERSION = 0x01,
	REG_STATUS = 0x02,
	REG_DIP = 0x03,
	REG_ICC_PCLK = 0x04, /* 4 bytes */
	REG_ICC_MODE = 0x08,
	REG_DSP_MODE = 0x09,
	REG_DSI_CLK_MHZ = 0x0A, /* 2 bytes, written by the supervisor: SMARC DSI clock */
	REG_FAULT = 0x0C,       /* FAULT_* bits */
	REG_CONTROL = 0x10,
	REG_TAP = 0x20,           /* NL_TAP_LEN bytes in the struct nl_tap layout (novalink.h), read-only */
	REG_TAP_CONTROL = 0x3C,   /* W: NL_TAPC_* bits, plus TAPC_PAGE_DONE */
	REG_TAP_PAGE_LEN = 0x3D,  /* R: bytes waiting in the page, 0 = empty */
	REG_TAP_PAGE = 0x40,      /* R: a CAN_FRAMES payload (count, records), up to TAP_PAGE_MAX bytes */
	REG_COUNT = 0x100,
};
#define TAP_PAGE_MAX 192
#define TAPC_PAGE_DONE 0x04 /* the supervisor took the page: the card may load the next one */

#define ST_READY 0x01
#define ST_DES_LOCK 0x02
#define ST_SER_LOCK 0x04
#define ST_RELAYS 0x08
#define ST_DIP_OFF 0x10
/* bits 5-7: the display wake line on cable #28, NOVA_WAKE_ST_* in fw/lib/wake/include/nova_wake.h
 * (0x20 the card drives 12 V, 0x40 the line reads high, 0x80 driven but it stays low) */

#define FAULT_SERDES_SETUP 0x01 /* the DS90UB948 / DS90UB941AS set-up failed or was lost; tried again */
#define FAULT_SERDES_BUS 0x02   /* their I2C bus is held low */

#define CTL_REINIT 0x01

/* register file shared with the I2C target callbacks */
extern volatile uint8_t card_regs[REG_COUNT];
int card_target_start(void);
/* set by the target when the host writes CONTROL / reads STATUS */
extern volatile bool card_reinit_req;
extern volatile bool card_status_read;
extern volatile bool tap_rescan_req;

/* DIP bits */
#define DIP_COAX 0x01
#define DIP_BC20 0x02
#define DIP_SINGLE 0x04
#define DIP_TAKEOVER_OFF 0x08

/* serdes.c */
struct serdes_state {
	bool des_lock, des_dual;  /* ICC link */
	bool ser_link, ser_pclk;  /* display link, DSI pixel clock present */
	uint8_t freq_count;       /* DS90UB948 FREQUENCY_COUNTER, raw */
};
int serdes_init(uint8_t dip, uint16_t dsi_clk_mhz);
bool serdes_poll(struct serdes_state *s);
bool serdes_bus_stuck(void);

/* main.c */
void card_feed_watchdog(void);

/* tap.c: discovery and live view on the cable #28 tap (docs/software.md, "Tap discovery") */
int tap_start(void);
/* LED blink code for the result (0 = none yet), shown while the takeover is off */
uint8_t tap_led_code(void);
/* TAP_A (cable #28) at the MCU pin in mV; 12 V on the wire reads about 3300. Negative: no reading (the ADC
 * is not up yet, or the conversion failed) */
int tap_a_mv(void);

#endif
