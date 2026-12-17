/*
 * Factory provisioning shell (CONFIG_OL_FACTORY_SHELL, off in production
 * builds). Runs over SEGGER RTT on the SWD pads, before APPROTECT is set.
 *
 *   ol provision <device id: 16 hex> <K_dev: 64 hex> [gain_ppm offset_uv cal_unix [hw_rev]]
 *   ol clear       erase readings, events and summaries (bench data), keep counters
 *   ol status
 *
 * The key goes straight into PSA protected storage without the export flag
 * and is wiped from RAM (protocol 2.1 step 1).
 */
#include <errno.h>
#include <stdlib.h>
#include <string.h>

#include <zephyr/kernel.h>
#include <zephyr/shell/shell.h>

#include "app.h"
#include "ol_adc.h"

int app_factory_clear(void); /* main.c */

static int hex2bin_n(const char *s, uint8_t *out, size_t n)
{
	size_t i;

	if (strlen(s) != 2u * n) {
		return -1;
	}
	for (i = 0; i < n; i++) {
		char b[3] = {s[2 * i], s[2 * i + 1], 0};
		char *end = NULL;
		unsigned long v = strtoul(b, &end, 16);

		if (end == NULL || *end != '\0') {
			return -1;
		}
		out[i] = (uint8_t)v;
	}
	return 0;
}

static int cmd_provision(const struct shell *sh, size_t argc, char **argv)
{
	uint8_t did[OL_DID_LEN];
	uint8_t key[32];
	int rc;

	if (hex2bin_n(argv[1], did, sizeof(did)) != 0 || hex2bin_n(argv[2], key, sizeof(key)) != 0) {
		shell_error(sh, "bad id or key");
		return -EINVAL;
	}
	rc = crypto_import_key(key);
	memset(key, 0, sizeof(key));
	if (rc != 0) {
		shell_error(sh, "key import failed: %d", rc);
		return rc;
	}
	rc = store_write(OL_NVS_DEVICE_ID, did, sizeof(did));
	if (rc == 0 && argc >= 6) {
		ol_cal_t cal = {
			.valid = true,
			.gain_ppm = (int32_t)strtol(argv[3], NULL, 10),
			.offset_uv = (int32_t)strtol(argv[4], NULL, 10),
			.at = (uint32_t)strtoul(argv[5], NULL, 10),
		};

		rc = store_write(OL_NVS_CAL, &cal, sizeof(cal));
	}
	if (rc == 0 && argc >= 7) {
		uint32_t hw = (uint32_t)strtoul(argv[6], NULL, 10);

		rc = store_write(OL_NVS_HW, &hw, sizeof(hw));
	}
	shell_print(sh, rc == 0 ? "provisioned (reboot to use)" : "storage error %d", rc);
	return rc;
}

static int cmd_clear(const struct shell *sh, size_t argc, char **argv)
{
	ARG_UNUSED(argc);
	ARG_UNUSED(argv);
	shell_print(sh, app_factory_clear() == 0 ? "cleared" : "failed");
	return 0;
}

static int cmd_status(const struct shell *sh, size_t argc, char **argv)
{
	uint8_t did[OL_DID_LEN];
	ol_cal_t cal;

	ARG_UNUSED(argc);
	ARG_UNUSED(argv);
	if (store_read(OL_NVS_DEVICE_ID, did, sizeof(did)) == (int)sizeof(did)) {
		shell_print(sh, "id %02x%02x%02x%02x%02x%02x%02x%02x", did[0], did[1], did[2], did[3], did[4], did[5],
			    did[6], did[7]);
	} else {
		shell_print(sh, "id: none");
	}
	shell_print(sh, "key: %s", crypto_has_key() ? "present" : "none");
	if (store_read(OL_NVS_CAL, &cal, sizeof(cal)) == (int)sizeof(cal) && cal.valid) {
		shell_print(sh, "cal: gain %d ppm, offset %d uV", cal.gain_ppm, cal.offset_uv);
	} else {
		shell_print(sh, "cal: pending");
	}
	return 0;
}

SHELL_STATIC_SUBCMD_SET_CREATE(ol_cmds,
			       SHELL_CMD_ARG(provision, NULL, "<id hex16> <key hex64> [gain_ppm offset_uv cal_unix [hw_rev]]",
					     cmd_provision, 3, 4),
			       SHELL_CMD(clear, NULL, "erase bench readings and events", cmd_clear),
			       SHELL_CMD(status, NULL, "show provisioning", cmd_status), SHELL_SUBCMD_SET_END);
SHELL_CMD_REGISTER(ol, &ol_cmds, "Ocean Live factory commands", NULL);
