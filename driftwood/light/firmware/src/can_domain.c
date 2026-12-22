/*
 * CAN domain (D7): power switch, back-powering rules, the shared SPI bus,
 * four MCP2518FDs in Listen Only mode, session accumulators and the optional
 * raw-frame discovery log.
 *
 * Safety rules implemented here:
 *   - The domain is powered only by can_domain_power_on(), which main.c calls
 *     only when the car state machine says the car is AWAKE (never on a timer,
 *     never for an upload, never in PARKED or PROTECT).
 *   - CANn_SCTL (CH1-3 transceiver silent pins) is not an nRF pin since GPIO
 *     map rev C: it is each MCP2518FD's own GPIO0 (pin 9). Rn07 pulls S high
 *     (silent) whenever that pin is an input, which it is after power-on,
 *     brown-out and every reset; ol_mcp_start then drives it high too and
 *     ol_mcp_poll_diag checks it (src/logic/ol_mcp_drv.c). No code drives it
 *     low. CH4's S and TXD are tied high on the board.
 *   - The controllers only run in Listen Only (src/logic/ol_mcp_drv.c).
 *   - Exception, compiled out of every other build: the owner-only dev TX
 *     build (CONFIG_OL_LIGHT_TX, driftwood/docs/light-tx-dev.md) has
 *     can_domain_tx_* at the end of this file. It opens a transmit window on
 *     CH1-3 only for the length of one signed command, then returns the
 *     channel to silent Listen Only (or powers the domain off).
 *   - Power-down: controllers stopped, SPI suspended (pins disconnected by the
 *     sleep pinctrl state), every CS / INT / FLASH_CS pin set to
 *     disconnected, and only then CAN_PWR_EN low (D7.5).
 *   - Power-up: CAN_PWR_EN high, wait for 3V3_CAN, then all chip selects high
 *     before the SPI bus is resumed.
 */
#include <errno.h>

#include <zephyr/drivers/gpio.h>
#include <zephyr/drivers/spi.h>
#include <zephyr/kernel.h>
#include <zephyr/logging/log.h>
#include <zephyr/pm/device.h>

#include "app.h"
#include "mcp2518fd_lom.h"
#include "ol_can_summary.h"
#include "ol_disclog.h"
#include "nor_flash.h"
#include "spi_bus.h"

LOG_MODULE_REGISTER(ol_can, CONFIG_OL_LOG_LEVEL);

#define OL_USER DT_PATH(zephyr_user)
#define OL_SPI_NODE DT_NODELABEL(spi2)
#define OL_MCP_SYSCLK_HZ 40000000u /* one 40 MHz crystal per controller, PLL off */
#define OL_CAN_PWR_SETTLE_MS 6     /* Q4 ~1 ms soft start + ME6211 start-up; design: ~5 ms */
#define OL_SAMPLE_POINT_PERMILLE 800u

BUILD_ASSERT(DT_PROP_LEN(OL_USER, can_cs_gpios) == 4, "four CAN controller chip selects");
BUILD_ASSERT(DT_PROP_LEN(OL_USER, can_int_gpios) == 4, "four CAN controller interrupts");
/* Map rev C: the silent pins belong to the controllers (GPIO0), not to the nRF. */
BUILD_ASSERT(!DT_NODE_HAS_PROP(OL_USER, can_sctl_gpios), "GPIO map rev C: CANn_SCTL is MCP2518FD GPIO0, not an nRF pin");

static const struct device *const spi_dev = DEVICE_DT_GET(OL_SPI_NODE);
static const struct gpio_dt_spec pwr_en = GPIO_DT_SPEC_GET(OL_USER, can_pwr_en_gpios);
static const struct gpio_dt_spec flash_cs = GPIO_DT_SPEC_GET(OL_USER, flash_cs_gpios);
static const struct gpio_dt_spec cs[4] = {
	GPIO_DT_SPEC_GET_BY_IDX(OL_USER, can_cs_gpios, 0), GPIO_DT_SPEC_GET_BY_IDX(OL_USER, can_cs_gpios, 1),
	GPIO_DT_SPEC_GET_BY_IDX(OL_USER, can_cs_gpios, 2), GPIO_DT_SPEC_GET_BY_IDX(OL_USER, can_cs_gpios, 3)};
