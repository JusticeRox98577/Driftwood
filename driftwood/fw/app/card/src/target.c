/* I2C target at 0x40 on the Nova Core card bus: an 8-bit register file (docs/software.md). */
#include <zephyr/device.h>
#include <zephyr/drivers/i2c.h>

#include "card.h"

volatile uint8_t card_regs[REG_COUNT];
volatile bool card_reinit_req;
volatile bool card_status_read;
volatile bool tap_rescan_req;

static const struct device *const bus = DEVICE_DT_GET(DT_ALIAS(host_i2c));
static uint8_t ptr;
static bool have_ptr;

static bool writable(uint8_t r)
{
	return r == REG_CONTROL || r == REG_TAP_CONTROL || r == REG_DSI_CLK_MHZ || r == REG_DSI_CLK_MHZ + 1;
}

static int write_requested(struct i2c_target_config *cfg)
{
	ARG_UNUSED(cfg);
	have_ptr = false;
	return 0;
}

static int write_received(struct i2c_target_config *cfg, uint8_t val)
{
	ARG_UNUSED(cfg);
	if (!have_ptr) {
		ptr = val;
		have_ptr = true;
		return 0;
	}
	if (writable(ptr)) {
		card_regs[ptr] = val;
		if (ptr == REG_CONTROL && (val & CTL_REINIT)) {
			card_reinit_req = true;
		}
		if (ptr == REG_TAP_CONTROL) {
			if (val & 0x01) {
				tap_rescan_req = true;
			}
			if (val & TAPC_PAGE_DONE) {
				card_regs[REG_TAP_PAGE_LEN] = 0;
			}
			card_regs[ptr] = val & 0x02; /* keep only the "every frame" setting */
		}
	}
	ptr++;
	return 0;
}

static int read_next(uint8_t *val)
{
	if (ptr == REG_STATUS) {
		card_status_read = true;
	}
	*val = card_regs[ptr];
	ptr++; /* uint8_t: wraps at the end of the 256-byte map */
	return 0;
}

static int read_requested(struct i2c_target_config *cfg, uint8_t *val)
{
	ARG_UNUSED(cfg);
	return read_next(val);
}

static int read_processed(struct i2c_target_config *cfg, uint8_t *val)
{
	ARG_UNUSED(cfg);
	return read_next(val);
}

static int stop(struct i2c_target_config *cfg)
{
	ARG_UNUSED(cfg);
	have_ptr = false;
	return 0;
}

static const struct i2c_target_callbacks cbs = {
	.write_requested = write_requested,
	.write_received = write_received,
	.read_requested = read_requested,
	.read_processed = read_processed,
	.stop = stop,
};

static struct i2c_target_config cfg = {
	.address = CARD_I2C_ADDR,
	.callbacks = &cbs,
};

int card_target_start(void)
{
	card_regs[REG_ID] = CARD_ID;
	card_regs[REG_VERSION] = CARD_FW_VERSION;
	if (!device_is_ready(bus)) {
		return -ENODEV;
	}
	return i2c_target_register(bus, &cfg);
}
