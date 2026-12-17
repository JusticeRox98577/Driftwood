/* Nova bootloader link on the supervisor: USART1 to the compute module, Nova link framing (COBS + CRC). */
#include <zephyr/device.h>
#include <zephyr/drivers/uart.h>
#include <zephyr/kernel.h>
#include <zephyr/sys/ring_buffer.h>

#include "bl.h"
#include "novalink.h"

static const struct device *const uart = DEVICE_DT_GET(DT_ALIAS(novalink_uart));
RING_BUF_DECLARE(rx_ring, 1024);
static struct nl_rx rx;
static uint8_t tx_seq;

static void uart_isr(const struct device *dev, void *user)
{
	ARG_UNUSED(user);
	while (uart_irq_update(dev) && uart_irq_is_pending(dev)) {
		if (uart_irq_rx_ready(dev)) {
			uint8_t buf[32];
			int n = uart_fifo_read(dev, buf, sizeof(buf));

			if (n > 0) {
				ring_buf_put(&rx_ring, buf, n);
			}
		}
	}
}

static void on_frame(void *ctx, uint8_t type, uint8_t seq, const uint8_t *p, size_t len)
{
	ARG_UNUSED(ctx);
	ARG_UNUSED(seq);
	bl_on_message(type, p, len);
}

void bl_link_start(void)
{
	nl_rx_init(&rx, on_frame, NULL);
	uart_irq_callback_user_data_set(uart, uart_isr, NULL);
	uart_irq_rx_enable(uart);
}

void bl_link_poll(void)
{
	uint8_t buf[64];
	uint32_t n;

	while ((n = ring_buf_get(&rx_ring, buf, sizeof(buf))) > 0) {
		nl_rx_push(&rx, buf, n);
	}
}

void bl_link_send(uint8_t type, const uint8_t *p, size_t len, bool is_hello)
{
	static uint8_t out[NL_MAX_FRAME];
	int n = nl_frame_encode(type, tx_seq++, p, len, out, sizeof(out));

	ARG_UNUSED(is_hello);
	for (int i = 0; i < n; i++) {
		uart_poll_out(uart, out[i]);
	}
}

void bl_link_flush(void)
{
	k_busy_wait(2000); /* the last bytes leave the UART */
}
