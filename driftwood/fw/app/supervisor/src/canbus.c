/* The four listen-only CAN channels (MCP2518FD). Frames go to the gear decoder at once and into a
 * queue for the compute module, which only receives the identifiers it asked for (CAN_FILTER).
 *
 * The controllers are driven by the Nova Light's listen-only driver (light/firmware/src/logic/ol_mcp_drv.c,
 * tested on the PC), not by Zephyr's can_mcp251xfd: that driver talks to the chips before main() runs,
 * when CAN_PWR_EN is still off, and needs a level-triggered interrupt, which the STM32G0's EXTI doesn't have.
 * Here the INT_N pins only wake the thread (falling edge); it then serves every chip whose pin is still low. */
#include <zephyr/drivers/gpio.h>
#include <zephyr/drivers/spi.h>
#include <zephyr/kernel.h>
#include <zephyr/sys/byteorder.h>
#include <string.h>

#include "nova.h"
#include "ol_mcp_drv.h"

BUILD_ASSERT(OL_MCP_RUN_MODE == OL_MCP_MODE_LISTEN_ONLY, "CAN controllers must only ever run in Listen Only mode");

#define NBUS 4
#define MAX_FILTERS 32

#define CAN_SYSCLK_HZ 40000000u   /* one 40 MHz crystal per controller */
#define CAN_SAMPLE_PERMILLE 800u
#define CAN_SETTLE_MS 20          /* CAN_PWR_EN to usable: load switch, 10 uF, crystal start-up */
#define CAN_POLL_MS 50            /* look at the INT pins at least this often, should an edge be missed */
#define CAN_DIAG_MS 1000u         /* mode and error check of every controller */
#define CAN_RETRY_MIN_MS 1000u    /* a controller that failed: start it again after 1 s, 2 s, ... 60 s */
#define CAN_RETRY_MAX_MS 60000u

#define CAN_SPI_OP (SPI_OP_MODE_MASTER | SPI_WORD_SET(8) | SPI_TRANSFER_MSB)
static const struct spi_dt_spec spi[NBUS] = {
	SPI_DT_SPEC_GET(DT_ALIAS(can_1), CAN_SPI_OP, 0), SPI_DT_SPEC_GET(DT_ALIAS(can_2), CAN_SPI_OP, 0),
	SPI_DT_SPEC_GET(DT_ALIAS(can_3), CAN_SPI_OP, 0), SPI_DT_SPEC_GET(DT_ALIAS(can_4), CAN_SPI_OP, 0),
};
static const struct gpio_dt_spec int_n[NBUS] = {
	GPIO_DT_SPEC_GET(DT_ALIAS(can_1), int_gpios), GPIO_DT_SPEC_GET(DT_ALIAS(can_2), int_gpios),
	GPIO_DT_SPEC_GET(DT_ALIAS(can_3), int_gpios), GPIO_DT_SPEC_GET(DT_ALIAS(can_4), int_gpios),
};
static const struct gpio_dt_spec can_pwr = GPIO_DT_SPEC_GET(DT_NODELABEL(nova_io), can_pwr_en_gpios);

struct qframe {
	struct nl_can_frame f;
};
K_MSGQ_DEFINE(can_q, sizeof(struct qframe), 64, 4);

struct filt {
	uint32_t id, mask;
};
static struct filt filters[NBUS][MAX_FILTERS];
static uint8_t nfilters[NBUS];
static K_MUTEX_DEFINE(filt_lock);

static bool wanted(uint8_t bus, uint32_t id)
{
	bool ok = false;

	k_mutex_lock(&filt_lock, K_FOREVER);
	for (uint8_t i = 0; i < nfilters[bus]; i++) {
		if ((id & filters[bus][i].mask) == (filters[bus][i].id & filters[bus][i].mask)) {
			ok = true;
			break;
		}
	}
	k_mutex_unlock(&filt_lock);
	return ok;
}

static void on_frame(void *ctx, uint8_t ch, const ol_can_frame_t *f)
{
	uint8_t bus = ch - 1u; /* 0-3, as in CAN_FRAMES and CAN_FILTER (docs/software.md) */
	uint32_t now = k_uptime_get_32();
	enum nova_gear g;

	ARG_UNUSED(ctx);
	atomic_set(&nova_in.last_can_ms, (atomic_val_t)now);
	atomic_set(&nova_in.can_seen, 1);
	/* a gear value we can't read doesn't replace the last one: that one goes stale */
	if (nova_gear_decode(bus, f->id, f->data, f->len, &g) && g != NOVA_GEAR_UNKNOWN) {
		/* gear before its time: a reader that takes the time first never pairs an old gear with a new time */
		atomic_set(&nova_in.gear, g);
		atomic_set(&nova_in.gear_ms, (atomic_val_t)now);
		atomic_set(&nova_in.gear_seen, 1);
		atomic_set(&nova_in.gear_new, 1);
	}
	if (!wanted(bus, f->id)) {
		return;
	}
	struct qframe q = {0};

	q.f.bus = bus;
	q.f.flags = (f->ext ? 1 : 0) | (f->fd ? 2 : 0) | (f->brs ? 4 : 0);
	q.f.id = f->id;
	q.f.ts_ms = now;
	q.f.dlc = f->dlc;
	memcpy(q.f.data, f->data, f->len);
	(void)k_msgq_put(&can_q, &q, K_NO_WAIT); /* drop when full: the safety path above never waits */
}

