/* Nova supervisor: the 10 ms control loop. Reads the shared inputs, runs the power state machine and
 * the video-select safety rules, drives the board lines, and reports to the compute module.
 * The rules themselves live in fw/lib (tested on the PC); this file only moves data. */
#include <zephyr/device.h>
#include <zephyr/drivers/gpio.h>
#include <zephyr/drivers/watchdog.h>
#include <zephyr/kernel.h>

#include "nb_stm32.h"
#include "nova.h"
#include "nova_power.h"

struct nova_inputs nova_in;

#define IO DT_NODELABEL(nova_io)
static const struct gpio_dt_spec sw12 = GPIO_DT_SPEC_GET(IO, sw12_det_gpios);
static const struct gpio_dt_spec rail_5v_off = GPIO_DT_SPEC_GET(IO, rail_5v_off_gpios);
static const struct gpio_dt_spec en_3v3m = GPIO_DT_SPEC_GET(IO, en_3v3m_gpios);
static const struct gpio_dt_spec smarc_rst = GPIO_DT_SPEC_GET(IO, smarc_rst_gpios);
static const struct gpio_dt_spec smarc_pwrbtn = GPIO_DT_SPEC_GET(IO, smarc_pwrbtn_gpios);
static const struct gpio_dt_spec smarc_sleep = GPIO_DT_SPEC_GET(IO, smarc_sleep_gpios);
static const struct gpio_dt_spec card_rst = GPIO_DT_SPEC_GET(IO, card_rst_gpios);
static const struct gpio_dt_spec vid_sel = GPIO_DT_SPEC_GET(IO, vid_sel_gpios);
static const struct gpio_dt_spec vid_active = GPIO_DT_SPEC_GET(IO, vid_active_gpios);
static const struct gpio_dt_spec tx_en = GPIO_DT_SPEC_GET(IO, tx_en_gpios);
static const struct gpio_dt_spec led = GPIO_DT_SPEC_GET(DT_ALIAS(led0), gpios);
static const struct device *const wdt = DEVICE_DT_GET(DT_ALIAS(watchdog0));

static int out(const struct gpio_dt_spec *g, int initial)
{
	return gpio_pin_configure_dt(g, initial ? GPIO_OUTPUT_ACTIVE : GPIO_OUTPUT_INACTIVE);
}

static int io_init(void)
{
	int err = 0;

	/* safe state first: 5 V off, factory picture, no transmit */
	err |= out(&rail_5v_off, 1);
	err |= out(&en_3v3m, 0);
	err |= out(&smarc_rst, 0);
	err |= out(&smarc_pwrbtn, 0);
	err |= out(&smarc_sleep, 0);
	err |= out(&card_rst, 1);
	err |= out(&vid_sel, 0);
	err |= out(&vid_active, 0);
	err |= out(&tx_en, 0);
	err |= out(&led, 0);
	err |= gpio_pin_configure_dt(&sw12, GPIO_INPUT);
	return err;
}

static int wdt_init(void)
{
	struct wdt_timeout_cfg cfg = {.window = {.min = 0, .max = 500}, .flags = WDT_FLAG_RESET_SOC};
	int ch;

	if (!device_is_ready(wdt)) {
		return -ENODEV;
	}
	ch = wdt_install_timeout(wdt, &cfg);
	if (ch < 0) {
		return ch;
	}
	return wdt_setup(wdt, 0) ? -EIO : ch;
}

