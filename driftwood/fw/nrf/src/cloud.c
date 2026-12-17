/* Check-ins with hardware.oceanlive.org (docs/nrf.md): telemetry up, remote commands down.
 *
 *   POST https://CONFIG_NOVA_CLOUD_HOST CONFIG_NOVA_CLOUD_PATH
 *     { uid, fw, lat, lon, fix, rsrp, gear, speed, ignition, v12, phones, counter, cmd: [action, result] }
 *   <- { commands: ["<104-byte command as hex>", ...] }
 *
 * Every CONFIG_NOVA_UPLOAD_PARKED_S while the car is off (the modem sleeps in PSM between), every
 * CONFIG_NOVA_UPLOAD_DRIVING_S while it's on. The server's CA certificate lives in the modem under
 * CONFIG_NOVA_CLOUD_SEC_TAG (provisioned at the factory). */
#include <cJSON.h>
#include <net/rest_client.h>
#include <stdio.h>
#include <string.h>

#include "nova_nrf.h"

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
	struct rest_client_req_context req;
	struct rest_client_resp_context r;
	static const char *const headers[] = {"Content-Type: application/json\r\n", NULL};

	hex(uid, nova_uid, sizeof(nova_uid));
	snprintf(body, sizeof(body),
		 "{\"uid\":\"%s\",\"fw\":%u,\"lat\":%d,\"lon\":%d,\"fix\":%d,\"rsrp\":%d,\"gear\":%u,\"speed\":%u,"
		 "\"ignition\":%d,\"v12\":%u,\"phones\":%u,\"counter\":%u,\"cmd\":[%u,%u]}",
		 uid, (unsigned)CONFIG_NOVA_FW_VERSION, nova.lat_e7, nova.lon_e7, nova.fix, nova.rsrp_dbm, nova.gear,
		 nova.speed_centikmh, nova.ignition, nova.v12_mv, remote_phones(), (unsigned)remote_counter(),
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

static void cloud_thread(void *a, void *b, void *c)
{
	ARG_UNUSED(a);
	ARG_UNUSED(b);
	ARG_UNUSED(c);
	for (;;) {
		if (nova.lte == 2 || nova.lte == 3) {
			nova.rsrp_dbm = lte_rsrp();
			checkin();
		}
		k_sleep(K_SECONDS(nova.ignition ? CONFIG_NOVA_UPLOAD_DRIVING_S : CONFIG_NOVA_UPLOAD_PARKED_S));
	}
}

K_THREAD_STACK_DEFINE(cloud_stack, 6144);
static struct k_thread cloud_t;

void cloud_start(void)
{
	k_thread_create(&cloud_t, cloud_stack, K_THREAD_STACK_SIZEOF(cloud_stack), cloud_thread, NULL, NULL, NULL,
			K_PRIO_PREEMPT(10), 0, K_SECONDS(5));
}
