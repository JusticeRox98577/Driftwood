/* GNSS: a fix every CONFIG_NOVA_GNSS_INTERVAL_S, between LTE activity (the modem shares the radio). */
#include <nrf_modem_gnss.h>

#include "nova_nrf.h"

static void gnss_handler(int event)
{
	struct nrf_modem_gnss_pvt_data_frame pvt;

	if (event != NRF_MODEM_GNSS_EVT_PVT ||
	    nrf_modem_gnss_read(&pvt, sizeof(pvt), NRF_MODEM_GNSS_DATA_PVT) != 0) {
		return;
	}
	if (pvt.flags & NRF_MODEM_GNSS_PVT_FLAG_FIX_VALID) {
		nova.fix = true;
		nova.lat_e7 = (int32_t)(pvt.latitude * 1e7);
		nova.lon_e7 = (int32_t)(pvt.longitude * 1e7);
	}
}

int gnss_start(void)
{
	int err = nrf_modem_gnss_event_handler_set(gnss_handler);

	err = err ? err : nrf_modem_gnss_fix_interval_set(CONFIG_NOVA_GNSS_INTERVAL_S);
	err = err ? err : nrf_modem_gnss_fix_retry_set(120);
	err = err ? err : nrf_modem_gnss_use_case_set(NRF_MODEM_GNSS_USE_CASE_LOW_ACCURACY);
	return err ? err : nrf_modem_gnss_start();
}
