/*
 * 12V measurement (D2.1): MEAS_EN (P0.02) switches the 160k/20k divider on
 * through Q3/Q2, the firmware waits 25 ms for the RC node to settle, the
 * SAADC samples AIN6 (P0.19) with gain 1/4 and the 0.6 V reference,
 * oversampled 32x, and the divider is switched off again (0 uA when off).
 *
 * The caller never measures while the modem's radio is connected (the
 * F1/Q1/FB2 drop during a TX burst would read low).
 */
#include <errno.h>
#include <stdlib.h>

#include <zephyr/drivers/adc.h>
#include <zephyr/drivers/gpio.h>
#include <zephyr/kernel.h>
#include <zephyr/logging/log.h>

#include "app.h"
#include "ol_adc.h"

LOG_MODULE_REGISTER(ol_measure, CONFIG_OL_LOG_LEVEL);

#define OL_USER DT_PATH(zephyr_user)

static const struct gpio_dt_spec meas_en = GPIO_DT_SPEC_GET(OL_USER, meas_en_gpios);
static const struct adc_dt_spec vbat = ADC_DT_SPEC_GET_BY_IDX(OL_USER, 0);

static bool need_cal = true;
static bool have_cal_temp;
static int cal_temp;

int measure_init(void)
{
	int rc;

	if (!gpio_is_ready_dt(&meas_en) || !adc_is_ready_dt(&vbat)) {
		return -ENODEV;
	}
	rc = gpio_pin_configure_dt(&meas_en, GPIO_OUTPUT_INACTIVE);
	if (rc != 0) {
		return rc;
	}
	return adc_channel_setup_dt(&vbat);
}

void measure_note_temp(int temp_c)
{
	if (!have_cal_temp) {
		have_cal_temp = true;
		cal_temp = temp_c;
		return;
	}
	if (abs(temp_c - cal_temp) > OL_ADC_RECAL_DELTA_C) {
		need_cal = true; /* SAADC offset calibration at the next measurement (D6) */
		cal_temp = temp_c;
	}
}

int measure_take(int32_t *code)
{
	int16_t sample = 0;
	struct adc_sequence seq = {
		.buffer = &sample,
		.buffer_size = sizeof(sample),
	};
	int rc;

	rc = adc_sequence_init_dt(&vbat, &seq);
	if (rc != 0) {
		return rc;
	}
	seq.oversampling = 5; /* 2^5 = 32 samples (design: 16-64x) */
	seq.calibrate = need_cal;

	rc = gpio_pin_set_dt(&meas_en, 1);
	if (rc != 0) {
		return rc;
	}
	k_msleep(OL_ADC_SETTLE_MS);
	rc = adc_read(vbat.dev, &seq);
	(void)gpio_pin_set_dt(&meas_en, 0); /* always switch the divider off again */
	if (rc != 0) {
		LOG_WRN("adc_read: %d", rc);
		return rc;
	}
	need_cal = false;
	*code = sample;
	return 0;
}
