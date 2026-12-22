/* Video card over I2C: its status registers, its set-up and tap discovery (docs/software.md, card link).
 * All of it runs in a thread of its own: a stuck bus costs up to 0.5 s per transfer, more than the control
 * loop's watchdog allows. The control loop only reads the last result, and an old one counts as no card. */
#include <zephyr/device.h>
#include <zephyr/drivers/i2c.h>
#include <zephyr/kernel.h>
#include <zephyr/sys/byteorder.h>
#include <string.h>

#include "nova.h"

#define CARD_ADDR 0x40
#define CARD_ID 0x4E

#define REG_DSI_CLK_MHZ 0x0A
#define REG_FAULT 0x0C
#define REG_CONTROL 0x10
#define CTL_REINIT 0x01

#define POLL_MS 100
#define STALE_MS 350        /* three polls */
#define STUCK_MS 100        /* a transfer that fails after this long timed out: the bus is held */
#define RECOVER_GAP_MS 1000

static const struct device *const bus = DEVICE_DT_GET(DT_ALIAS(card_i2c));

static struct k_spinlock lock;
static struct nl_card last; /* under lock, with its time */
static uint32_t last_ms;

bool nova_card_get(struct nl_card *out, uint32_t now)
{
	bool ok = atomic_get(&nova_in.card_ok) != 0;
	k_spinlock_key_t k = k_spin_lock(&lock);

	*out = last;
	/* read in the middle of this loop: a little newer than `now` is fine */
	ok = ok && (int32_t)(now - last_ms) < STALE_MS;
	k_spin_unlock(&lock, k);
	if (!ok) {
		memset(out, 0, sizeof(*out));
	}
	return ok;
}

/* after a failed transfer: free a bus that a target holds (a NACK, no card there, fails at once) */
static void bus_failed(uint32_t started)
{
	static uint32_t last_recover;
	uint32_t now = k_uptime_get_32();

	if (now - started >= STUCK_MS && now - last_recover >= RECOVER_GAP_MS) {
		last_recover = now;
		(void)i2c_recover_bus(bus);
	}
}

static bool card_read(struct nl_card *out, uint16_t *dsi_mhz)
{
	uint8_t r[13];
	uint32_t t0 = k_uptime_get_32();

	if (i2c_burst_read(bus, CARD_ADDR, 0x00, r, sizeof(r))) {
		bus_failed(t0);
		return false;
	}
	if (r[0] != CARD_ID) {
		return false;
	}
	out->flags = r[2];
	out->dip = r[3];
	out->icc_pclk_khz = sys_get_le32(&r[4]);
	out->icc_mode = r[8];
	*dsi_mhz = sys_get_le16(&r[REG_DSI_CLK_MHZ]);
	out->fault = r[REG_FAULT];
	return true;
}

/* A card with another DSI clock than card_setup() gave it has restarted by itself (its watchdog, an update):
 * it is not used until it is set up again. */
static void card_poll(bool *set_up)
{
	struct nl_card c = {0};
	uint16_t dsi_mhz = CONFIG_NOVA_DSI_CLK_MHZ;
	bool ok = false;

	for (int i = 0; i < 2 && !ok; i++) { /* one disturbed read is not a lost card */
		ok = card_read(&c, &dsi_mhz) && dsi_mhz == CONFIG_NOVA_DSI_CLK_MHZ;
	}
	if (dsi_mhz != CONFIG_NOVA_DSI_CLK_MHZ) {
		*set_up = false;
	}
	if (ok) {
		k_spinlock_key_t k = k_spin_lock(&lock);

		last = c;
		last_ms = k_uptime_get_32();
		k_spin_unlock(&lock, k);
	}
	atomic_set(&nova_in.card_ok, ok);
}

/* The compute module's DSI output runs now (RUN = its app sends heartbeats): tell the card its clock and
 * have it set up the serdes again. The card retries a set-up that fails by itself. */
static bool card_setup(void)
{
	uint8_t clk[3] = {REG_DSI_CLK_MHZ};
	uint32_t t0 = k_uptime_get_32();

	sys_put_le16(CONFIG_NOVA_DSI_CLK_MHZ, &clk[1]);
	if (i2c_write(bus, clk, sizeof(clk), CARD_ADDR) ||
	    i2c_reg_write_byte(bus, CARD_ADDR, REG_CONTROL, CTL_REINIT)) {
		bus_failed(t0);
		return false;
	}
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

static void card_tap(uint32_t now)
{
	static uint8_t page[TAP_PAGE_MAX];
	uint8_t len, ctl;
	atomic_val_t req = atomic_get(&nova_in.tap_ctl);

	if (req & 0x100) {
		if (i2c_reg_write_byte(bus, CARD_ADDR, REG_TAP_CONTROL, (uint8_t)req & 0xFF)) {
			return; /* still asked for: next time */
		}
		tap_all = (uint8_t)req & NL_TAPC_ALL;
		(void)atomic_cas(&nova_in.tap_ctl, req, 0); /* unless a newer request came in */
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

static void card_thread(void *a, void *b, void *c)
{
	uint32_t next_poll = 0;
	bool run = false, set_up = false;

	ARG_UNUSED(a);
	ARG_UNUSED(b);
	ARG_UNUSED(c);
	for (;;) {
		uint32_t now = k_uptime_get_32();

		if (atomic_get(&nova_in.power) != NOVA_P_RUN) {
			/* the card is off, starting or being shut down */
			run = false;
			atomic_set(&nova_in.card_ok, 0);
			k_msleep(100);
			continue;
		}
		if (!run) {
			run = true;
			set_up = false;
			next_poll = now;
		}
		if ((int32_t)(now - next_poll) >= 0) {
			next_poll = now + POLL_MS;
			if (atomic_get(&nova_in.card_reset)) {
				atomic_set(&nova_in.card_ok, 0);
			} else if (!set_up) {
				/* first, and its state counts only from the next poll on: "ready" from before the
				 * set-up would switch the display over and straight back */
				set_up = card_setup();
			} else {
				card_poll(&set_up);
			}
		}
		if (atomic_get(&nova_in.card_ok)) {
			card_tap(now);
		}
		k_msleep(20);
	}
}

/* Below the control loop only: a late card reading is a lost picture. It mostly sleeps. */
K_THREAD_STACK_DEFINE(card_stack, 1536);
static struct k_thread card_thr;

void nova_card_start(void)
{
	if (!device_is_ready(bus)) {
		return; /* card_ok stays 0: the factory picture */
	}
	k_thread_create(&card_thr, card_stack, K_THREAD_STACK_SIZEOF(card_stack), card_thread, NULL, NULL, NULL,
			K_PRIO_PREEMPT(4), 0, K_NO_WAIT);
}
