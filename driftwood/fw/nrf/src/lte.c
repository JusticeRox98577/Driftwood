/* LTE-M with power saving (PSM), network time. The nRF9151 stays registered while the car is parked
 * (that is what makes remote commands possible) at a few hundred microamps. */
#include <date_time.h>
#include <modem/lte_lc.h>
#include <modem/modem_info.h>

#include "nova_nrf.h"

static void lte_handler(const struct lte_lc_evt *evt)
{
	if (evt->type != LTE_LC_EVT_NW_REG_STATUS) {
		return;
	}
	switch (evt->nw_reg_status) {
	case LTE_LC_NW_REG_REGISTERED_HOME:
		nova.lte = 2;
		break;
	case LTE_LC_NW_REG_REGISTERED_ROAMING:
		nova.lte = 3;
		break;
	case LTE_LC_NW_REG_REGISTRATION_DENIED:
		nova.lte = 4;
		break;
	case LTE_LC_NW_REG_SEARCHING:
		nova.lte = 1;
		break;
	default:
		nova.lte = 0;
		break;
	}
}

int lte_start(void)
{
	int err = modem_info_init();

	/* LTE-M and GNSS together */
	err = err ? err : lte_lc_system_mode_set(LTE_LC_SYSTEM_MODE_LTEM_GPS, LTE_LC_SYSTEM_MODE_PREFER_AUTO);
	err = err ? err : lte_lc_psm_req(true);
	return err ? err : lte_lc_connect_async(lte_handler);
}

uint32_t nova_time(void)
{
	int64_t ms;

	return date_time_now(&ms) == 0 ? (uint32_t)(ms / 1000) : 0;
}

int16_t lte_rsrp(void)
{
	int v = 0;

	if (nova.lte != 2 && nova.lte != 3) {
		return 0;
	}
	return modem_info_get_rsrp(&v) == 0 ? (int16_t)v : 0;
}
