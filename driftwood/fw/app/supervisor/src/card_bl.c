/* Relay between the compute module and the video card's bootloader (docs/updates.md, "Video card").
 * The card's bootloader is an I2C target at 0x41 on the card bus (its app is 0x40).
 *
 *   Nova link CARD_BL (0x5A, compute module -> here): type u8 | payload   one bootloader message
 *   Nova link CARD_BL_REPLY (0x5B, here -> compute module): type u8 | payload   its answer, or a HELLO
 *
 * BOOT_ENTER (0x50) is handled here: pulse CARD_RST_N and say BOOT_ENTER inside the card bootloader's
 * start window, so the card goes into update mode whatever firmware it runs. While the card's app isn't
 * answering, its bootloader's HELLO is passed on (the Nova app checks the card's developer
 * certificate with it and answers with lease tokens in the start window). */
#include <zephyr/device.h>
#include <zephyr/drivers/i2c.h>
#include <zephyr/kernel.h>
#include <string.h>

#include "nova.h"

#define BL_ADDR 0x41
#define T_BOOT_ENTER 0x50
#define T_HELLO 0x51
#define T_RESULT 0x55
#define MAX_MSG (1 + 4 + 256)

static const struct device *const bus = DEVICE_DT_GET(DT_ALIAS(card_i2c));

struct req {
	uint16_t len;
	uint8_t d[MAX_MSG];
};
K_MSGQ_DEFINE(card_bl_q, sizeof(struct req), 2, 4);

void nova_card_bl_request(const uint8_t *p, size_t len)
{
	struct req r;

	if (len < 1 || len > MAX_MSG) {
		return;
	}
	r.len = (uint16_t)len;
	memcpy(r.d, p, len);
	(void)k_msgq_put(&card_bl_q, &r, K_NO_WAIT); /* full: the host times out and sends again */
}

static void forward(const uint8_t *msg, size_t len)
{
	nova_link_send(NL_CARD_BL_REPLY, msg, len);
}

/* write one message: type | len u16 | payload */
static int bl_write(uint8_t type, const uint8_t *p, size_t n)
{
	static uint8_t w[3 + MAX_MSG];

	w[0] = type;
	w[1] = (uint8_t)n;
	w[2] = (uint8_t)(n >> 8);
	memcpy(&w[3], p, n);
	return i2c_write(bus, w, 3 + n, BL_ADDR);
}

/* read until the bootloader answers (type != 0), up to timeout; returns the length forwarded */
static void bl_answer(uint8_t want, uint32_t timeout_ms)
{
	uint8_t r[3 + 64];
	uint32_t t0 = k_uptime_get_32();

	while ((uint32_t)(k_uptime_get_32() - t0) < timeout_ms) {
		if (i2c_read(bus, r, sizeof(r), BL_ADDR) == 0 && r[0] == want) {
			uint32_t n = MIN((uint32_t)(r[1] | (r[2] << 8)), sizeof(r) - 3);

			r[2] = r[0]; /* forward as type | payload */
			forward(&r[2], 1 + n);
			return;
		}
		k_msleep(10);
	}
}

static void enter(void)
{
	static const uint8_t target = 2;

	atomic_set(&nova_in.card_reset_ms, (atomic_val_t)k_uptime_get_32());
	atomic_set(&nova_in.card_reset, 1); /* the control loop pulses the line */
	atomic_set(&nova_in.card_ok, 0);    /* its app is gone: listen for the bootloader */
	k_msleep(60);
	/* the card bootloader listens for 1 s after its HELLO */
	for (uint32_t t0 = k_uptime_get_32(); (uint32_t)(k_uptime_get_32() - t0) < 900;) {
		if (bl_write(T_BOOT_ENTER, &target, 1) == 0) {
			bl_answer(T_RESULT, 500);
			return;
		}
		k_msleep(20);
	}
}

static void relay_thread(void *a, void *b, void *c)
{
	static struct req r;
	static uint8_t last_hello[40];
	uint32_t last_fwd = 0;
	uint8_t h[3 + 40];

	ARG_UNUSED(a);
	ARG_UNUSED(b);
	ARG_UNUSED(c);
	for (;;) {
		if (k_msgq_get(&card_bl_q, &r, K_MSEC(100)) == 0) {
			if (atomic_get(&nova_in.power) == NOVA_P_SLEEP) {
				continue; /* the card has no power */
			}
			if (r.d[0] == T_BOOT_ENTER) {
				enter();
			} else if (bl_write(r.d[0], &r.d[1], r.len - 1) == 0) {
				bl_answer(T_RESULT, 15000); /* erasing the slot or checking a signature takes a while */
			}
			continue;
		}
		/* card app silent: is its bootloader there? pass its HELLO on */
		if (atomic_get(&nova_in.power) != NOVA_P_SLEEP && !atomic_get(&nova_in.card_ok) &&
		    i2c_read(bus, h, sizeof(h), BL_ADDR) == 0 && h[0] == T_HELLO) {
			uint32_t n = MIN((uint32_t)(h[1] | (h[2] << 8)), sizeof(h) - 3);

			/* when it changes, and once a second so a tool that starts listening later hears it */
			if (memcmp(last_hello, &h[3], n) != 0 || (uint32_t)(k_uptime_get_32() - last_fwd) >= 1000) {
				memcpy(last_hello, &h[3], n);
				last_fwd = k_uptime_get_32();
				h[2] = T_HELLO;
				forward(&h[2], 1 + n);
			}
		}
	}
}

K_THREAD_DEFINE(card_bl, 1536, relay_thread, NULL, NULL, NULL, 8, 0, 0);
