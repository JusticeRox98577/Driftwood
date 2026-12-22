/* New Nova firmware for SuperNova's nRF9151 (docs/nrf.md).
 *
 *   compute module (SMARC SER2, Nova link): status every 2 s (LTE, GNSS, check-ins, remote commands),
 *     phone pairing, BOOT_ENTER (restart into the Nova bootloader for an update)
 *   supervisor (its USART2, Nova link): car state in (STATUS, VEHICLE); checked remote commands out
 *     (TX_REQ), its gate's answer back (TX_RESULT)
 *   LTE-M + GNSS: check-ins with hardware.oceanlive.org carry telemetry up and remote commands down. */
#include <zephyr/device.h>
#include <zephyr/drivers/hwinfo.h>
#include <zephyr/kernel.h>
#include <zephyr/settings/settings.h>
#include <zephyr/sys/reboot.h>
#include <zephyr/task_wdt/task_wdt.h>
#include <string.h>

#include "nova_nrf.h"

#define NB_BOOT_ENTER 0x50
#define TARGET_NRF 3
#define SUP_FRESH_S 150u /* two missed one-minute reports of a sleeping supervisor */
#define P_SLEEP 0        /* NOVA_P_SLEEP, fw/lib/power: the compute module has no power */
#define STATUS_MS 2000u

struct nova_state nova;
uint8_t nova_uid[12];
struct nlink to_smarc, to_sup;

uint32_t nova_up_s(void)
{
	return (uint32_t)(k_uptime_get() / 1000);
}

bool nova_sup_fresh(void)
{
	return nova.sup_seen && nova_up_s() - nova.sup_s < SUP_FRESH_S;
}

bool nova_ignition(void)
{
	return nova_sup_fresh() && nova.ignition;
}

static void from_smarc(void *ctx, uint8_t type, uint8_t seq, const uint8_t *p, size_t len)
{
	ARG_UNUSED(ctx);
	ARG_UNUSED(seq);
	switch (type) {
	case NL_HELLO: {
		/* protocol version, firmware version, device ID (the Nova screen needs it to pair phones) */
		uint8_t h[18] = {NL_PROTOCOL_VERSION & 0xFF, NL_PROTOCOL_VERSION >> 8};

		memcpy(&h[2], &(uint32_t){CONFIG_NOVA_FW_VERSION}, 4);
		memcpy(&h[6], nova_uid, 12);
		link_send(&to_smarc, NL_HELLO, h, sizeof(h));
		break;
	}
	case NB_BOOT_ENTER:
		if (len >= 1 && p[0] == TARGET_NRF) {
			/* the bootloader listens for BOOT_ENTER in its start window; the app says it again there */
			sys_reboot(SYS_REBOOT_COLD);
		}
		break;
	case NL_NRF_PAIR: {
		uint8_t r[13];

		r[0] = (uint8_t)(int8_t)remote_pair(p, len);
		memcpy(&r[1], nova_uid, 12); /* the phone needs this device's ID to address commands */
		link_send(&to_smarc, NL_NRF_PAIR_RESULT, r, sizeof(r));
		break;
	}
	default:
		break; /* unknown types are ignored: either side may be newer */
	}
}

static void from_sup(void *ctx, uint8_t type, uint8_t seq, const uint8_t *p, size_t len)
{
	struct nl_status s;
	bool ign;

	ARG_UNUSED(ctx);
	ARG_UNUSED(seq);
	switch (type) {
	case NL_STATUS:
		if (nl_status_parse(p, len, &s)) {
			nova.power_state = s.power_state;
			nova.v12_mv = s.v12_mv;
			nova.sup_s = nova_up_s();
			nova.sup_seen = true;
		}
		break;
	case NL_VEHICLE:
		if (len >= 4) {
			nova.gear = p[0];
			nova.speed_centikmh = (uint16_t)(p[1] | (p[2] << 8));
			ign = nova_ignition();
			nova.ignition = p[3] != 0;
			nova.sup_s = nova_up_s();
			nova.sup_seen = true;
			if (nova_ignition() != ign) {
				cloud_wake();
			}
		}
		break;
	case NL_TX_RESULT:
		remote_tx_result(p, len);
		break;
	default:
		break;
	}
}

static void send_status(void)
{
	struct nl_nrf_status s = {
		.fw_version = CONFIG_NOVA_FW_VERSION,
		.lte = nova.lte,
		.rsrp_dbm = nova.rsrp_dbm,
		.gnss_fix = gnss_fix(),
		.lat_e7 = nova.lat_e7,
		.lon_e7 = nova.lon_e7,
		.time = nova_time(),
		.last_checkin_age_s = nova.checked_in ? (k_uptime_get_32() - nova.last_checkin_ms) / 1000 : 0xFFFFFFFFu,
		.cmd_counter = remote_counter(),
		.phones = remote_phones(),
		.last_cmd_action = nova.last_cmd_action,
		.last_cmd_result = nova.last_cmd_result,
	};
	uint8_t p[NL_NRF_STATUS_LEN];

	nl_nrf_status_put(&s, p, sizeof(p));
	link_send(&to_smarc, NL_NRF_STATUS, p, sizeof(p));
}

int main(void)
{
	const struct device *const wdt_dev = DEVICE_DT_GET(DT_ALIAS(watchdog0));
	uint32_t last_status = 0;
	int wdt = -1;

	if (device_is_ready(wdt_dev) && task_wdt_init(wdt_dev) == 0) {
		wdt = task_wdt_add(60000u, NULL, NULL);
	}
	memset(nova_uid, 0, sizeof(nova_uid));
	(void)hwinfo_get_device_id(nova_uid, sizeof(nova_uid)); /* FICR DEVICEID, as the bootloader reports */
	(void)settings_subsys_init();
	(void)remote_init();
	link_init(&to_smarc, DEVICE_DT_GET(DT_ALIAS(smarc_uart)), from_smarc);
	link_init(&to_sup, DEVICE_DT_GET(DT_ALIAS(sup_uart)), from_sup);

	cloud_start(); /* and the modem */

	for (;;) {
		uint32_t age;
		bool host_off;

		if (wdt >= 0) {
			(void)task_wdt_feed(wdt);
		}
		link_poll(&to_sup);
		link_poll(&to_smarc);
		/* the supervisor says so itself; if it says nothing, the link stays open */
		host_off = nova_sup_fresh() && nova.power_state == P_SLEEP;
		link_suspend(&to_smarc, host_off);
		age = k_uptime_get_32() - last_status;
		if (!host_off && age >= STATUS_MS) {
			last_status = k_uptime_get_32();
			send_status();
			age = 0;
		}
		(void)k_sem_take(&link_rx, host_off ? K_SECONDS(30) : K_MSEC(STATUS_MS - age));
	}
}
