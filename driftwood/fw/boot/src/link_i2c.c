/* Nova bootloader link on the video card: I2C target at 0x41 on the card bus (the card's app uses
 * 0x40). The supervisor relays the compute module's messages (Nova link CARD_BL / CARD_BL_REPLY).
 *
 *   write: type u8 | len u16 LE | payload          one message per I2C write
 *   read:  type u8 | len u16 LE | payload          the answer; type 0 = still working, read again;
 *                                                  between answers it is the latest HELLO
 */
#include <zephyr/device.h>
#include <zephyr/drivers/i2c.h>
#include <zephyr/kernel.h>
#include <string.h>

#include "bl.h"
#include "novaboot.h"

#define ADDR 0x41
#define MAX_IN (3 + 4 + NB_CHUNK)

static const struct device *const bus = DEVICE_DT_GET(DT_ALIAS(host_i2c));

static uint8_t in[MAX_IN];
static volatile uint32_t in_len, in_pos;
static volatile bool in_ready;            /* a whole message waits for the main loop */
static uint8_t out[3 + 64];               /* the answer being read */
static volatile uint32_t out_len, out_pos;
static volatile bool result_unread;       /* keep a RESULT until it has been read once */
static volatile bool reading_result;      /* the read going on started with a RESULT, not with "busy" */

static int write_requested(struct i2c_target_config *c)
{
	ARG_UNUSED(c);
	in_pos = 0;
	reading_result = false;
	return 0;
}

static int write_received(struct i2c_target_config *c, uint8_t v)
{
	ARG_UNUSED(c);
	if (in_ready) {
		return -EBUSY; /* NACK: the last message isn't handled yet */
	}
	if (in_pos < sizeof(in)) {
		in[in_pos++] = v;
	}
	return 0;
}

static int read_requested(struct i2c_target_config *c, uint8_t *v)
{
	ARG_UNUSED(c);
	out_pos = 0;
	*v = in_ready ? 0 : out[out_pos]; /* busy while a message is being handled */
	reading_result = *v == NB_BL_RESULT;
	out_pos++;
	return 0;
}

static int read_processed(struct i2c_target_config *c, uint8_t *v)
{
	ARG_UNUSED(c);
	*v = out_pos < out_len ? out[out_pos] : 0xFF;
	out_pos++;
	return 0;
}

static int stop(struct i2c_target_config *c)
{
	ARG_UNUSED(c);
	if (in_pos >= 3 && !in_ready) {
		in_len = in_pos;
		in_ready = true;
		out[0] = 0; /* busy until answered */
	} else if (in_pos == 0 && reading_result && out_pos > 1) {
		result_unread = false; /* the answer itself was read (it can be ready in the middle of a "busy" read) */
	}
	reading_result = false;
	in_pos = 0;
	return 0;
}

static const struct i2c_target_callbacks cbs = {
	.write_requested = write_requested,
	.write_received = write_received,
	.read_requested = read_requested,
	.read_processed = read_processed,
	.stop = stop,
};

static struct i2c_target_config cfg = {.address = ADDR, .callbacks = &cbs};

void bl_link_start(void)
{
	(void)i2c_target_register(bus, &cfg);
}

void bl_link_poll(void)
{
	if (in_ready) {
		uint32_t n = in[1] | (in[2] << 8);

		if (n <= in_len - 3) {
			bl_on_message(in[0], &in[3], n);
		}
		in_ready = false;
	}
}

void bl_link_send(uint8_t type, const uint8_t *p, size_t len, bool is_hello)
{
	unsigned int key;

	if (len > sizeof(out) - 3 || (is_hello && result_unread)) {
		return;
	}
	key = irq_lock();
	out[1] = (uint8_t)len;
	out[2] = (uint8_t)(len >> 8);
	memcpy(&out[3], p, len);
	out_len = 3 + len;
	out[0] = type;
	result_unread = !is_hello;
	irq_unlock(key);
}

void bl_link_flush(void)
{
	k_busy_wait(20000); /* give the supervisor a moment to read the last answer */
}
