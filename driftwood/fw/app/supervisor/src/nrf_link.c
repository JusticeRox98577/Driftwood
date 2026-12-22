/* SuperNova: the Nova link to the nRF9151 on USART2 (115200). The supervisor sends it the car's state
 * (STATUS, VEHICLE, ten times a second, once a minute while the car sleeps); the nRF9151 sends checked remote commands (TX_REQ), and gets the
 * transmit gate's answer (TX_RESULT). On Flare and Quasar nothing answers here.
 *
 * The gate (fw/lib/safety nova_tx_gate): Park, not moving (both known and recent), 12 V >= 12.0 V, and CAN
 * frames configured for the action on this car. The Ocean's gear, speed, lock and climate frames aren't
 * identified yet, so every request is refused and nothing is transmitted; TX_EN_SUP stays low. */
#include <zephyr/device.h>
#include <zephyr/drivers/uart.h>
#include <zephyr/kernel.h>
#include <zephyr/sys/ring_buffer.h>

#include "nova.h"

static const struct device *const uart = DEVICE_DT_GET(DT_ALIAS(nrf_uart));
RING_BUF_DECLARE(nrf_ring, 512);
static K_SEM_DEFINE(nrf_sem, 0, 1);
static struct nl_rx rx;
static uint8_t seq;
static K_MUTEX_DEFINE(tx_lock);

/* the CAN frames for each remote action, once identified on the car (none yet) */
static bool frames_configured(uint8_t action)
{
	ARG_UNUSED(action);
	return false;
}

void nova_nrf_send(uint8_t type, const uint8_t *p, size_t len)
{
	static uint8_t out[NL_MAX_FRAME];
	int n;

	if (!device_is_ready(uart)) {
		return;
	}
	k_mutex_lock(&tx_lock, K_FOREVER);
	n = nl_frame_encode(type, seq++, p, len, out, sizeof(out));
	for (int i = 0; i < n; i++) {
		uart_poll_out(uart, out[i]);
	}
	k_mutex_unlock(&tx_lock);
}

static void on_frame(void *ctx, uint8_t type, uint8_t s, const uint8_t *p, size_t len)
{
	ARG_UNUSED(ctx);
	ARG_UNUSED(s);
	if (type == NL_TX_REQ && len >= 1) {
		struct nova_tx_in in = {
			.gear_seen = atomic_get(&nova_in.gear_seen) != 0,
			/* no speed frame is decoded yet (speed_seen stays 0): unknown speed counts as moving */
			.speed_seen = atomic_get(&nova_in.speed_seen) != 0,
			.speed_ms = (uint32_t)atomic_get(&nova_in.speed_ms), /* before the speed, like the gear */
			.v12_mv = (uint16_t)atomic_get(&nova_in.v12_mv),
			.frames_configured = frames_configured(p[0]),
		};

		in.gear = nova_gear_last(&in.gear_ms);
		in.speed_centikmh = (uint16_t)atomic_get(&nova_in.speed_centikmh);

		uint8_t r[2] = {p[0], (uint8_t)nova_tx_gate(&in, k_uptime_get_32())};

		/* r[1] == NL_TX_SENT would raise TX_EN_SUP and transmit the action's frames here */
		nova_nrf_send(NL_TX_RESULT, r, sizeof(r));
		nova_link_send(NL_TX_RESULT, r, sizeof(r)); /* the compute module sees it too */
	}
}

static void isr(const struct device *dev, void *user)
{
	ARG_UNUSED(user);
	while (uart_irq_update(dev) && uart_irq_is_pending(dev)) {
		if (uart_irq_rx_ready(dev)) {
			uint8_t buf[32];
			int n = uart_fifo_read(dev, buf, sizeof(buf));

			if (n > 0) {
				ring_buf_put(&nrf_ring, buf, n);
				k_sem_give(&nrf_sem);
			}
		}
	}
}

static void nrf_thread(void *a, void *b, void *c)
{
	uint8_t buf[64];

	ARG_UNUSED(a);
	ARG_UNUSED(b);
	ARG_UNUSED(c);
	if (!device_is_ready(uart)) {
		return;
	}
	nl_rx_init(&rx, on_frame, NULL);
	uart_irq_callback_user_data_set(uart, isr, NULL);
	uart_irq_rx_enable(uart);
	for (;;) {
		uint32_t n;

		k_sem_take(&nrf_sem, K_FOREVER);
		while ((n = ring_buf_get(&nrf_ring, buf, sizeof(buf))) > 0) {
			nl_rx_push(&rx, buf, n);
		}
	}
}

K_THREAD_DEFINE(nrf_link, 2048, nrf_thread, NULL, NULL, NULL, 9, 0, 0);