static const struct gpio_dt_spec irq[4] = {
	GPIO_DT_SPEC_GET_BY_IDX(OL_USER, can_int_gpios, 0), GPIO_DT_SPEC_GET_BY_IDX(OL_USER, can_int_gpios, 1),
	GPIO_DT_SPEC_GET_BY_IDX(OL_USER, can_int_gpios, 2), GPIO_DT_SPEC_GET_BY_IDX(OL_USER, can_int_gpios, 3)};

/* No .cs: chip selects are driven by ol_spi_xfer so they can be disconnected. */
static const struct spi_config spi_cfg = {
	.frequency = CONFIG_OL_SPI_HZ,
	.operation = SPI_WORD_SET(8) | SPI_TRANSFER_MSB | SPI_OP_MODE_MASTER,
};

/* Nominal / data bit rates per channel (unknown until the listen-only capture, D11 test 3). */
#if defined(CONFIG_OL_RESEARCH)
static uint32_t nominal_bps[4] = {
#else
static const uint32_t nominal_bps[4] = {
#endif
					CONFIG_OL_CAN1_BITRATE, CONFIG_OL_CAN2_BITRATE, CONFIG_OL_CAN3_BITRATE,
					CONFIG_OL_CAN4_BITRATE};
#if defined(CONFIG_OL_RESEARCH)
static uint32_t data_bps[4] = {
#else
static const uint32_t data_bps[4] = {
#endif
					CONFIG_OL_CAN1_DATA_BITRATE, CONFIG_OL_CAN2_DATA_BITRATE,
				     CONFIG_OL_CAN3_DATA_BITRATE, CONFIG_OL_CAN4_DATA_BITRATE};

/*
 * Hardware acceptance filters. v1 decodes no signals, so filter 0 accepts every
 * frame (for the bus statistics and the discovery log). When signals are
 * decoded, list their identifiers here so the controllers drop everything else
 * before it reaches the SPI bus (D7.5: SPI bandwidth).
 */
static const ol_mcp_filter_t filters[] = {
	{.id = 0, .mask = 0, .ext = false, .any_type = true},
};

static struct k_work_q *wq;
static struct k_work drain_work;
static struct gpio_callback int_cb;
static ol_mcp_bus_t mcp_bus[4];
static struct ol_mcp mcp[4];
static bool dom_on;
/* A controller misbehaved (unexpected mode, silent pin not silent). The domain goes off at once; the
 * next power-up is a fresh start (the controllers lost their supply in between). It stays off until
 * reboot after CAN_FAULT_MAX faults, after a refused register write (a bug here, not a glitch) and
 * after a transmit window that could not be proven closed. */
#define CAN_FAULT_MAX 3u
static bool fault;       /* set while handling one: cleared by the next fresh start */
static bool fault_new;   /* not yet reported by can_domain_take_fault */
static bool fault_latch; /* off until reboot */
static uint8_t faults;
static uint32_t lost_seen[4];
static uint32_t activity;
static ol_sess_acc_t sess;
#if defined(CONFIG_OL_RESEARCH)
static can_domain_frame_hook_t research_frame_hook;
static can_domain_error_hook_t research_error_hook;
#endif

/* Log flash: erased after a release even when logging is off, in case an
 * earlier build had the discovery log on (old owner's frames). */
static bool nor_erasing;
static bool nor_wipe_pending;
#if defined(CONFIG_OL_DISCOVERY_LOG)
static ol_dlog_t dlog;
static bool dlog_ready;
#endif

int ol_spi_xfer(const struct gpio_dt_spec *c, const struct spi_buf *tx, size_t ntx, const struct spi_buf *rx,
		size_t nrx)
{
	const struct spi_buf_set txs = {.buffers = tx, .count = ntx};
	const struct spi_buf_set rxs = {.buffers = rx, .count = nrx};
	int rc;

	if (!dom_on) {
		return -ENODEV; /* never drive the bus into an unpowered domain */
	}
	(void)gpio_pin_set_dt(c, 1);
	rc = spi_transceive(spi_dev, &spi_cfg, ntx > 0u ? &txs : NULL, nrx > 0u ? &rxs : NULL);
	(void)gpio_pin_set_dt(c, 0);
	return rc;
}

static void pins_disconnect(void)
{
	int i;

	for (i = 0; i < 4; i++) {
		(void)gpio_pin_interrupt_configure_dt(&irq[i], GPIO_INT_DISABLE);
		(void)gpio_pin_configure_dt(&irq[i], GPIO_DISCONNECTED);
		(void)gpio_pin_configure_dt(&cs[i], GPIO_DISCONNECTED);
	}
	(void)gpio_pin_configure_dt(&flash_cs, GPIO_DISCONNECTED);
}

static void int_isr(const struct device *port, struct gpio_callback *cb, gpio_port_pins_t pins)
{
	ARG_UNUSED(port);
	ARG_UNUSED(cb);
	ARG_UNUSED(pins);
	if (wq != NULL) {
		(void)k_work_submit_to_queue(wq, &drain_work);
	}
}

/* After a fault: count it, decide whether the next wake may try again, everything off. */
static void fault_off(const char *when)
{
	if (faults < UINT8_MAX) {
		faults++;
	}
	fault_new = true;
	fault_latch = fault_latch || faults >= CAN_FAULT_MAX;
	for (int i = 0; i < 4; i++) {
		fault_latch = fault_latch || mcp[i].refused;
	}
	LOG_ERR("CAN controller fault %s: CAN domain off until %s", when, fault_latch ? "reboot" : "the next wake");
	can_domain_power_off();
}

static void on_frame(void *ctx, uint8_t ch, const ol_can_frame_t *f)
{
	ARG_UNUSED(ctx);
	activity++;
	ol_sess_frame(&sess, ch, f->len, f->fd, f->ext);
#if defined(CONFIG_OL_RESEARCH)
	if (research_frame_hook != NULL && !research_frame_hook(ch, f)) {
		return; /* research filter: not this one */
	}
#endif
#if defined(CONFIG_OL_DISCOVERY_LOG)
	if (dlog_ready) {
		uint8_t fl = (uint8_t)((f->ext ? OL_DLOG_F_EXT : 0u) | (f->fd ? OL_DLOG_F_FD : 0u) |
				       (f->brs ? OL_DLOG_F_BRS : 0u) | (f->rtr ? OL_DLOG_F_RTR : 0u));

		if (ol_dlog_append(&dlog, ch, fl, f->dlc, f->ts, (uint32_t)(k_uptime_get() / 1000), f->id, f->data,
				   f->len) != 0) {
			dlog_ready = false;
			LOG_WRN("discovery log write failed; logging stopped until the next power-up");
		}
	}
#endif
}

static void drain_fn(struct k_work *w)
{
	int i, n;
	bool again = false;

	ARG_UNUSED(w);
	if (!dom_on) {
		return;
	}
	for (i = 0; i < 4; i++) {
		uint32_t errs = 0;
		bool want = false;

#if defined(CONFIG_OL_DISCOVERY_LOG)
		want = dlog_ready;
#endif
#if defined(CONFIG_OL_RESEARCH)
		want = want || research_frame_hook != NULL; /* the ID map needs the data bytes too */
#endif
		if (!mcp[i].up) {
			continue;
		}
		n = ol_mcp_service(&mcp[i], want, on_frame, NULL, &errs);
		if (errs > 0u) {
			activity += errs;
			ol_sess_errors(&sess, mcp[i].ch, errs);
#if defined(CONFIG_OL_RESEARCH)
			if (research_error_hook != NULL) {
				research_error_hook(mcp[i].ch, errs);
			}
#endif
		}
		if (n < 0 && mcp[i].fault) {
			fault = true;
		}
		if (gpio_pin_get_dt(&irq[i]) == 1) {
			again = true; /* still asserted: more frames arrived meanwhile */
		}
	}
	if (fault) {
		fault_off("while listening");
		return;
	}
	if (again) {
		(void)k_work_submit_to_queue(wq, &drain_work);
	}
}

int can_domain_init(struct k_work_q *q)
{
	int i, rc;

	wq = q;
	k_work_init(&drain_work, drain_fn);
	if (!gpio_is_ready_dt(&pwr_en) || !device_is_ready(spi_dev)) {
		return -ENODEV;
	}
	rc = gpio_pin_configure_dt(&pwr_en, GPIO_OUTPUT_INACTIVE); /* domain off (R16 also holds it low) */
	if (rc != 0) {
		return rc;
	}
	dom_on = false;
	pins_disconnect();
	rc = pm_device_action_run(spi_dev, PM_DEVICE_ACTION_SUSPEND); /* SCK/MOSI/MISO disconnected */
	if (rc != 0 && rc != -EALREADY) {
		LOG_WRN("spi suspend: %d", rc);
	}
	gpio_init_callback(&int_cb, int_isr, BIT(irq[0].pin) | BIT(irq[1].pin) | BIT(irq[2].pin) | BIT(irq[3].pin));
	for (i = 0; i < 4; i++) {
		ol_mcp_bus_init(&mcp_bus[i], &cs[i]);
		mcp[i].bus = &mcp_bus[i];
		mcp[i].ch = (uint8_t)(i + 1);
		mcp[i].up = false;
		mcp[i].fault = false;
	}
	return 0;
}

bool can_domain_is_on(void)
{
	return dom_on;
}

bool can_domain_take_fault(void)
{
	const bool f = fault_new;

	fault_new = false;
	return f;
}

bool can_domain_fault_latched(void)
{
	return fault_latch;
}

void can_domain_request_log_wipe(void)
{
	nor_wipe_pending = true;
#if defined(CONFIG_OL_DISCOVERY_LOG)
	dlog_ready = false;
#endif
}

bool can_domain_log_wipe_pending(void)
{
	return nor_wipe_pending;
}

#if defined(CONFIG_OL_DISCOVERY_LOG)
/* Start logging. The record tells a later build without the log that there are frames to erase (and so does no
 * record at all: builds from before it existed). */
static void log_mount(void)
{
	uint8_t used = 0;

	if (store_read(OL_NVS_DLOG_USED, &used, sizeof(used)) != (int)sizeof(used) || used == 0u) {
		used = 1;
		(void)store_write(OL_NVS_DLOG_USED, &used, sizeof(used));
	}
	dlog_ready = ol_dlog_mount(&dlog, nor_flash()) == 0;
}
#endif

static void nor_power_up(void)
{
#if defined(CONFIG_OL_DISCOVERY_LOG)
	dlog_ready = false;
#endif
	if (nor_init(&flash_cs) != 0) {
		return;
	}
#if !defined(CONFIG_OL_DISCOVERY_LOG)
	{
		uint8_t used;

		/* This build keeps no CAN frames. An earlier one with the log may have left some, and the ones from
		 * before this record existed left no trace of it: erase, once, unless it says the flash is empty. */
		if (store_read(OL_NVS_DLOG_USED, &used, sizeof(used)) != (int)sizeof(used) || used != 0u) {
			nor_wipe_pending = true;
		}
	}
#endif
	if (nor_wipe_pending) {
		/* Erase the whole chip (tens of seconds; polled from
		 * can_domain_take_activity, logging stays off meanwhile). */
		nor_erasing = nor_chip_erase_start() == 0;
		return;
	}
#if defined(CONFIG_OL_DISCOVERY_LOG)
	log_mount();
#endif
}

/* One controller, listen-only, at this channel's bit rates. */
static int start_channel(int i)
{
	ol_mcp_bt_t nbt, dbt;
	int rc;

	if (ol_mcp_bittiming(OL_MCP_SYSCLK_HZ, nominal_bps[i], OL_SAMPLE_POINT_PERMILLE, false, &nbt) != 0 ||
	    ol_mcp_bittiming(OL_MCP_SYSCLK_HZ, data_bps[i], OL_SAMPLE_POINT_PERMILLE, true, &dbt) != 0) {
		LOG_ERR("CAN%d: no bit timing for %u / %u bit/s", i + 1, nominal_bps[i], data_bps[i]);
		return -EINVAL;
	}
	rc = ol_mcp_start(&mcp[i], &nbt, &dbt, filters, ARRAY_SIZE(filters));
	if (mcp[i].fault) {
		fault = true;
	}
	return rc;
}

int can_domain_power_on(void)
{
	int i, rc, started = 0;

	if (!IS_ENABLED(CONFIG_OL_VARIANT_CAN)) {
		return -ENOTSUP;
	}
	if (fault_latch) {
		return -EIO; /* until reboot */
	}
	if (dom_on) {
		return 0;
	}
	fault = false; /* a fresh start: the controllers were unpowered since the fault */
	rc = gpio_pin_set_dt(&pwr_en, 1);
	if (rc != 0) {
		return rc;
	}
	k_msleep(OL_CAN_PWR_SETTLE_MS);
	dom_on = true;
	/* Every chip select high before the bus runs (no two SDOs on MISO). */
	for (i = 0; i < 4; i++) {
		(void)gpio_pin_configure_dt(&cs[i], GPIO_OUTPUT_INACTIVE);
	}
	(void)gpio_pin_configure_dt(&flash_cs, GPIO_OUTPUT_INACTIVE);
	/* Transceivers CH1-3 are silent from here: each controller has just
	 * powered up with GPIO0 (CANn_SCTL) an input, so Rn07 holds S high.
	 * ol_mcp_start drives it high as well before any mode change. */
	rc = pm_device_action_run(spi_dev, PM_DEVICE_ACTION_RESUME);
	if (rc != 0 && rc != -EALREADY) {
		LOG_ERR("spi resume: %d", rc);
		can_domain_power_off();
		return rc;
	}
	for (i = 0; i < 4; i++) {
		if (start_channel(i) == 0) {
			started++;
		}
	}
	if (fault) {
		fault_off("during start");
		return -EIO;
	}
	for (i = 0; i < 4; i++) {
		(void)gpio_pin_configure_dt(&irq[i], GPIO_INPUT);
	}
	(void)gpio_add_callback(irq[0].port, &int_cb);
	for (i = 0; i < 4; i++) {
		if (mcp[i].up) {
			(void)gpio_pin_interrupt_configure_dt(&irq[i], GPIO_INT_EDGE_TO_ACTIVE);
		}
	}
	nor_power_up();
	activity = 0;
	LOG_INF("CAN domain on, %d of 4 controllers listening", started);
	(void)k_work_submit_to_queue(wq, &drain_work);
	return 0;
}

void can_domain_power_off(void)
{
	int i, rc;

	if (dom_on) {
		(void)gpio_remove_callback(irq[0].port, &int_cb);
		for (i = 0; i < 4; i++) {
			(void)gpio_pin_interrupt_configure_dt(&irq[i], GPIO_INT_DISABLE);
			if (!fault) {
				ol_mcp_stop(&mcp[i]);
			}
			mcp[i].up = false;
		}
#if defined(CONFIG_OL_DISCOVERY_LOG)
		dlog_ready = false;
#endif
		nor_erasing = false; /* an interrupted chip erase is restarted at the next power-up */
		rc = pm_device_action_run(spi_dev, PM_DEVICE_ACTION_SUSPEND);
		if (rc != 0 && rc != -EALREADY) {
			LOG_WRN("spi suspend: %d", rc);
		}
	}
	dom_on = false; /* ol_spi_xfer refuses from here on */
	pins_disconnect();
	(void)gpio_pin_set_dt(&pwr_en, 0);
	LOG_INF("CAN domain off");
}

uint32_t can_domain_take_activity(void)
{
	uint32_t a;
	int i;

	if (!dom_on) {
		return 0;
	}
	for (i = 0; i < 4; i++) {
		uint32_t errs = 0, ok = 0;

		if (!mcp[i].up) {
			continue;
		}
		if (ol_mcp_poll_diag(&mcp[i], &errs, &ok) < 0 && mcp[i].fault) {
			fault = true;
		}
		if (errs > 0u) {
			ol_sess_errors(&sess, mcp[i].ch, errs);
		}
		activity += errs + ok;
		if (mcp[i].rx_lost != lost_seen[i]) {
			LOG_WRN("CAN%u: %u received frames lost here (FIFO full)", mcp[i].ch, mcp[i].rx_lost);
			lost_seen[i] = mcp[i].rx_lost;
		}
	}
	if (fault) {
		fault_off("in the periodic check");
		return 0;
	}
	if (nor_erasing && !nor_busy()) {
		nor_erasing = false;
		nor_wipe_pending = false;
		LOG_INF("log flash erased");
#if defined(CONFIG_OL_DISCOVERY_LOG)
		ol_dlog_reset(&dlog);
		log_mount();
#else
		{
			const uint8_t used = 0;

			(void)store_write(OL_NVS_DLOG_USED, &used, sizeof(used));
		}
#endif
	}
	(void)k_work_submit_to_queue(wq, &drain_work);
	a = activity;
	activity = 0;
	return a;
}

void can_domain_session_begin(uint32_t sn, uint32_t up, uint32_t unix_now)
{
	ol_sess_begin(&sess, sn, up, unix_now);
}

void can_domain_session_mv(int32_t mv)
{
	ol_sess_mv(&sess, mv);
}

bool can_domain_session_end(uint32_t up, uint32_t unix_now, ol_session_t *out)
{
	return ol_sess_end(&sess, up, unix_now, out);
}

#if defined(CONFIG_OL_RESEARCH)
/* ---------------- research build hooks (driftwood/docs/light-research.md) ---------------- */

void can_domain_set_research_hooks(can_domain_frame_hook_t frame_hook, can_domain_error_hook_t error_hook)
{
	research_frame_hook = frame_hook;
	research_error_hook = error_hook;
}

int can_domain_set_rate(uint8_t ch, uint32_t nominal, uint32_t data)
{
	const int i = (int)ch - 1;
	int rc;

	if (i < 0 || i > 3) {
		return -EINVAL;
	}
	nominal_bps[i] = nominal;
	data_bps[i] = data;
	if (!dom_on || fault) {
		return 0; /* used at the next power-up */
	}
	/* Restart just this controller, listen-only as always (ol_mcp_start's own checks apply). */
	(void)gpio_pin_interrupt_configure_dt(&irq[i], GPIO_INT_DISABLE);
	ol_mcp_stop(&mcp[i]);
	mcp[i].up = false;
	rc = start_channel(i);
	if (fault) {
		fault_off("during a restart");
		return -EIO;
	}
	if (mcp[i].up) {
		(void)gpio_pin_interrupt_configure_dt(&irq[i], GPIO_INT_EDGE_TO_ACTIVE);
		/* INT may have gone active before its edge interrupt was on: look once */
		(void)k_work_submit_to_queue(wq, &drain_work);
	}
	LOG_INF("CAN%d: %u / %u bit/s", ch, nominal, data);
	return rc;
}

int can_domain_log_sector(uint32_t back, uint8_t *buf, size_t cap, uint32_t *seq)
{
	const ol_flash_t *fl;
	uint32_t s, hdr[4];
	int rc;

	if (!dom_on || !dlog_ready) {
		return -ENODEV;
	}
	fl = nor_flash();
	if (cap < fl->page_size || back >= dlog.nsect) {
		return -EINVAL;
	}
	s = (dlog.cur + dlog.nsect - back) % dlog.nsect;
	rc = fl->read(fl->ctx, s * fl->page_size, hdr, sizeof(hdr));
	if (rc != 0) {
		return rc;
	}
	if (hdr[0] != OL_DLOG_MAGIC || hdr[2] != ~hdr[1] || hdr[1] != dlog.seq - back) {
		return -ENOENT; /* not written yet, or already reused */
	}
	rc = fl->read(fl->ctx, s * fl->page_size, buf, fl->page_size);
	if (rc != 0) {
		return rc;
	}
	*seq = hdr[1];
	return (int)fl->page_size;
}

uint32_t can_domain_log_seq(void)
{
	return dlog_ready ? dlog.seq : 0u;
}
#endif

#if defined(CONFIG_OL_LIGHT_TX)
/* ---------------- owner-only dev TX build (driftwood/docs/light-tx-dev.md) ----------------
 * One signed command at a time, from the application work queue (the same queue as drain_fn, so the
 * RX path never runs in the middle of a transmit window). Channels 1-3 only. Never powers the
 * domain on: with the domain off (car not awake) every call returns -ENODEV. A controller that can't
 * be brought back to silent Listen Only is a fault: the whole domain goes off until reboot. */

static int tx_idx(uint8_t ch)
{
	return (ch >= 1u && ch <= 3u) ? (int)ch - 1 : -1;
}

static void tx_fault_check(int i)
{
	if (mcp[i].fault) {
		fault = true;
		fault_latch = true;
		LOG_ERR("CAN%d: not silent after transmit", i + 1);
		fault_off("after a transmit window");
	}
}

int can_domain_tx_begin(uint8_t ch, ol_mcp_txstat_t *st)
{
	const int i = tx_idx(ch);
	int rc;

	if (i < 0) {
		return -EPERM;
	}
	if (!dom_on || fault || !mcp[i].up) {
		return -ENODEV;
	}
	rc = ol_mcp_tx_begin(&mcp[i], st);
	tx_fault_check(i);
	return rc;
}

int can_domain_tx_frame(uint8_t ch, const ol_mcp_txf_t *f, ol_mcp_txstat_t *st)
{
	const int i = tx_idx(ch);

	if (i < 0) {
		return -EPERM;
	}
	if (!dom_on || fault) {
		return -ENODEV;
	}
	return ol_mcp_tx_frame(&mcp[i], f, 50u, st);
}

int can_domain_tx_end(uint8_t ch, ol_mcp_txstat_t *st)
{
	const int i = tx_idx(ch);
	int rc;

	if (i < 0) {
		return -EPERM;
	}
	if (!dom_on) {
		return -ENODEV; /* powered off meanwhile: every controller is unpowered, S is high (Rn07) */
	}
	rc = ol_mcp_tx_end(&mcp[i], st);
	tx_fault_check(i);
	if (rc == 0 && wq != NULL) {
		(void)k_work_submit_to_queue(wq, &drain_work);
	}
	return rc;
}
#endif
