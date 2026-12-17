/*
 * 12V conversion (D2.1, D6): SAADC code -> pin-16 millivolts.
 *
 *   AIN6 = code x full scale / 2^bits      (gain 1/4, 0.6 V reference: 2.4 V full scale)
 *   Vin  = AIN6 x (R1 + R2) / R2           (160 k / 20 k: x 9)
 *   Vcal = Vin x (1 + gain_ppm / 1e6) + offset_uv     (two-point factory calibration)
 *   mV   = Vcal / 1000 + owner offset trim (settings key 11)
 */
#ifndef OL_ADC_H
#define OL_ADC_H

#include "ol_common.h"

#define OL_ADC_FULL_SCALE_UV 2400000u /* gain 1/4 x 0.6 V */
#define OL_ADC_BITS 12u
#define OL_DIV_R1_OHM 160000u
#define OL_DIV_R2_OHM 20000u
#define OL_ADC_SETTLE_MS 25u       /* D2.1: wait at least 20 ms after MEAS_EN (tau 1.8 ms) */
#define OL_ADC_RECAL_DELTA_C 10    /* D6: re-run SAADC offset calibration after a 10 degC change */

typedef struct {
	bool valid;        /* false = calibration pending (flag 2) */
	int32_t gain_ppm;
	int32_t offset_uv;
	uint32_t at;       /* Unix s of the factory calibration */
} ol_cal_t;

/* Pin-16 microvolts before calibration (negative codes read as 0). */
int64_t ol_adc_code_to_vin_uv(int32_t code);

/* Calibrated and trimmed millivolts, clamped to 0..65535. */
int32_t ol_adc_to_mv(int32_t code, const ol_cal_t *cal, int32_t offset_mv);

/*
 * Factory helper: two readings m1_uv, m2_uv (uncalibrated Vin) taken at the
 * reference voltages r1_uv, r2_uv. Returns 0 and fills cal, or -1.
 */
int ol_cal_from_points(int64_t m1_uv, int64_t m2_uv, int64_t r1_uv, int64_t r2_uv, ol_cal_t *cal);

#endif /* OL_ADC_H */
