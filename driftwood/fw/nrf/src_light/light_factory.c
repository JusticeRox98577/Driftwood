/* Nova firmware, Light build: factory commands over RTT (CONFIG_OL_FACTORY_SHELL, factory images only).
 *
 *   nova id                                   the device ID the server and the app use
 *   nova point 1 <mV>   (supply at about 12 V)  two-point 12 V calibration: set the bench supply, read its
 *   nova point 2 <mV>   (supply at about 14 V)  true voltage on a meter at J5, type it in mV; point 2 computes
 *                                             and stores the calibration
 *   nova cal1 <mV>                            one point only (e.g. a 12 V adapter): corrects the offset;
 *                                             the 0.1 % divider sets the gain. Two points are better.
 *   nova read                                 the calibrated 12 V now
 *   nova cal <gain_ppm> <offset_uv> <unix>    store a calibration computed elsewhere
 *   nova status                               ID and calibration */
#include <stdlib.h>
#include <zephyr/shell/shell.h>

#include "app.h"
#include "light_main.h"

static void print_id(const struct shell *sh)
{
	const uint8_t *u = light_uid();

	shell_print(sh, "id: %02x%02x%02x%02x%02x%02x%02x%02x%02x%02x%02x%02x", u[0], u[1], u[2], u[3], u[4], u[5],
		    u[6], u[7], u[8], u[9], u[10], u[11]);
}

static int cmd_id(const struct shell *sh, size_t argc, char **argv)
{
	ARG_UNUSED(argc);
	ARG_UNUSED(argv);
	print_id(sh);
	return 0;
}

static int cmd_cal(const struct shell *sh, size_t argc, char **argv)
{
	ol_cal_t c = {.valid = true};

	ARG_UNUSED(argc);
	c.gain_ppm = (int32_t)strtol(argv[1], NULL, 10);
	c.offset_uv = (int32_t)strtol(argv[2], NULL, 10);
	c.at = (uint32_t)strtoul(argv[3], NULL, 10);
	if (c.gain_ppm < -100000 || c.gain_ppm > 100000 || c.offset_uv < -200000 || c.offset_uv > 200000) {
		shell_error(sh, "out of range");
		return -EINVAL;
	}
	if (light_store_cal(&c) != 0) {
		shell_error(sh, "not stored");
		return -EIO;
	}
	shell_print(sh, "stored");
	return 0;
}

/* the uncalibrated input voltage, averaged over 8 readings */
static int read_uv(int64_t *uv)
{
	int64_t sum = 0;

	for (int i = 0; i < 8; i++) {
		int32_t code;
		int rc = measure_take(&code);

		if (rc != 0) {
			return rc;
		}
		sum += ol_adc_code_to_vin_uv(code);
	}
	*uv = sum / 8;
	return 0;
}

static int64_t p1_meas_uv, p1_true_uv;
static bool have_p1;

static int cmd_point(const struct shell *sh, size_t argc, char **argv)
{
	const long which = strtol(argv[1], NULL, 10);
	const long true_mv = strtol(argv[2], NULL, 10);
	int64_t uv;
	ol_cal_t c = {0};

	ARG_UNUSED(argc);
	if ((which != 1 && which != 2) || true_mv < 8000 || true_mv > 16000) {
		shell_error(sh, "nova point <1|2> <true mV, 8000..16000>");
		return -EINVAL;
	}
	if (read_uv(&uv) != 0) {
		shell_error(sh, "measurement failed");
		return -EIO;
	}
	shell_print(sh, "measured %lld uV (uncalibrated), meter %ld mV", uv, true_mv);
	if (which == 1) {
		p1_meas_uv = uv;
		p1_true_uv = (int64_t)true_mv * 1000;
		have_p1 = true;
		shell_print(sh, "point 1 kept: now set the supply about 2 V higher and run nova point 2 <mV>");
		return 0;
	}
	if (!have_p1) {
		shell_error(sh, "run nova point 1 first");
		return -EINVAL;
	}
	if (ol_cal_from_points(p1_meas_uv, uv, p1_true_uv, (int64_t)true_mv * 1000, &c) != 0) {
		shell_error(sh, "the two points don't make sense (same voltage, or more than 20 %% off): check the wiring");
		return -EINVAL;
	}
	c.valid = true;
	if (light_store_cal(&c) != 0) {
		shell_error(sh, "not stored");
		return -EIO;
	}
	have_p1 = false;
	shell_print(sh, "stored: gain %d ppm, offset %d uV", c.gain_ppm, c.offset_uv);
	return 0;
}

static int cmd_cal1(const struct shell *sh, size_t argc, char **argv)
{
	const long true_mv = strtol(argv[1], NULL, 10);
	int64_t uv, off;
	ol_cal_t c = {.valid = true};

	ARG_UNUSED(argc);
	if (true_mv < 8000 || true_mv > 16000) {
		shell_error(sh, "nova cal1 <true mV, 8000..16000>");
		return -EINVAL;
	}
	if (read_uv(&uv) != 0) {
		shell_error(sh, "measurement failed");
		return -EIO;
	}
	off = (int64_t)true_mv * 1000 - uv;
	if (off < -2000000 || off > 2000000) {
		shell_error(sh, "measured %lld uV, more than 2 V from the meter: check the wiring", uv);
		return -EINVAL;
	}
	c.offset_uv = (int32_t)off;
	if (light_store_cal(&c) != 0) {
		shell_error(sh, "not stored");
		return -EIO;
	}
	have_p1 = false;
	shell_print(sh, "stored: offset %d uV (one point; gain from the divider)", c.offset_uv);
	return 0;
}

static int cmd_read(const struct shell *sh, size_t argc, char **argv)
{
	int32_t code;

	ARG_UNUSED(argc);
	ARG_UNUSED(argv);
	if (measure_take(&code) != 0) {
		shell_error(sh, "measurement failed");
		return -EIO;
	}
	shell_print(sh, "12 V: %d mV%s", ol_adc_to_mv(code, light_cal(), 0), light_cal()->valid ? "" : " (not calibrated)");
	return 0;
}

static int cmd_status(const struct shell *sh, size_t argc, char **argv)
{
	const ol_cal_t *c = light_cal();

	ARG_UNUSED(argc);
	ARG_UNUSED(argv);
	print_id(sh);
	if (c->valid) {
		shell_print(sh, "cal: gain %d ppm, offset %d uV, at %u", c->gain_ppm, c->offset_uv, c->at);
	} else {
		shell_print(sh, "cal: none");
	}
	return 0;
}

SHELL_STATIC_SUBCMD_SET_CREATE(nova_cmds, SHELL_CMD(id, NULL, "device ID", cmd_id),
			       SHELL_CMD_ARG(point, NULL, "<1|2> <true mV>: two-point 12 V calibration", cmd_point, 3, 0),
			       SHELL_CMD_ARG(cal1, NULL, "<true mV>: one-point 12 V calibration", cmd_cal1, 2, 0),
			       SHELL_CMD(read, NULL, "the calibrated 12 V now", cmd_read),
			       SHELL_CMD_ARG(cal, NULL, "<gain_ppm> <offset_uv> <unix>", cmd_cal, 4, 0),
			       SHELL_CMD(status, NULL, "ID and calibration", cmd_status), SHELL_SUBCMD_SET_END);
SHELL_CMD_REGISTER(nova, &nova_cmds, "Nova factory commands", NULL);
