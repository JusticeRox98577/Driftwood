/* GNSS, between LTE activity (the modem shares the radio): a fix every CONFIG_NOVA_GNSS_INTERVAL_S while
 * the car is on; one more after it is switched off (where it is parked), then the receiver stays off. While the
 * supervisor is silent nobody knows whether the car moves: one fix, which gets old like any other. */
#include <nrf_modem_gnss.h>

#include "nova_nrf.h"

#define FIX_RETRY_S 120

static enum { G_NONE, G_DRIVING, G_PARKED, G_UNKNOWN } mode;
static bool fix_parked; /* the last fix was taken after the car was switched off: the car is still there */

static void gnss_handler(int event)
{
	struct nrf_modem_gnss_pvt_data_frame pvt;

	if (event != NRF_MODEM_GNSS_EVT_PVT ||
	    nrf_modem_gnss_read(&pvt, sizeof(pvt), NRF_MODEM_GNSS_DATA_PVT) != 0) {
		return;
	}
	if (pvt.flags & NRF_MODEM_GNSS_PVT_FLAG_FIX_VALID) {
		nova.lat_e7 = (int32_t)(pvt.latitude * 1e7);
		nova.lon_e7 = (int32_t)(pvt.longitude * 1e7);
		nova.fix_s = nova_up_s();
		nova.fix = true;
		fix_parked = mode == G_PARKED;
	}
}

int gnss_start(void)
{
	mode = G_NONE; /* gnss_update starts it */
	return nrf_modem_gnss_event_handler_set(gnss_handler);
}

void gnss_update(bool ignition)
{
	const int want = !nova_sup_fresh() ? G_UNKNOWN : ignition ? G_DRIVING : G_PARKED;
	int err;

	if ((int)mode == want) {
		return;
	}
	if (mode != G_NONE) {
		(void)nrf_modem_gnss_stop(); /* fails if a single fix is over: fine */
	}
	fix_parked = false;
	/* interval 0: one fix, or FIX_RETRY_S without one, then off by itself */
	err = nrf_modem_gnss_fix_interval_set(ignition ? CONFIG_NOVA_GNSS_INTERVAL_S : 0);
	err = err ? err : nrf_modem_gnss_fix_retry_set(FIX_RETRY_S);
	err = err ? err : nrf_modem_gnss_use_case_set(NRF_MODEM_GNSS_USE_CASE_LOW_ACCURACY);
	mode = want;
	err = err ? err : nrf_modem_gnss_start();
	if (err) {
		mode = G_NONE; /* again at the next call */
	}
}

bool gnss_fix(void)
{
	/* three missed fixes: the position is history, not where the car is */
	return nova.fix && (fix_parked || nova_up_s() - nova.fix_s < 3u * CONFIG_NOVA_GNSS_INTERVAL_S);
}
