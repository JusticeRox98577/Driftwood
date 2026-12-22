/* 12 V and 5 V measurements (hw/tools/design.py, supervisor sheet), once a second:
 *   VBAT_ADC (PA0): the always-on 12 V (KL30) through 160k / 20k 0.1 % (x9), switched in by MEAS_EN
 *     so the divider doesn't drain the battery; fitted on SuperNova, which needs it for the CAN
 *     transmit gate (>= 12.0 V)
 *   SW12_ADC (PA1): switched 12 V through 200k / 15k (x14.33), every model
 *   V5_ADC (PA4): the 5 V rail through 100k / 100k (x2)
 * The result goes to STATUS (v12_mv) and the transmit gate. Without the KL30 divider (Flare, Quasar)
 * the switched 12 V is reported while the car is on, else 0 (not measured). */
#include <zephyr/device.h>
#include <zephyr/drivers/adc.h>
#include <zephyr/drivers/gpio.h>
#include <zephyr/kernel.h>

#include "nova.h"

#define IO DT_NODELABEL(nova_io)
static const struct adc_dt_spec vbat = ADC_DT_SPEC_GET_BY_NAME(IO, vbat);
static const struct adc_dt_spec sw12 = ADC_DT_SPEC_GET_BY_NAME(IO, sw12);
static const struct gpio_dt_spec meas_en = GPIO_DT_SPEC_GET(IO, meas_en_gpios);

/* millivolts at the pin, averaged over 8 samples; -1 on error */
static int32_t pin_mv(const struct adc_dt_spec *ch)
{
	int16_t sample;
	struct adc_sequence seq = {.buffer = &sample, .buffer_size = sizeof(sample)};
	int32_t sum = 0;

	if (adc_sequence_init_dt(ch, &seq)) {
		return -1;
	}
	for (int i = 0; i < 8; i++) {
		if (adc_read_dt(ch, &seq)) {
			return -1;
		}
		sum += sample;
	}
	sum /= 8;
	return adc_raw_to_millivolts_dt(ch, &sum) ? -1 : sum;
}

/* pin voltage -> input voltage for a divider r_top / r_bottom */
uint32_t nova_divider_mv(int32_t pin, uint32_t r_top, uint32_t r_bottom)
{
	return pin <= 0 ? 0 : (uint32_t)((int64_t)pin * (r_top + r_bottom) / r_bottom);
}

static void meas_thread(void *a, void *b, void *c)
{
	ARG_UNUSED(a);
	ARG_UNUSED(b);
	ARG_UNUSED(c);
	if (!adc_is_ready_dt(&vbat) || adc_channel_setup_dt(&vbat) || adc_channel_setup_dt(&sw12)) {
		return; /* v12_mv stays 0: the gate refuses */
	}
	gpio_pin_configure_dt(&meas_en, GPIO_OUTPUT_INACTIVE);
	for (;;) {
		gpio_pin_set_dt(&meas_en, 1);
		k_msleep(20); /* 160k || 20k with 100 nF: 1.8 ms time constant; 5 ms would read 6 % low */
		uint32_t kl30 = nova_divider_mv(pin_mv(&vbat), 160000, 20000);

		gpio_pin_set_dt(&meas_en, 0);
		uint32_t sw = nova_divider_mv(pin_mv(&sw12), 200000, 15000);
		/* below 3 V on KL30 means the divider isn't fitted (or no battery at all) */
		uint32_t v = kl30 >= 3000 ? kl30 : (sw >= 3000 ? sw : 0);

		if (kl30 >= 3000) {
			atomic_set(&nova_in.kl30, 1);
		} else {
			atomic_cas(&nova_in.kl30, 0, 2);
		}
		atomic_set(&nova_in.v12_mv, (atomic_val_t)MIN(v, 65535u));
		k_sleep(K_SECONDS(1));
	}
}

K_THREAD_DEFINE(power_meas, 768, meas_thread, NULL, NULL, NULL, 10, 0, 0);
