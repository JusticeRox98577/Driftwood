/* Check-ins with hardware.oceanlive.org (docs/nrf.md): telemetry up, remote commands down.
 *
 *   POST https://CONFIG_NOVA_CLOUD_HOST CONFIG_NOVA_CLOUD_PATH
 *     { uid, fw, lat, lon, fix, rsrp, gear, speed, ignition, v12, phones, counter, cmd: [action, result] }
 *   <- { commands: ["<104-byte command as hex>", ...] }
 *
 * Every CONFIG_NOVA_UPLOAD_PARKED_S while the car is off (the modem sleeps in PSM between), every
 * CONFIG_NOVA_UPLOAD_DRIVING_S while it's on. The server's CA certificate lives in the modem under
 * CONFIG_NOVA_CLOUD_SEC_TAG (provisioned at the factory).
 *
 * The thread also looks after the modem: starts it, restarts it after a crash, tells lte.c and gnss.c
 * when the car is switched on or off. A modem that doesn't start any more ends in a restart of the chip. */
#include <cJSON.h>
#include <modem/nrf_modem_lib.h>
#include <net/rest_client.h>
#include <stdio.h>
#include <string.h>
#include <zephyr/sys/reboot.h>
#include <zephyr/task_wdt/task_wdt.h>

#include "nova_nrf.h"

#define MIN_GAP_S 10u      /* between two check-ins, whatever changes */
#define LOOK_S 600u        /* look at the modem at least this often */
#define WDT_S 1800u        /* the longest wait, a check-in and a modem restart fit in many times over */
#define MODEM_TRIES 10u    /* failed modem starts in a row (about an hour) before the chip restarts */

static char body[512];
static char resp[2048];

static void hex(char *out, const uint8_t *b, size_t n)
{
	for (size_t i = 0; i < n; i++) {
		sprintf(&out[2 * i], "%02x", b[i]);
	}
}

static int unhex(const char *s, uint8_t *out, size_t cap)
{
	size_t n = strlen(s);

	if (n % 2 || n / 2 > cap) {
		return -1;
	}
	for (size_t i = 0; i < n / 2; i++) {
		unsigned int v;

		if (sscanf(&s[2 * i], "%2x", &v) != 1) {
			return -1;
		}
		out[i] = (uint8_t)v;
	}
	return (int)(n / 2);
}

static void checkin(void)
{
	char uid[25];
	struct rest_client_req_context req = {0};
	struct rest_client_resp_context r = {0};
	const bool sup = nova_sup_fresh(); /* else the car's state is unknown, not what it once was */
	static const char *const headers[] = {"Content-Type: application/json\r\n", NULL};

	hex(uid, nova_uid, sizeof(nova_uid));
	snprintf(body, sizeof(body),
		 "{\"uid\":\"%s\",\"fw\":%u,\"lat\":%d,\"lon\":%d,\"fix\":%d,\"rsrp\":%d,\"gear\":%u,\"speed\":%u,"
		 "\"ignition\":%d,\"v12\":%u,\"phones\":%u,\"counter\":%u,\"cmd\":[%u,%u]}",
		 uid, (unsigned)CONFIG_NOVA_FW_VERSION, nova.lat_e7, nova.lon_e7, gnss_fix(), nova.rsrp_dbm,
		 sup ? nova.gear : 0, sup ? nova.speed_centikmh : 0, nova_ignition(), sup ? nova.v12_mv : 0, remote_phones(), (unsigned)remote_counter(),
		 nova.last_cmd_action, nova.last_cmd_result);

	rest_client_request_defaults_set(&req);
	req.http_method = HTTP_POST;
	req.host = CONFIG_NOVA_CLOUD_HOST;
	req.url = CONFIG_NOVA_CLOUD_PATH;
	req.port = 443;
	req.sec_tag = CONFIG_NOVA_CLOUD_SEC_TAG;
	req.tls_peer_verify = REST_CLIENT_TLS_DEFAULT_PEER_VERIFY; /* required: the server must prove itself */
	req.header_fields = (const char **)headers;
	req.body = body;
	req.body_len = strlen(body);
	req.resp_buff = resp;
	req.resp_buff_len = sizeof(resp);

	if (rest_client_request(&req, &r) != 0 || r.http_status_code != 200 || !r.response) {
		return;
	}
	nova.last_checkin_ms = k_uptime_get_32();
	nova.checked_in = true;

	cJSON *root = cJSON_Parse(r.response);
	cJSON *cmds = root ? cJSON_GetObjectItem(root, "commands") : NULL;
	cJSON *c;

	cJSON_ArrayForEach(c, cmds) {
		static uint8_t raw[128];
		int n = cJSON_IsString(c) ? unhex(c->valuestring, raw, sizeof(raw)) : -1;

		if (n > 0) {
			remote_command(raw, (size_t)n);
		}
	}
	cJSON_Delete(root);
}