int main(void)
{
	static struct nova_power pw;
	static struct nova_safety sf;
	struct nova_power_out po;
	uint32_t now = k_uptime_get_32(), last_report = now, last_card = now, last_tap = now;
	uint8_t payload[NL_MAX_PAYLOAD];
	struct nl_card card = {0};
	int wdt_ch;

	if (io_init()) {
		return 0; /* lines stay in their reset state: 5 V off, factory picture */
	}
	wdt_ch = wdt_init();
	nova_power_init(&pw, now);
	nova_safety_init(&sf);
	(void)nova_link_start();
	(void)nova_can_start();

	for (;;) {
		now = k_uptime_get_32();

		/* power */
		struct nova_power_in pi = {
			.sw12_on = gpio_pin_get_dt(&sw12) > 0,
			.last_can_ms = (uint32_t)atomic_get(&nova_in.last_can_ms),
			.can_seen = atomic_get(&nova_in.can_seen) != 0,
			.last_hb_ms = (uint32_t)atomic_get(&nova_in.last_hb_ms),
			.hb_seen = atomic_get(&nova_in.hb_seen) != 0,
			.shutdown_ack = atomic_get(&nova_in.shutdown_ack) != 0,
		};
		nova_power_step(&pw, &pi, now, &po);
		gpio_pin_set_dt(&rail_5v_off, !po.rail_5v);
		/* tell the bootloader, should the MCU reset, to keep the compute module powered */
		if (nb_bkp_get(1) != (po.rail_5v ? NB_FLAG_RAILS_ON : 0u)) {
			nb_bkp_set(1, po.rail_5v ? NB_FLAG_RAILS_ON : 0u);
		}
		gpio_pin_set_dt(&en_3v3m, po.rail_3v3m);
		gpio_pin_set_dt(&smarc_pwrbtn, po.smarc_pwrbtn);
		gpio_pin_set_dt(&smarc_rst, po.smarc_reset);
		gpio_pin_set_dt(&smarc_sleep, po.smarc_sleep);
		gpio_pin_set_dt(&card_rst, !po.card_run ||
				 (int32_t)((uint32_t)atomic_get(&nova_in.card_reset_until) - now) > 0);
		gpio_pin_set_dt(&vid_active, po.vid_active);
		if (pw.state == NOVA_P_SLEEP) {
			atomic_set(&nova_in.hb_seen, 0);
			atomic_set(&nova_in.shutdown_ack, 0);
		}
		if (po.send_shutdown_req) {
			uint8_t req[2] = {1, NOVA_SHUTDOWN_GRACE_MS / 1000};

			nova_link_send(NL_SHUTDOWN_REQ, req, sizeof(req));
		}

		/* safety: which picture */
		nova_safety_running(&sf, pw.state == NOVA_P_RUN, now);
		if (IS_ENABLED(CONFIG_NOVA_BENCH_MODE)) {
			nova_safety_gear(&sf, NOVA_GEAR_P, now);
		} else if (atomic_cas(&nova_in.gear_new, 1, 0)) {
			nova_safety_gear(&sf, (enum nova_gear)atomic_get(&nova_in.gear),
					 (uint32_t)atomic_get(&nova_in.gear_ms));
		}
		if (atomic_get(&nova_in.hb_seen)) {
			nova_safety_heartbeat(&sf, atomic_get(&nova_in.wants_nova) != 0,
					      (uint32_t)atomic_get(&nova_in.last_hb_ms));
		}
		if (pw.state == NOVA_P_RUN && (uint32_t)(now - last_card) >= 100) {
			last_card = now;
			if (nova_card_poll(&card)) {
				nova_safety_card(&sf, card.flags);
			} else {
				nova_safety_card(&sf, 0);
			}
		}
		if (pw.state == NOVA_P_RUN && (uint32_t)(now - last_tap) >= 20) {
			last_tap = now;
			nova_card_tap(now);
		}
		enum nova_why why = nova_safety_eval(&sf, now);

		gpio_pin_set_dt(&vid_sel, why == NOVA_WHY_NONE);
		gpio_pin_set_dt(&led, why == NOVA_WHY_NONE);

		/* reports to the compute module */
		if (pw.state != NOVA_P_SLEEP) {
			size_t n = nova_can_take_batch(payload, sizeof(payload));

			if (n) {
				nova_link_send(NL_CAN_FRAMES, payload, n);
			}
			if ((uint32_t)(now - last_report) >= 100) {
				struct nl_status st = {.power_state = (uint8_t)pw.state, .vid_sel = why == NOVA_WHY_NONE,
						       .reason = (uint8_t)why, .v12_mv = (uint16_t)atomic_get(&nova_in.v12_mv), .card_flags = card.flags};
				struct nl_vehicle veh = {.gear = (uint8_t)sf.gear, .speed_centikmh = 0, .ignition = pi.sw12_on};
				int k;

				last_report = now;
				k = nl_status_put(&st, payload, sizeof(payload));
				nova_link_send(NL_STATUS, payload, k);
				nova_nrf_send(NL_STATUS, payload, k);
				k = nl_vehicle_put(&veh, payload, sizeof(payload));
				nova_link_send(NL_VEHICLE, payload, k);
				nova_nrf_send(NL_VEHICLE, payload, k);
				k = nl_card_put(&card, payload, sizeof(payload));
				nova_link_send(NL_CARD, payload, k);
			}
		}
		if (wdt_ch >= 0) {
			wdt_feed(wdt, wdt_ch);
		}
		k_sleep(K_MSEC(10));
	}
}