/* ---- the controllers ------------------------------------------------------------------------- */

static struct ol_mcp mcp[NBUS];
static ol_mcp_bus_t mcp_bus[NBUS];
static struct gpio_callback int_cb[NBUS];
static uint32_t retry_at[NBUS], retry_ms[NBUS];
static atomic_t power_wanted = ATOMIC_INIT(1);
static K_SEM_DEFINE(can_sem, 0, 1);

static int spi_xfer(void *ctx, const uint8_t *tx, size_t ntx, uint8_t *rx, size_t nrx)
{
	const struct spi_dt_spec *s = ctx;
	const struct spi_buf t = {.buf = (void *)tx, .len = ntx};
	const struct spi_buf r[2] = {{.buf = NULL, .len = ntx}, {.buf = rx, .len = nrx}};
	const struct spi_buf_set ts = {.buffers = &t, .count = 1}, rs = {.buffers = r, .count = 2};

	return spi_transceive_dt(s, &ts, nrx ? &rs : NULL);
}

static void delay_us(void *ctx, uint32_t us)
{
	ARG_UNUSED(ctx);
	k_usleep((int32_t)us);
}

static void int_isr(const struct device *port, struct gpio_callback *cb, uint32_t pins)
{
	ARG_UNUSED(port);
	ARG_UNUSED(cb);
	ARG_UNUSED(pins);
	k_sem_give(&can_sem);
}

static bool bus_start(int i)
{
	ol_mcp_bt_t nbt, dbt;
#ifdef CONFIG_NOVA_CAN_FD
	const uint32_t data_bps = CONFIG_NOVA_CAN_DATA_BITRATE;
#else
	const uint32_t data_bps = CONFIG_NOVA_CAN_BITRATE;
#endif
	const ol_mcp_filter_t all = {.any_type = true}; /* every identifier, 11 and 29 bits */

	if (!spi_is_ready_dt(&spi[i]) ||
	    ol_mcp_bittiming(CAN_SYSCLK_HZ, CONFIG_NOVA_CAN_BITRATE, CAN_SAMPLE_PERMILLE, false, &nbt) ||
	    ol_mcp_bittiming(CAN_SYSCLK_HZ, data_bps, CAN_SAMPLE_PERMILLE, true, &dbt)) {
		return false;
	}
	/* Listen Only: never acknowledges or transmits; the driver refuses every other running mode */
	return ol_mcp_start(&mcp[i], &nbt, &dbt, &all, 1) == 0;
}

static void bus_up(int i, bool up, uint32_t now)
{
	if (up) {
		retry_ms[i] = 0;
		atomic_or(&nova_in.can_up, BIT(i));
	} else {
		atomic_and(&nova_in.can_up, ~BIT(i));
		retry_ms[i] = retry_ms[i] ? MIN(retry_ms[i] * 2, CAN_RETRY_MAX_MS) : CAN_RETRY_MIN_MS;
		retry_at[i] = now + retry_ms[i];
	}
}

/* CAN_PWR_EN, with the pins of the unpowered chips let go so nothing feeds them through their inputs */
static void domain(bool on)
{
	if (on) {
		for (int i = 0; i < NBUS; i++) {
			(void)gpio_pin_configure_dt(&spi[i].config.cs.gpio, GPIO_OUTPUT_INACTIVE);
		}
		gpio_pin_set_dt(&can_pwr, 1);
		k_msleep(CAN_SETTLE_MS);
		for (int i = 0; i < NBUS; i++) {
			retry_ms[i] = 0;
			bus_up(i, bus_start(i), k_uptime_get_32());
			(void)gpio_pin_interrupt_configure_dt(&int_n[i], GPIO_INT_EDGE_TO_ACTIVE);
		}
		k_sem_give(&can_sem); /* a pin that was already low gives no edge */
	} else {
		for (int i = 0; i < NBUS; i++) {
			(void)gpio_pin_interrupt_configure_dt(&int_n[i], GPIO_INT_DISABLE);
			ol_mcp_stop(&mcp[i]);
			(void)gpio_pin_configure_dt(&spi[i].config.cs.gpio, GPIO_INPUT);
		}
		atomic_set(&nova_in.can_up, 0);
		gpio_pin_set_dt(&can_pwr, 0);
	}
}

