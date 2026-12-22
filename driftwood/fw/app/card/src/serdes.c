/* DS90UB948 (ICC side, 0x2E) and DS90UB941AS (display side, 0x1A) set-up and status.
 * Register numbers and the 941AS start-up sequence are from TI SNLS477D and SNLS640C (section 10.2). */
#include <zephyr/device.h>
#include <zephyr/drivers/i2c.h>
#include <zephyr/kernel.h>

#include "card.h"

#define DES 0x2E
#define SER 0x1A

/* DS90UB948 */
#define DES_FREQ_COUNTER 0x1B
#define DES_GENERAL_STATUS 0x1C /* bit0 LOCK, bit1 SIGNAL_DETECT, bit4 DUAL_RX_STS */
#define DES_RX_MODE 0x23        /* bit4 BC_HIGH_SPEED (20 Mbps), bit3 COAX_MODE */

/* DS90UB941AS */
#define SER_RESET_CTL 0x01   /* bit3 DISABLE_DSI, bit1 DIGITAL_RESET1 */
#define SER_GENERAL_STS 0x0C /* bit0 LINK_DETECT, bit2 PCLK_DETECT */
#define SER_DSI_PAGE 0x40    /* indirect access: page, address, data */
#define SER_DSI_ADDR 0x41
#define SER_DSI_DATA 0x42
#define SER_BRIDGE_CTL 0x4F  /* 0x8C = continuous DSI clock, 4 lanes */
#define SER_DUAL_CTL1 0x5B   /* bit7 FPD3_COAX_MODE, [2:0] FPD3_TX_MODE (000 auto, 001 forced single) */

static const struct device *const bus = DEVICE_DT_GET(DT_ALIAS(serdes_i2c));

#define BRIDGE_CTL_SET 0x8C  /* what serdes_init leaves in SER_BRIDGE_CTL; after a chip reset it reads differently */

/* A chip that isn't there answers with a NACK at once. A transfer that fails after this long timed out: a
 * chip holds the bus (the driver waits 500 ms). */
#define STUCK_MS 100
static bool bus_stuck;

/* after every transfer: each can take half the watchdog's time */
static int done(int err, uint32_t started)
{
	card_feed_watchdog();
	bus_stuck = err && k_uptime_get_32() - started >= STUCK_MS;
	if (bus_stuck) {
		(void)i2c_recover_bus(bus);
		card_feed_watchdog();
	}
	return err;
}

static int wr(uint8_t dev, uint8_t reg, uint8_t val)
{
	uint32_t t0 = k_uptime_get_32();

	return done(i2c_reg_write_byte(bus, dev, reg, val), t0);
}

static int rd(uint8_t dev, uint8_t reg, uint8_t *val)
{
	uint32_t t0 = k_uptime_get_32();

	return done(i2c_reg_read_byte(bus, dev, reg, val), t0);
}

static int rmw(uint8_t dev, uint8_t reg, uint8_t mask, uint8_t val)
{
	uint8_t v;
	int err = rd(dev, reg, &v);

	return err ? err : wr(dev, reg, (uint8_t)((v & ~mask) | (val & mask)));
}

/* TSKIP_CNT = round(65 x fDSI[GHz] - 5), written to DSI indirect register 0x05 bits [6:1] */
static uint8_t tskip_reg(uint16_t dsi_clk_mhz)
{
	int t = (65 * (int)dsi_clk_mhz + 500) / 1000 - 5;

	if (t < 0) {
		t = 0;
	}
	if (t > 63) {
		t = 63;
	}
	return (uint8_t)(t << 1);
}

/* Stops at the first transfer that fails: the caller tries the whole sequence again later. */
int serdes_init(uint8_t dip, uint16_t dsi_clk_mhz)
{
	const struct {
		uint8_t reg, val;
	} ser[] = {
		{SER_BRIDGE_CTL, BRIDGE_CTL_SET},
		{SER_DSI_PAGE, 0x04},         /* DSI port 0 indirect registers */
		{SER_DSI_ADDR, 0x05},         /* DPHY_SKIP_TIMING */
		{SER_DSI_DATA, tskip_reg(dsi_clk_mhz)},
		{SER_DSI_PAGE, 0x10},         /* internal DSI clock settings (TI 10.2 step 5) */
		{SER_DSI_ADDR, 0x86},
		{SER_DSI_DATA, 0x0A},
		{SER_DSI_ADDR, 0x94},
		{SER_DSI_DATA, 0x0A},
		{SER_RESET_CTL, 0x00},        /* enable DSI */
	};
	int err;

	if (!device_is_ready(bus)) {
		return -ENODEV;
	}
	/* ICC side: cable type and back-channel speed (defaults: STP, 5 Mbps, works with every 92x/94x) */
	err = rmw(DES, DES_RX_MODE, 0x18, (uint8_t)(((dip & DIP_COAX) ? 0x08 : 0) | ((dip & DIP_BC20) ? 0x10 : 0)));
	err = err ? err : wr(DES, DES_FREQ_COUNTER, 0xFF);

	/* display side, TI sequence B (DSI may already be running): reset, keep DSI off, configure */
	err = err ? err : wr(SER, SER_RESET_CTL, 0x02 | 0x08);
	if (err) {
		return err;
	}
	k_msleep(2);
	err = wr(SER, SER_RESET_CTL, 0x08);
	err = err ? err : rmw(SER, SER_DUAL_CTL1, 0x87,
			      (uint8_t)(((dip & DIP_COAX) ? 0x80 : 0) | ((dip & DIP_SINGLE) ? 0x01 : 0x00)));
	for (size_t i = 0; !err && i < ARRAY_SIZE(ser); i++) {
		err = wr(SER, ser[i].reg, ser[i].val);
	}
	return err;
}

/* true when every register could be read and the 941AS still has its set-up; everything that couldn't be read
 * counts as down. A stuck bus ends the round: the next transfers would only wait as well. */
bool serdes_poll(struct serdes_state *s)
{
	uint8_t v;
	bool ok = true;

	s->des_lock = s->des_dual = s->ser_link = s->ser_pclk = false;
	if (rd(DES, DES_GENERAL_STATUS, &v) == 0) {
		s->des_lock = v & 0x01;
		s->des_dual = v & 0x10;
	} else {
		ok = false;
	}
	if (!bus_stuck && rd(DES, DES_FREQ_COUNTER, &v) == 0) {
		s->freq_count = v;
		(void)wr(DES, DES_FREQ_COUNTER, 0xFF); /* start the next count */
	}
	if (!bus_stuck && rd(SER, SER_GENERAL_STS, &v) == 0) {
		s->ser_link = v & 0x01;
		s->ser_pclk = v & 0x04;
	} else {
		ok = false;
	}
	if (ok) {
		ok = rd(SER, SER_BRIDGE_CTL, &v) == 0 && v == BRIDGE_CTL_SET;
	}
	return ok;
}

bool serdes_bus_stuck(void)
{
	return bus_stuck;
}
