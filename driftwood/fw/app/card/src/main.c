/* Nova video card MCU: read the DIP switch, bring up the two FPD-Link chips, report their state to the
 * supervisor, and raise CARD_READY only when the card can take the display over (fw/lib/takeover).
 * CARD_READY is one input of the hardware AND gate that energises the relays (with VID_ACTIVE and
 * VID_SEL from the supervisor), so this MCU can always force the factory picture on its own.
 * While the relays are on it also holds the display wake line (cable #28) at 12 V: WAKE_EN, gated on the
 * board with the relay signal (fw/lib/wake, docs/nova-design.md 4.4). */
#include <zephyr/device.h>
#include <zephyr/drivers/gpio.h>
#include <zephyr/drivers/watchdog.h>
#include <zephyr/kernel.h>
#include <zephyr/sys/byteorder.h>

#include "card.h"
#include "nova_takeover.h"
#include "nova_wake.h"

#define IO DT_NODELABEL(card_io)
static const struct gpio_dt_spec des_pdb = GPIO_DT_SPEC_GET(IO, des_pdb_gpios);
static const struct gpio_dt_spec ser_pdb = GPIO_DT_SPEC_GET(IO, ser_pdb_gpios);
static const struct gpio_dt_spec card_ready = GPIO_DT_SPEC_GET(IO, card_ready_gpios);
static const struct gpio_dt_spec wake_en = GPIO_DT_SPEC_GET(IO, wake_en_gpios);
static const struct gpio_dt_spec card_int = GPIO_DT_SPEC_GET(IO, card_int_gpios);
static const struct gpio_dt_spec vid_lock = GPIO_DT_SPEC_GET(IO, vid_lock_gpios);
static const struct gpio_dt_spec vid_sel = GPIO_DT_SPEC_GET(IO, vid_sel_gpios);
static const struct gpio_dt_spec vid_active = GPIO_DT_SPEC_GET(IO, vid_active_gpios);
static const struct gpio_dt_spec dip_sw[4] = {
	GPIO_DT_SPEC_GET(IO, dip1_gpios), GPIO_DT_SPEC_GET(IO, dip2_gpios),
	GPIO_DT_SPEC_GET(IO, dip3_gpios), GPIO_DT_SPEC_GET(IO, dip4_gpios),
};
static const struct gpio_dt_spec led = GPIO_DT_SPEC_GET(DT_ALIAS(led0), gpios);
static const struct device *const wdt = DEVICE_DT_GET(DT_ALIAS(watchdog0));

#define DSI_CLK_DEFAULT_MHZ 446 /* 1080p60, 24 bpp, 4 lanes: 148.5 MHz x 24 / 4 / 2 */

/* the serdes set-up is tried again after 0.5 s, 1 s, ... 10 s */
#define INIT_RETRY_MIN_MS 500u
#define INIT_RETRY_MAX_MS 10000u
#define BAD_POLLS 3 /* this many in a row: the chips lost their set-up */

static int wdt_ch = -1;

void card_feed_watchdog(void)
{
	if (wdt_ch >= 0) {
		wdt_feed(wdt, wdt_ch);
	}
}

static uint8_t read_dip(void)
{
	uint8_t d = 0;

	for (int i = 0; i < 4; i++) {
		if (gpio_pin_get_dt(&dip_sw[i]) > 0) {
			d |= (uint8_t)(1u << i);
		}
	}
	return d;
}

/* LED: solid while Nova has the screen; otherwise the tap result as a blink count every 4 s
 * (1 CAN, 2 LIN, 3 serial, 4 PWM, 5 fast bus, 6 unknown, 7 no activity; docs/software.md) */
static bool led_state(bool ready, bool relays)
{
	uint8_t code = tap_led_code();
	uint32_t t = k_uptime_get_32() % 4000u;

	if (relays || code == 0) {
		return ready;
	}
	return t < code * 400u && (t % 400u) < 200u;
}

static int wdt_start(void)
{
	struct wdt_timeout_cfg c = {.window = {.min = 0, .max = 1000}, .flags = WDT_FLAG_RESET_SOC};
	int ch;

	if (!device_is_ready(wdt)) {
		return -ENODEV;
	}
	ch = wdt_install_timeout(wdt, &c);
	return (ch < 0 || wdt_setup(wdt, 0)) ? -EIO : ch;
}

