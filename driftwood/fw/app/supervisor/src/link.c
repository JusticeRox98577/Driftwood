/* Nova link to the compute module over USART1 (docs/software.md). RX bytes go through a ring buffer
 * into the COBS/CRC frame decoder; frames update the shared inputs. TX is from the control thread. */
#include <zephyr/device.h>
#include <zephyr/drivers/uart.h>
#include <zephyr/sys/ring_buffer.h>

#include <zephyr/sys/reboot.h>

#include "nb_stm32.h"
#include "nova.h"

static const struct device *const uart = DEVICE_DT_GET(DT_ALIAS(novalink_uart));
RING_BUF_DECLARE(rx_ring, 1024);
static K_SEM_DEFINE(rx_sem, 0, 1);
static struct nl_rx rx;
static uint8_t tx_seq;
static K_MUTEX_DEFINE(tx_lock);

static void uart_isr(const struct device *dev, void *user)
{
	ARG_UNUSED(user);
	while (uart_irq_update(dev) && uart_irq_is_pending(dev)) {
		if (uart_irq_rx_ready(dev)) {
			uint8_t buf[32];
			int n = uart_fifo_read(dev, buf, sizeof(buf));

			if (n > 0) {
				ring_buf_put(&rx_ring, buf, n); /* overflow drops bytes; the CRC rejects the frame */
				k_sem_give(&rx_sem);
			}
		}
	}
}

static void on_frame(void *ctx, uint8_t type, uint8_t seq, const uint8_t *p, size_t len)
{
	uint32_t now = k_uptime_get_32();
	struct nl_heartbeat hb;

	ARG_UNUSED(ctx);
	ARG_UNUSED(seq);
	switch (type) {
	case NL_HEARTBEAT:
		if (nl_heartbeat_parse(p, len, &hb)) {
			atomic_set(&nova_in.wants_nova, hb.wants_nova);
			atomic_set(&nova_in.last_hb_ms, (atomic_val_t)now);
			atomic_set(&nova_in.hb_seen, 1);
		}
		break;
	case NL_SHUTDOWN_ACK:
		atomic_set(&nova_in.shutdown_ack, 1);
		break;
	case 0x50: /* NB_BOOT_ENTER: restart into the bootloader, which waits for an update */
		if (len >= 1 && p[0] == 1) {
			nb_bkp_set(0, NB_FLAG_RECOVERY);
			sys_reboot(SYS_REBOOT_COLD);
		}
		break;
	case NL_CARD_BL:
		nova_card_bl_request(p, len);
		break;
	case NL_TAP_CTL:
		if (len >= 1) {
			atomic_set(&nova_in.tap_ctl, 0x100 | p[0]); /* written to the card by the control loop */
		}
		break;
	case NL_CAN_FILTER:
		nova_can_set_filter(p, len);
		break;
	case NL_HELLO: {
		uint8_t hello[2] = {NL_PROTOCOL_VERSION & 0xFF, NL_PROTOCOL_VERSION >> 8};

		nova_link_send(NL_HELLO, hello, sizeof(hello));
		break;
	}
	default:
		break; /* unknown types are ignored: either side may be newer */
	}
}

static void link_rx_thread(void *a, void *b, void *c)
{
	ARG_UNUSED(a);
	ARG_UNUSED(b);
	ARG_UNUSED(c);
	uint8_t buf[64];

	for (;;) {
		k_sem_take(&rx_sem, K_FOREVER);
		uint32_t n;

		while ((n = ring_buf_get(&rx_ring, buf, sizeof(buf))) > 0) {
			nl_rx_push(&rx, buf, n);
		}
	}
}
K_THREAD_STACK_DEFINE(link_stack, 2048);
static struct k_thread link_thread;

void nova_link_send(uint8_t type, const uint8_t *payload, size_t len)
{
	static uint8_t frame[NL_MAX_FRAME];

	k_mutex_lock(&tx_lock, K_FOREVER);
	int n = nl_frame_encode(type, tx_seq++, payload, len, frame, sizeof(frame));

	for (int i = 0; i < n; i++) {
		uart_poll_out(uart, frame[i]);
	}
	k_mutex_unlock(&tx_lock);
}

int nova_link_start(void)
{
	if (!device_is_ready(uart)) {
		return -ENODEV;
	}
	nl_rx_init(&rx, on_frame, NULL);
	uart_irq_callback_user_data_set(uart, uart_isr, NULL);
	uart_irq_rx_enable(uart);
	k_thread_create(&link_thread, link_stack, K_THREAD_STACK_SIZEOF(link_stack), link_rx_thread,
			NULL, NULL, NULL, K_PRIO_PREEMPT(5), 0, K_NO_WAIT);
	return 0;
}