static K_SEM_DEFINE(wake, 0, 1);
static atomic_t modem_crashed;

void cloud_wake(void)
{
	k_sem_give(&wake);
}

/* CONFIG_NRF_MODEM_LIB_ON_FAULT_APPLICATION_SPECIFIC. Interrupt context. */
void nrf_modem_fault_handler(struct nrf_modem_fault_info *info)
{
	ARG_UNUSED(info);
	atomic_set(&modem_crashed, 1);
	cloud_wake();
}

static int modem_start(void)
{
	int err;

	(void)nrf_modem_lib_shutdown(); /* nothing to stop the first time */
	atomic_set(&modem_crashed, 0);
	err = nrf_modem_lib_init();
	err = err ? err : lte_start();
	if (!err) {
		(void)gnss_start();
	}
	return err;
}

static void cloud_thread(void *a, void *b, void *c)
{
	const int wdt = task_wdt_add(WDT_S * 1000u, NULL, NULL);
	bool modem_ok = false, ign, last_ign = false, tried = false;
	uint32_t last = 0, fails = 0, wait, period, age;

	ARG_UNUSED(a);
	ARG_UNUSED(b);
	ARG_UNUSED(c);
	for (;;) {
		if (wdt >= 0) {
			(void)task_wdt_feed(wdt);
		}
		if (!modem_ok || atomic_get(&modem_crashed)) {
			modem_ok = modem_start() == 0;
			if (!modem_ok) {
				if (++fails >= MODEM_TRIES) {
					sys_reboot(SYS_REBOOT_COLD);
				}
				k_sleep(K_SECONDS(MIN(10u << MIN(fails - 1u, 6u), LOOK_S)));
				continue;
			}
			fails = 0;
		}
		ign = nova_ignition();
		gnss_update(ign);
		wait = MIN(lte_update(ign), LOOK_S);

		period = ign ? CONFIG_NOVA_UPLOAD_DRIVING_S : CONFIG_NOVA_UPLOAD_PARKED_S;
		if (tried && ign != last_ign) {
			period = MIN_GAP_S; /* switched on or off: tell the server now */
		}
		age = nova_up_s() - last;
		if (lte_registered() && (!tried || age >= period)) {
			tried = true;
			last = nova_up_s();
			last_ign = ign;
			nova.rsrp_dbm = lte_rsrp();
			checkin();
			continue;
		}
		if (lte_registered()) {
			wait = MIN(wait, period - age);
		}
		/* registered, switched on or off, crashed: cloud_wake */
		(void)k_sem_take(&wake, K_SECONDS(MAX(wait, 1u)));
	}
}

K_THREAD_STACK_DEFINE(cloud_stack, 6144);
static struct k_thread cloud_t;

void cloud_start(void)
{
	k_thread_create(&cloud_t, cloud_stack, K_THREAD_STACK_SIZEOF(cloud_stack), cloud_thread, NULL, NULL, NULL,
			K_PRIO_PREEMPT(10), 0, K_SECONDS(5));
}
