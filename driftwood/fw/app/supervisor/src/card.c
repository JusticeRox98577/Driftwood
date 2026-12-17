/* Video card over I2C: read its status registers (docs/software.md, card link). */
#include <zephyr/device.h>
#include <zephyr/drivers/i2c.h>
#include <zephyr/sys/byteorder.h>

#include "nova.h"

#define CARD_ADDR 0x40
#define CARD_ID 0x4E

static const struct device *const bus = DEVICE_DT_GET(DT_ALIAS(card_i2c));

bool nova_card_poll(struct nl_card *out)
{
	uint8_t r[10];

	if (!device_is_ready(bus) || i2c_burst_read(bus, CARD_ADDR, 0x00, r, sizeof(r)) || r[0] != CARD_ID) {
		atomic_set(&nova_in.card_ok, 0);
		return false;
	}
	out->flags = r[2];
	out->dip = r[3];
	out->icc_pclk_khz = sys_get_le32(&r[4]);
	out->icc_mode = r[8];
	atomic_set(&nova_in.card_status, r[2]);
	atomic_set(&nova_in.card_ok, 1);
	return true;
}

/* ---- tap discovery on cable #28 (card registers 0x20-0xFF, docs/software.md) ------------------ */

#define REG_TAP 0x20
#define REG_TAP_CONTROL 0x3C
#define REG_TAP_PAGE_LEN 0x3D
#define REG_TAP_PAGE 0x40
#define TAP_PAGE_MAX 192
#define TAPC_PAGE_DONE 0x04

static uint8_t tap_all; /* NL_TAPC_ALL as last set by the compute module */
static uint32_t last_tap_info;

void nova_card_tap(uint32_t now)
{
	static uint8_t page[TAP_PAGE_MAX];
	uint8_t len, ctl;
	atomic_val_t req = atomic_set(&nova_in.tap_ctl, 0);

	if (!device_is_ready(bus) || !atomic_get(&nova_in.card_ok)) {
		return;
	}
	if (req & 0x100) {
		tap_all = (uint8_t)req & NL_TAPC_ALL;
		(void)i2c_reg_write_byte(bus, CARD_ADDR, REG_TAP_CONTROL, (uint8_t)req & 0xFF);
	}
	if (i2c_reg_read_byte(bus, CARD_ADDR, REG_TAP_PAGE_LEN, &len) == 0 && len > 1 && len <= TAP_PAGE_MAX &&
	    i2c_burst_read(bus, CARD_ADDR, REG_TAP_PAGE, page, len) == 0) {
		ctl = tap_all | TAPC_PAGE_DONE;
		(void)i2c_reg_write_byte(bus, CARD_ADDR, REG_TAP_CONTROL, ctl);
		nova_link_send(NL_CAN_FRAMES, page, len);
	}
	if ((uint32_t)(now - last_tap_info) >= 500) {
		uint8_t t[NL_TAP_LEN];

		last_tap_info = now;
		if (i2c_burst_read(bus, CARD_ADDR, REG_TAP, t, sizeof(t)) == 0 && t[0] != 0) {
			nova_link_send(NL_TAP, t, sizeof(t));
		}
	}
}
