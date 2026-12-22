/* A Nova link on a UART: RX bytes through a ring buffer into the COBS/CRC decoder; TX under a lock. */
#include <zephyr/device.h>
#include <zephyr/drivers/uart.h>
#include <zephyr/pm/device.h>
#include <zephyr/sys/ring_buffer.h>

#include "nova_nrf.h"

K_SEM_DEFINE(link_rx, 0, 1);

static void isr(const struct device *dev, void *user)
{
	struct nlink *l = user;

	while (uart_irq_update(dev) && uart_irq_is_pending(dev)) {
		if (uart_irq_rx_ready(dev)) {
			uint8_t buf[32];
			int n = uart_fifo_read(dev, buf, sizeof(buf));

			if (n > 0) {
				ring_buf_put(&l->rb, buf, n); /* overflow drops bytes; the CRC rejects the frame */
				k_sem_give(&link_rx);
			}
		}
	}
}

void link_init(struct nlink *l, const struct device *uart, nl_frame_cb cb)
{
	l->uart = uart;
	ring_buf_init(&l->rb, sizeof(l->rbuf), l->rbuf);
	nl_rx_init(&l->rx, cb, l);
	k_mutex_init(&l->tx);
	if (device_is_ready(uart)) {
		uart_irq_callback_user_data_set(uart, isr, l);
		uart_irq_rx_enable(uart);
	}
}

void link_poll(struct nlink *l)
{
	uint8_t buf[64];
	uint32_t n;

	while ((n = ring_buf_get(&l->rb, buf, sizeof(buf))) > 0) {
		nl_rx_push(&l->rx, buf, n);
	}
}

void link_send(struct nlink *l, uint8_t type, const uint8_t *p, size_t len)
{
	int n;

	if (!device_is_ready(l->uart)) {
		return;
	}
	k_mutex_lock(&l->tx, K_FOREVER);
	n = l->off ? 0 : nl_frame_encode(type, l->seq++, p, len, l->out, sizeof(l->out));
	for (int i = 0; i < n; i++) {
		uart_poll_out(l->uart, l->out[i]);
	}
	k_mutex_unlock(&l->tx);
}

/* The other end is off: a receiver left on costs about as much as the parked modem, and its pull-up
 * back-powers the unpowered module. */
void link_suspend(struct nlink *l, bool off)
{
	if (off == l->off || !device_is_ready(l->uart)) {
		return;
	}
	k_mutex_lock(&l->tx, K_FOREVER);
	if (off) {
		uart_irq_rx_disable(l->uart);
		(void)pm_device_action_run(l->uart, PM_DEVICE_ACTION_SUSPEND);
	} else {
		(void)pm_device_action_run(l->uart, PM_DEVICE_ACTION_RESUME);
		uart_irq_rx_enable(l->uart);
	}
	l->off = off;
	k_mutex_unlock(&l->tx);
}
