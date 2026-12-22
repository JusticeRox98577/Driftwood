/* Nova bootloader, common part (supervisor and video card: STM32G0B1; SuperNova's nRF9151). On every start:
 *   1. (board_*.c, before anything else) put the chip's outputs in their safe state.
 *   2. Send one HELLO (device, firmware, developer certificate, lease) and listen 300 ms for lease
 *      renewals / revocations; then, unless an update was asked for, start the app if its signature
 *      and the developer rules (revocation, lease) allow it. The securable area is locked first.
 *   3. Otherwise (asked, or no valid image) wait for an update over the chip's link (link_*.c: the
 *      Nova link UART on the supervisor, I2C through the supervisor on the card), nb_session protocol.
 *      When nobody sends one, the installed app is started after all.
 * A Nova Light (staging_partition in its devicetree) first installs an update it downloaded over LTE
 * (nb_stage_install: owner-signed, newer, checked again before the staged copy is cleared).
 * The bootloader itself is never changed over the air. docs/updates.md. */
#include <zephyr/device.h>
#include <zephyr/drivers/flash.h>
#include <zephyr/kernel.h>
#include <zephyr/storage/flash_map.h>
#include <string.h>

#include "bl.h"
#include "novaboot.h"
#include "owner_pub.h"

#define FLASH_BASE_ADDR bl_flash_base()
#define SLOT_OFF FIXED_PARTITION_OFFSET(slot0_partition)
#define SLOT_SIZE FIXED_PARTITION_SIZE(slot0_partition)
#define CERT_OFF FIXED_PARTITION_OFFSET(bootstate_partition) /* page 0: certificate */
#define STATE_OFF (CERT_OFF + PAGE)                          /* pages 1-3: token, counter, revoked */
#define PAGE ((uint32_t)DT_PROP(DT_CHOSEN(zephyr_flash), erase_block_size))

/* ---- flash ------------------------------------------------------------------------------------ */

static const struct device *const flash = DEVICE_DT_GET(DT_CHOSEN(zephyr_flash_controller));

static int erase_slot(void *ctx, uint32_t off, uint32_t len)
{
	ARG_UNUSED(ctx);
	for (uint32_t o = 0; o < len; o += PAGE) {
		bl_feed_watchdog();
		if (flash_erase(flash, SLOT_OFF + off + o, PAGE)) {
			return -1;
		}
	}
	return 0;
}

static int write_slot(void *ctx, uint32_t off, const uint8_t *d, uint32_t len)
{
	ARG_UNUSED(ctx);
	bl_feed_watchdog();
	return flash_write(flash, SLOT_OFF + off, d, len);
}

static int erase_cert(void *ctx)
{
	ARG_UNUSED(ctx);
	return flash_erase(flash, CERT_OFF, PAGE);
}

static int write_cert(void *ctx, const uint8_t *d, uint32_t len)
{
	uint8_t buf[NB_CERT_LEN + 8];

	ARG_UNUSED(ctx);
	memset(buf, 0xFF, sizeof(buf));
	memcpy(buf, d, len);
	return flash_write(flash, CERT_OFF, buf, ROUND_UP(len, 8));
}

static int erase_state(void *ctx, uint32_t page)
{
	ARG_UNUSED(ctx);
	return flash_erase(flash, STATE_OFF + page * PAGE, PAGE);
}

static int write_state(void *ctx, uint32_t off, const uint8_t *d, uint32_t len)
{
	ARG_UNUSED(ctx);
	return flash_write(flash, STATE_OFF + off, d, len);
}

static struct nb_flash nbf = {
	.slot = NULL, /* set in main(): bl_flash_base() + offset */
	.slot_size = SLOT_SIZE,
	.cert = NULL,
	.page = PAGE,
	.align = 8,
	.erase_slot = erase_slot,
	.write_slot = write_slot,
	.erase_cert = erase_cert,
	.write_cert = write_cert,
	.state = NULL,
	.erase_state = erase_state,
	.write_state = write_state,
};

/* ---- staged updates (Nova Light) -------------------------------------------------------------- */

#if DT_NODE_EXISTS(DT_NODELABEL(staging_partition))
#define STAGE_OFF FIXED_PARTITION_OFFSET(staging_partition)
#define STAGE_SIZE FIXED_PARTITION_SIZE(staging_partition)

static int erase_stage(void *ctx)
{
	ARG_UNUSED(ctx);
	return flash_erase(flash, STAGE_OFF, PAGE);
}

static void install_staged(const uint8_t uid[NB_UID_LEN])
{
	static uint8_t buf[1024];

	bl_feed_watchdog();
	(void)nb_stage_install(&nbf, (const uint8_t *)(FLASH_BASE_ADDR + STAGE_OFF), STAGE_SIZE, bl_target(), owner_pub,
			       uid, erase_stage, buf, sizeof(buf));
}
#endif

/* ---- messages from the host ------------------------------------------------------------------ */

/* An upload that stops half way is given up after this long without a message. Longer than the hosts wait before
 * they say a lost message again (Flasher.kt: END after 20, 40, 60 and 80 s); a host that starts over doesn't
 * wait for it, BOOT_ENTER ends the old upload at once. */