int main(void)
{
	struct serdes_state st = {0};
	struct nova_wake wake;
	struct nova_takeover takeover;
	uint8_t dip, last_status = 0xFF, bad_polls = 0;
	bool init_ok = false, ready = false, wake_on = false;
	uint32_t init_at, init_wait = INIT_RETRY_MIN_MS;

	/* safe state: display wake output off, chips powered down, not ready, no interrupt */
	gpio_pin_configure_dt(&wake_en, GPIO_OUTPUT_INACTIVE);
	nova_wake_init(&wake);
	nova_takeover_init(&takeover);
	gpio_pin_configure_dt(&des_pdb, GPIO_OUTPUT_INACTIVE);
	gpio_pin_configure_dt(&ser_pdb, GPIO_OUTPUT_INACTIVE);
	gpio_pin_configure_dt(&card_ready, GPIO_OUTPUT_INACTIVE);
	gpio_pin_configure_dt(&card_int, GPIO_OUTPUT_INACTIVE);
	gpio_pin_configure_dt(&vid_lock, GPIO_OUTPUT_INACTIVE);
	gpio_pin_configure_dt(&led, GPIO_OUTPUT_INACTIVE);
	gpio_pin_configure_dt(&vid_sel, GPIO_INPUT);
	gpio_pin_configure_dt(&vid_active, GPIO_INPUT);
	for (int i = 0; i < 4; i++) {
		gpio_pin_configure_dt(&dip_sw[i], GPIO_INPUT);
	}
	sys_put_le16(DSI_CLK_DEFAULT_MHZ, (uint8_t *)&card_regs[REG_DSI_CLK_MHZ]);
	(void)card_target_start();
	wdt_ch = wdt_start();
	(void)tap_start();

	k_msleep(10); /* card rails settle (TI: supplies stable before PDB) */
	dip = read_dip();
	gpio_pin_set_dt(&des_pdb, 1);
	gpio_pin_set_dt(&ser_pdb, 1);
	k_msleep(3); /* PDB to I2C ready: 2 ms min */
	init_at = k_uptime_get_32();

	for (;;) {
		uint32_t now = k_uptime_get_32();

		if (card_reinit_req) {
			/* the compute module started (or changed) its DSI output: run the 941AS sequence again */
			card_reinit_req = false;
			card_regs[REG_CONTROL] = 0;
			init_ok = false;
			init_at = now;
			init_wait = INIT_RETRY_MIN_MS;
		}
		/* never while the display is on the card: CARD_READY goes away first, below */
		if (!init_ok && !ready && (int32_t)(now - init_at) >= 0) {
			dip = read_dip();
			init_ok = serdes_init(dip, sys_get_le16((const uint8_t *)&card_regs[REG_DSI_CLK_MHZ])) == 0;
			now = k_uptime_get_32();
			init_at = now + init_wait;
			init_wait = init_ok ? INIT_RETRY_MIN_MS : MIN(init_wait * 2u, INIT_RETRY_MAX_MS);
			bad_polls = 0;
		}
		if (serdes_poll(&st)) {
			bad_polls = 0;
		} else if (init_ok && ++bad_polls >= BAD_POLLS) {
			/* a chip restarted (its supply dipped) or the bus is gone: set up again before anything else */
			init_ok = false;
			init_at = k_uptime_get_32();
		}

		/* switches 1-3 count at the next set-up, switch 4 at once */
		dip = (uint8_t)((dip & ~DIP_TAKEOVER_OFF) | (read_dip() & DIP_TAKEOVER_OFF));

		bool takeover_off = dip & DIP_TAKEOVER_OFF;
		struct nova_takeover_in ti = {.init_ok = init_ok,
					      .off = takeover_off,
					      .pclk = st.ser_pclk,
					      .link = st.ser_link,
					      .select = gpio_pin_get_dt(&vid_sel) > 0 &&
							gpio_pin_get_dt(&vid_active) > 0};

		ready = nova_takeover_step(&takeover, &ti, k_uptime_get_32());

		const bool link = nova_takeover_link(&takeover, st.ser_link);
		uint8_t status = (ready ? ST_READY : 0) | (st.des_lock ? ST_DES_LOCK : 0) |
				 (link ? ST_SER_LOCK : 0) | (takeover_off ? ST_DIP_OFF : 0);

		int line_mv = tap_a_mv(); /* negative: no reading */
		struct nova_wake_in wi = {.ready = ready,
					  .vid_sel = gpio_pin_get_dt(&vid_sel) > 0,
					  .vid_active = gpio_pin_get_dt(&vid_active) > 0,
					  .line_mv = (uint16_t)MAX(line_mv, 0),
					  .line_valid = line_mv >= 0};
		bool wake_now = nova_wake_step(&wake, &wi, k_uptime_get_32());

		/* relays are on when the AND gate sees all three lines high */
		if (ready && wi.vid_sel && wi.vid_active) {
			status |= ST_RELAYS;
		}
		status |= nova_wake_status(&wake, &wi);
		/* The wake output goes off before the relays can release: WAKE_EN first, then CARD_READY
		 * (the 12 V switch is off within 0.1 ms, a relay takes over 1 ms). Going on, the other way
		 * round. The board's gate does the same when the supervisor drops VID_SEL or VID_ACTIVE. */
		if (!wake_now) {
			gpio_pin_set_dt(&wake_en, 0);
			if (wake_on) {
				k_busy_wait(300);
			}
		}
		gpio_pin_set_dt(&card_ready, ready);
		if (wake_now) {
			gpio_pin_set_dt(&wake_en, 1);
		}
		wake_on = wake_now;
		gpio_pin_set_dt(&vid_lock, link);
		gpio_pin_set_dt(&led, led_state(ready, status & ST_RELAYS));

		card_regs[REG_DIP] = dip;
		card_regs[REG_STATUS] = status;
		card_regs[REG_FAULT] = (init_ok ? 0 : FAULT_SERDES_SETUP) | (serdes_bus_stuck() ? FAULT_SERDES_BUS : 0);
		/* raw DS90UB948 frequency count until calibrated against a known pixel clock [verify] */
		sys_put_le32(st.freq_count, (uint8_t *)&card_regs[REG_ICC_PCLK]);
		card_regs[REG_ICC_MODE] = st.des_lock ? (st.des_dual ? 2 : 1) : 0;
		card_regs[REG_DSP_MODE] = link ? ((dip & DIP_SINGLE) ? 1 : 2) : 0;

		/* CARD_INT_N low from a status change until the supervisor reads STATUS */
		if (status != last_status) {
			last_status = status;
			card_status_read = false;
			gpio_pin_set_dt(&card_int, 1);
		} else if (card_status_read) {
			gpio_pin_set_dt(&card_int, 0);
		}
		card_feed_watchdog();
		k_msleep(20);
	}
}
