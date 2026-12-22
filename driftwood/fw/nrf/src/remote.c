/* Remote commands (docs/nrf.md): checked here with fw/lib/novacmd, then handed to the supervisor,
 * whose transmit gate decides (Park, speed 0, 12 V, frames configured). This chip raises its half of
 * the hardware gate (TX_EN_NRF) for 2.5 s; the supervisor raises the other; a one-shot on the board
 * ends transmit after ~2.2 s whatever either firmware does. */
#include <zephyr/drivers/gpio.h>
#include <zephyr/settings/settings.h>
#include <string.h>

#include "nova_nrf.h"
#include "novacmd.h"

static const struct gpio_dt_spec tx_en = GPIO_DT_SPEC_GET(DT_NODELABEL(tx_en), gpios);
static struct nc_state st;
static K_MUTEX_DEFINE(lock);
static atomic_t pending; /* the action handed to the supervisor, 0 once it has answered */

static void report(uint8_t action, uint8_t result)
{
	uint8_t p[2] = {action, result};

	nova.last_cmd_action = action;
	nova.last_cmd_result = result;
	link_send(&to_smarc, NL_NRF_COMMAND, p, sizeof(p));
}

static void gate_off(struct k_work *w)
{
	uint8_t action;

	ARG_UNUSED(w);
	gpio_pin_set_dt(&tx_en, 0);
	action = (uint8_t)atomic_set(&pending, 0);
	if (action) {
		report(action, NL_TX_NO_ANSWER);
	}
}
static K_WORK_DELAYABLE_DEFINE(gate_work, gate_off);

static int set(const char *key, size_t len, settings_read_cb read, void *arg)
{
	if (!strcmp(key, "phones") && len == sizeof(st.phones)) {
		return read(arg, st.phones, len) == len ? 0 : -EIO;
	}
	if (!strcmp(key, "counter") && len == sizeof(st.last_counter)) {
		return read(arg, &st.last_counter, len) == len ? 0 : -EIO;
	}
	return -ENOENT;
}
SETTINGS_STATIC_HANDLER_DEFINE(nova, "nova", NULL, set, NULL, NULL);

int remote_init(void)
{
	gpio_pin_configure_dt(&tx_en, GPIO_OUTPUT_INACTIVE);
	return settings_load_subtree("nova");
}

void remote_command(const uint8_t *p, size_t len)
{
	struct nc_cmd c;
	int e;

	k_mutex_lock(&lock, K_FOREVER);
	e = nc_check(&st, p, len, nova_uid, nova_time(), &c);
	if (e == NC_OK &&
	    /* save the counter first: a reset can't make the same command usable again */
	    settings_save_one("nova/counter", &st.last_counter, sizeof(st.last_counter)) != 0) {
		e = NC_E_STORAGE; /* not saved: not carried out (and used up until the next reset) */
	}
	k_mutex_unlock(&lock);
	if (e != NC_OK) {
		report(p && len > 5 ? p[5] : 0, (uint8_t)(0x80 | e)); /* 0x80 | novacmd error */
		return;
	}
	uint8_t req[3] = {c.action, (uint8_t)c.arg, (uint8_t)(c.arg >> 8)};

	k_work_reschedule(&gate_work, K_MSEC(2500));
	atomic_set(&pending, c.action);
	gpio_pin_set_dt(&tx_en, 1);
	link_send(&to_sup, NL_TX_REQ, req, sizeof(req));
}

void remote_tx_result(const uint8_t *p, size_t len)
{
	if (len >= 2) {
		gpio_pin_set_dt(&tx_en, 0);
		atomic_set(&pending, 0);
		report(p[0], p[1]); /* enum nl_tx_result */
	}
}

int remote_pair(const uint8_t *pub, size_t len)
{
	int slot;

	k_mutex_lock(&lock, K_FOREVER);
	if (len == 0) {
		nc_unpair_all(&st, nova_time());
		slot = 0;
		settings_save_one("nova/counter", &st.last_counter, sizeof(st.last_counter));
	} else {
		slot = len == 32 ? nc_pair(&st, pub) : -1;
	}
	settings_save_one("nova/phones", st.phones, sizeof(st.phones));
	k_mutex_unlock(&lock);
	return slot;
}

uint32_t remote_counter(void)
{
	return st.last_counter;
}

uint8_t remote_phones(void)
{
	uint8_t n = 0;

	for (int i = 0; i < NC_MAX_PHONES; i++) {
		for (int k = 0; k < 32; k++) {
			if (st.phones[i][k]) {
				n++;
				break;
			}
		}
	}
	return n;
}