#define SESSION_QUIET_MS 90000u
/* no host: look again whether the app can start, first after START_TRY_MS, then less and less often */
#if DT_NODE_EXISTS(DT_NODELABEL(staging_partition))
#define START_TRY_MS 60000u /* no host here at all: the staged update is the only repair */
#else
#define START_TRY_MS 180000u
#endif
#define START_TRY_MAX_MS 3600000u

static struct nb_session sess;
static uint32_t last_rx_ms; /* the last bootloader message */
static bool enter_req; /* BOOT_ENTER heard */

void bl_on_message(uint8_t type, const uint8_t *p, size_t len)
{
	uint8_t reply[8];
	size_t n;

	if (type < NB_BOOT_ENTER || type > NB_BL_TOKEN) {
		return; /* the Nova app's heartbeats (10 a second) and the like: nobody is updating this chip */
	}
	last_rx_ms = k_uptime_get_32();
	if (type == NB_BOOT_ENTER) {
		/* a host starting over (its last upload died): drop that one here, in the order of the messages,
		 * since its new BEGIN can already be waiting behind this one */
		sess.active = false;
		enter_req = true;
		reply[0] = type;
		reply[1] = 0;
		memset(&reply[2], 0, 4);
		bl_link_send(NB_BL_RESULT, reply, 6, false);
		return;
	}
	n = nb_session_handle(&sess, type, p, len, reply, sizeof(reply));
	if (n) {
		bl_link_send(NB_BL_RESULT, reply, n, false);
	}
	last_rx_ms = k_uptime_get_32(); /* erasing or checking the slot takes seconds: the quiet time starts now */
}

/* ---- starting the app ------------------------------------------------------------------------ */

static void start_app(void)
{
	bl_link_flush();
	bl_start(FLASH_BASE_ADDR + SLOT_OFF + NB_HDR_AREA_FOR(bl_target())); /* locks the boot area, never returns */
}

static void send_hello(void)
{
	uint8_t h[40];
	size_t len = nb_hello(&sess, h, sizeof(h));

	bl_link_send(NB_BL_HELLO, h, len, true);
}

/* ---- main ------------------------------------------------------------------------------------- */

int main(void)
{
	static uint8_t uid[NB_UID_LEN];
	bool asked = bl_recovery_requested();
	uint32_t last_hello, last_try, try_ms = START_TRY_MS;

	bl_device_id(uid);
	nbf.slot = (const uint8_t *)(FLASH_BASE_ADDR + SLOT_OFF);
	nbf.cert = (const uint8_t *)(FLASH_BASE_ADDR + CERT_OFF);
	nbf.state = (const uint8_t *)(FLASH_BASE_ADDR + STATE_OFF);
#if DT_NODE_EXISTS(DT_NODELABEL(staging_partition))
	install_staged(uid);
#endif
	nb_session_init(&sess, &nbf, bl_target(), owner_pub, lease_pub, uid);
	if (asked) {
		bl_recovery_clear();
	}
	bl_link_start();

	/* 2. every start: say who we are (the Nova app records it), take renewals / revocations, then
	 *    start the app if the signature, revocation and lease rules allow it */
	send_hello();
	for (uint32_t t0 = k_uptime_get_32(); (uint32_t)(k_uptime_get_32() - t0) < bl_listen_ms();) {
		bl_feed_watchdog();
		bl_link_poll();
		k_msleep(1);
	}
	if (!asked && !enter_req && nb_may_start(&sess, true) == NB_OK) {
		start_app();
	}

	/* 3. wait for an update */
	bl_board_recovery();
	send_hello(); /* now with the reason the app didn't start */
	enter_req = false;
	last_hello = last_try = last_rx_ms = k_uptime_get_32();

	for (;;) {
		bl_feed_watchdog();
		bl_link_poll();
		/* after the poll: a message handled in it is not newer than `now` */
		uint32_t now = k_uptime_get_32();

		if (enter_req) {
			enter_req = false;
			last_hello = now - 500; /* answer with a HELLO now */
		}
		if (sess.active && now - last_rx_ms >= SESSION_QUIET_MS) {
			sess.active = false; /* the HELLOs below say that we are here */
		}
		if (sess.run_req) {
			sess.run_req = false;
			if (nb_may_start(&sess, true) == NB_OK) {
				start_app();
			}
		}
		if ((uint32_t)(now - last_hello) >= 500 && !sess.active) {
			last_hello = now;
			send_hello();
		}
		if ((int32_t)(last_rx_ms - last_try) > 0) {
			last_try = last_rx_ms; /* somebody is there */
			try_ms = START_TRY_MS;
		}
		if (!sess.active && now - last_try >= try_ms) {
			/* asked for an update that never came, or the install at the start failed: don't stay here
			 * for good */
			last_try = now;
			try_ms = MIN(try_ms * 2, START_TRY_MAX_MS);
#if DT_NODE_EXISTS(DT_NODELABEL(staging_partition))
			install_staged(uid);
			sess.valid = -1; /* look at the slot again */
#endif
			if (nb_may_start(&sess, true) == NB_OK) {
				start_app();
			}
		}
		bl_board_idle(now, &last_rx_ms);
		k_msleep(1);
	}
}
