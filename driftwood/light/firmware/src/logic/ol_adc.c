#include "ol_adc.h"

int64_t ol_adc_code_to_vin_uv(int32_t code)
{
	int64_t pin_uv;

	if (code < 0) {
		code = 0;
	}
	pin_uv = ((int64_t)code * (int64_t)OL_ADC_FULL_SCALE_UV) >> OL_ADC_BITS;
	return pin_uv * (int64_t)(OL_DIV_R1_OHM + OL_DIV_R2_OHM) / (int64_t)OL_DIV_R2_OHM;
}

int32_t ol_adc_to_mv(int32_t code, const ol_cal_t *cal, int32_t offset_mv)
{
	int64_t uv = ol_adc_code_to_vin_uv(code);
	int64_t mv;

	if (cal != NULL && cal->valid) {
		uv = uv + uv * (int64_t)cal->gain_ppm / 1000000 + (int64_t)cal->offset_uv;
	}
	/* Round to the nearest millivolt. */
	mv = (uv >= 0 ? uv + 500 : uv - 500) / 1000 + (int64_t)offset_mv;
	if (mv < 0) {
		mv = 0;
	}
	if (mv > 65535) {
		mv = 65535;
	}
	return (int32_t)mv;
}

int ol_cal_from_points(int64_t m1_uv, int64_t m2_uv, int64_t r1_uv, int64_t r2_uv, ol_cal_t *cal)
{
	int64_t dm = m2_uv - m1_uv, dr = r2_uv - r1_uv;
	int64_t gain_ppm, off;

	if (dm <= 0 || dr <= 0) {
		return -1;
	}
	/* true = m * (1 + g) + o, with g = dr/dm - 1 */
	gain_ppm = (dr * 1000000 + dm / 2) / dm - 1000000;
	off = r1_uv - (m1_uv + m1_uv * gain_ppm / 1000000);
	if (gain_ppm < -200000 || gain_ppm > 200000 || off < -2000000 || off > 2000000) {
		return -1; /* more than 20 % or 2 V off: a broken board, not a calibration */
	}
	cal->valid = true;
	cal->gain_ppm = (int32_t)gain_ppm;
	cal->offset_uv = (int32_t)off;
	cal->at = 0;
	return 0;
}
