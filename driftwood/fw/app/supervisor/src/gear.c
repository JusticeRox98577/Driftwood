/* Gear decoding from one configured CAN frame. The Ocean's gear frame is not identified yet
 * (docs/software.md, open question 1): with NOVA_GEAR_BUS = 0 nothing decodes, and the safety rules
 * keep the factory picture. */
#include "nova.h"

bool nova_gear_decode(uint8_t bus, uint32_t id, const uint8_t *data, uint8_t len, enum nova_gear *out)
{
	if (CONFIG_NOVA_GEAR_BUS == 0 || bus + 1 != CONFIG_NOVA_GEAR_BUS || id != CONFIG_NOVA_GEAR_ID ||
	    len <= CONFIG_NOVA_GEAR_BYTE) {
		return false;
	}
	uint8_t v = data[CONFIG_NOVA_GEAR_BYTE] & CONFIG_NOVA_GEAR_MASK;

	if (v == CONFIG_NOVA_GEAR_VAL_P) {
		*out = NOVA_GEAR_P;
	} else if (v == CONFIG_NOVA_GEAR_VAL_R) {
		*out = NOVA_GEAR_R;
	} else if (v == CONFIG_NOVA_GEAR_VAL_N) {
		*out = NOVA_GEAR_N;
	} else if (v == CONFIG_NOVA_GEAR_VAL_D) {
		*out = NOVA_GEAR_D;
	} else {
		*out = NOVA_GEAR_UNKNOWN;
	}
	return true;
}