static void can_thread(void *a, void *b, void *c)
{
	uint32_t errs = 0, ok = 0, last_diag = 0;
	bool on = false;

	ARG_UNUSED(a);
	ARG_UNUSED(b);
	ARG_UNUSED(c);
	for (int i = 0; i < NBUS; i++) {
		mcp_bus[i] = (ol_mcp_bus_t){.xfer = spi_xfer, .delay_us = delay_us, .ctx = (void *)&spi[i]};
		mcp[i].bus = &mcp_bus[i];
		mcp[i].ch = (uint8_t)(i + 1);
		(void)gpio_pin_configure_dt(&int_n[i], GPIO_INPUT);
		gpio_init_callback(&int_cb[i], int_isr, BIT(int_n[i].pin));
		(void)gpio_add_callback_dt(&int_n[i], &int_cb[i]);
	}
	for (;;) {
		bool want = atomic_get(&power_wanted) != 0;

		if (want != on) {
			domain(want);
			on = want;
			last_diag = k_uptime_get_32();
		}
		(void)k_sem_take(&can_sem, on ? K_MSEC(CAN_POLL_MS) : K_FOREVER);
		if (!on) {
			continue;
		}
		uint32_t now = k_uptime_get_32();
		bool diag = now - last_diag >= CAN_DIAG_MS;

		if (diag) {
			last_diag = now;
		}
		for (int i = 0; i < NBUS; i++) {
			int rc = 0;

			if (!(atomic_get(&nova_in.can_up) & BIT(i))) {
				/* one dead controller doesn't take the other three with it */
				if ((int32_t)(now - retry_at[i]) >= 0) {
					bus_up(i, bus_start(i), now);
				}
				continue;
			}
			/* again while the pin is low: a frame that arrived during the last read gives no new edge */
			for (int n = 0; n < 4 && rc >= 0 && gpio_pin_get_dt(&int_n[i]) > 0; n++) {
				rc = ol_mcp_service(&mcp[i], true, on_frame, NULL, &errs);
			}
			if (rc > 0 && gpio_pin_get_dt(&int_n[i]) > 0) {
				k_sem_give(&can_sem); /* busy bus: the other three first, then this one again */
			} /* (a pin stuck low without frames waits for CAN_POLL_MS: no busy loop) */
			if (rc >= 0 && diag) {
				rc = ol_mcp_poll_diag(&mcp[i], &errs, &ok);
			}
			if (rc < 0) {
				ol_mcp_stop(&mcp[i]);
				bus_up(i, false, now);
			}
		}
	}
}

/* Below the control loop (0), the card (4) and the Nova link (5): a flooded bus loses frames, not the picture. */
K_THREAD_STACK_DEFINE(can_stack, 1536);
static struct k_thread can_thr;

void nova_can_power(bool on)
{
	if (atomic_set(&power_wanted, on) != on) {
		k_sem_give(&can_sem);
	}
}

int nova_can_start(void)
{
	int err = gpio_pin_configure_dt(&can_pwr, GPIO_OUTPUT_INACTIVE);

	if (err) {
		return err;
	}
	k_thread_create(&can_thr, can_stack, K_THREAD_STACK_SIZEOF(can_stack), can_thread, NULL, NULL, NULL,
			K_PRIO_PREEMPT(6), 0, K_NO_WAIT);
	return 0;
}

size_t nova_can_take_batch(uint8_t *payload, size_t cap)
{
	struct nl_can_batch b;
	struct qframe q;

	nl_can_batch_begin(&b, payload, cap);
	while (k_msgq_peek(&can_q, &q) == 0) {
		if (!nl_can_batch_add(&b, &q.f)) {
			break;
		}
		(void)k_msgq_get(&can_q, &q, K_NO_WAIT);
	}
	return payload[0] ? b.len : 0;
}

void nova_can_set_filter(const uint8_t *p, size_t len)
{
	if (len < 2 || p[0] >= NBUS) {
		return;
	}
	uint8_t bus = p[0], n = p[1];

	if (n > MAX_FILTERS || len < 2u + 8u * n) {
		return;
	}
	k_mutex_lock(&filt_lock, K_FOREVER);
	for (uint8_t i = 0; i < n; i++) {
		const uint8_t *q = &p[2 + 8 * i];

		filters[bus][i].id = sys_get_le32(q);
		filters[bus][i].mask = sys_get_le32(q + 4);
	}
	nfilters[bus] = n;
	k_mutex_unlock(&filt_lock);
}
