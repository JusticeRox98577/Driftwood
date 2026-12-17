/* The four listen-only CAN channels (MCP2518FD). Frames go to the gear decoder at once and into a
 * queue for the compute module, which only receives the identifiers it asked for (CAN_FILTER). */
#include <zephyr/device.h>
#include <zephyr/drivers/can.h>
#include <zephyr/drivers/gpio.h>
#include <zephyr/sys/byteorder.h>
#include <string.h>

#include "nova.h"

#define NBUS 4
#define MAX_FILTERS 32

static const struct device *const buses[NBUS] = {
	DEVICE_DT_GET(DT_ALIAS(can_1)), DEVICE_DT_GET(DT_ALIAS(can_2)),
	DEVICE_DT_GET(DT_ALIAS(can_3)), DEVICE_DT_GET(DT_ALIAS(can_4)),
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
	for (uint8_t i = 0; i < nfilters[bus - 1]; i++) {
		if ((id & filters[bus - 1][i].mask) == (filters[bus - 1][i].id & filters[bus - 1][i].mask)) {
			ok = true;
			break;
		}
	}
	k_mutex_unlock(&filt_lock);
	return ok;
}

static void rx_cb(const struct device *dev, struct can_frame *frame, void *user)
{
	uint8_t bus = (uint8_t)(uintptr_t)user;
	uint32_t now = k_uptime_get_32();
	uint8_t len = can_dlc_to_bytes(frame->dlc);
	enum nova_gear g;

	ARG_UNUSED(dev);
	atomic_set(&nova_in.last_can_ms, (atomic_val_t)now);
	atomic_set(&nova_in.can_seen, 1);
	if (nova_gear_decode(bus, frame->id, frame->data, len, &g)) {
		atomic_set(&nova_in.gear, g);
		atomic_set(&nova_in.gear_ms, (atomic_val_t)now);
		atomic_set(&nova_in.gear_new, 1);
	}
	if (!wanted(bus, frame->id)) {
		return;
	}
	struct qframe q = {0};

	q.f.bus = bus;
	q.f.flags = ((frame->flags & CAN_FRAME_IDE) ? 1 : 0) | ((frame->flags & CAN_FRAME_FDF) ? 2 : 0) |
		    ((frame->flags & CAN_FRAME_BRS) ? 4 : 0);
	q.f.id = frame->id;
	q.f.ts_ms = now;
	q.f.dlc = frame->dlc;
	memcpy(q.f.data, frame->data, len);
	(void)k_msgq_put(&can_q, &q, K_NO_WAIT); /* drop when full: the safety path above never waits */
}

void nova_can_power(bool on)
{
	gpio_pin_set_dt(&can_pwr, on);
}

int nova_can_start(void)
{
	const struct can_filter all_std = {.id = 0, .mask = 0, .flags = 0};
	const struct can_filter all_ext = {.id = 0, .mask = 0, .flags = CAN_FILTER_IDE};
	int err = gpio_pin_configure_dt(&can_pwr, GPIO_OUTPUT_ACTIVE);

	if (err) {
		return err;
	}
	for (int i = 0; i < NBUS; i++) {
		const struct device *dev = buses[i];
		can_mode_t mode = CAN_MODE_LISTENONLY;

		if (!device_is_ready(dev)) {
			return -ENODEV;
		}
		err = can_set_bitrate(dev, CONFIG_NOVA_CAN_BITRATE);
#ifdef CONFIG_NOVA_CAN_FD
		if (!err) {
			err = can_set_bitrate_data(dev, CONFIG_NOVA_CAN_DATA_BITRATE);
		}
		mode |= CAN_MODE_FD;
#endif
		if (!err) {
			err = can_set_mode(dev, mode); /* listen-only: never acknowledges or transmits */
		}
		if (!err) {
			err = can_add_rx_filter(dev, rx_cb, (void *)(uintptr_t)(i + 1), &all_std) < 0 ? -EIO : 0;
		}
		if (!err) {
			err = can_add_rx_filter(dev, rx_cb, (void *)(uintptr_t)(i + 1), &all_ext) < 0 ? -EIO : 0;
		}
		if (!err) {
			err = can_start(dev);
		}
		if (err) {
			return err;
		}
	}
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
	if (len < 2 || p[0] < 1 || p[0] > NBUS) {
		return;
	}
	uint8_t bus = p[0], n = p[1];

	if (n > MAX_FILTERS || len < 2u + 8u * n) {
		return;
	}
	k_mutex_lock(&filt_lock, K_FOREVER);
	for (uint8_t i = 0; i < n; i++) {
		const uint8_t *q = &p[2 + 8 * i];

		filters[bus - 1][i].id = sys_get_le32(q);
		filters[bus - 1][i].mask = sys_get_le32(q + 4);
	}
	nfilters[bus - 1] = n;
	k_mutex_unlock(&filt_lock);
}
