/* LTE-M with power saving (PSM), network time. The nRF9151 stays registered while the car is parked
 * (that is what makes remote commands possible) at a few hundred microamps. Where there is no network
 * (an underground car park) searching costs far more: lte_update gives up after a while. */
#include <date_time.h>
#include <modem/lte_lc.h>
#include <modem/modem_info.h>

#include "nova_nrf.h"

#define SEARCH_S 600u        /* car off: not registered this long -> LTE off */
#define GAP_MIN_S 3600u      /* ... then another try after 1, 2, 4, 6, 6, ... hours */
#define GAP_MAX_S (6u * 3600u)

static bool lte_off;         /* switched off by lte_update */
static bool searching;       /* on, but not registered: since since_s */
static uint32_t since_s;     /* searching since / off since */
static uint32_t gap_s;       /* the next pause */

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
	cloud_wake(); /* registered: a check-in that was due goes out now */
}

int lte_start(void)
{
	int err = modem_info_init();

	nova.lte = 0;
	lte_off = false;
	searching = false;
	gap_s = GAP_MIN_S;
	/* LTE-M and GNSS together */
	err = err ? err : lte_lc_system_mode_set(LTE_LC_SYSTEM_MODE_LTEM_GPS, LTE_LC_SYSTEM_MODE_PREFER_AUTO);
	err = err ? err : lte_lc_psm_req(true);
	return err ? err : lte_lc_connect_async(lte_handler);
}

bool lte_registered(void)
{
	return nova.lte == 2 || nova.lte == 3;
}

uint32_t lte_update(bool ignition)
{
	const uint32_t now = nova_up_s();

	if (lte_registered()) {
		searching = false;
		gap_s = GAP_MIN_S;
		return UINT32_MAX;
	}
	if (ignition) {
		/* the car pays for searching */
		if (lte_off && lte_lc_func_mode_set(LTE_LC_FUNC_MODE_ACTIVATE_LTE) == 0) {
			lte_off = false;
		}
		searching = false;
		since_s = now;
		gap_s = GAP_MIN_S;
		return lte_off ? 60u : UINT32_MAX;
	}
	if (!lte_off) {
		if (!searching) {
			/* the time starts now, at the loss (it wakes the cloud thread), not at the last look */
			searching = true;
			since_s = now;
		}
		if (now - since_s < SEARCH_S) {
			return SEARCH_S - (now - since_s);
		}
		if (lte_lc_func_mode_set(LTE_LC_FUNC_MODE_DEACTIVATE_LTE) == 0) {
			lte_off = true;
			searching = false;
			nova.lte = 0;
		}
		since_s = now;
		return lte_off ? gap_s : 60u;
	}
	if (now - since_s < gap_s) {
		return gap_s - (now - since_s);
	}
	if (lte_lc_func_mode_set(LTE_LC_FUNC_MODE_ACTIVATE_LTE) == 0) {
		lte_off = false;
		gap_s = MIN(gap_s * 2u, GAP_MAX_S);
	}
	since_s = now;
	return lte_off ? 60u : SEARCH_S;
}

uint32_t nova_time(void)
{
	int64_t ms;

	return date_time_now(&ms) == 0 ? (uint32_t)(ms / 1000) : 0;
}

int16_t lte_rsrp(void)
{
	int v = 0;

	if (!lte_registered()) {
		return 0;
	}
	return modem_info_get_rsrp(&v) == 0 ? (int16_t)v : 0;
}
