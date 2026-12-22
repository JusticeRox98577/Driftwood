/*
 * LTE-M with PSM (D5, D10), on a 1NCE SIM (owner decision: design around 1NCE).
 * The modem only connects for a check-in. With PSM granted it stays registered
 * and sleeps between uploads; if the network refuses PSM (or registration
 * fails) the radio is switched off until the next check-in (D5.4), so it never
 * keeps searching or reconnecting on its own. Two exceptions, both from 1NCE's
 * No-Harm-to-Network guideline:
 *   - while the car is awake (energy from the car's DC-DC) and the next
 *     check-in is within 2 h, a refused PSM does not switch the radio off: the
 *     PDN connection is kept instead of re-attaching for every upload
 *     (suggested limit 24 attaches a day; ol_keep_attached decides);
 *   - registration lost outside a check-in (PSM granted, car parked in a dead
 *     spot): flight mode after CONFIG_OL_LOST_REG_OFF_S, so the modem does not
 *     keep searching on the 12V battery.
 *
 * "Off" is flight mode, AT+CFUN=4, not AT+CFUN=0: Nordic's AT command
 * reference warns that CFUN=0 writes the modem's state to its non-volatile
 * memory, and recommends CFUN=4 when the radio is switched on and off often.
 * Up to ~134 check-ins a day for 10 years would be hundreds of thousands of
 * NVM writes with CFUN=0. Power in CFUN=4 is the same. The cost: the network
 * parameters CFUN=0 would store are not refreshed, so a re-attach may take a
 * little longer. Confirm on the bench with the nRF91x1 modem firmware used.
 *
 * 1NCE specifics (help.1nce.com, checked 2026-11-18):
 *   - APN is mandatory, there is no automatic APN: Platform 2.0 SIMs (1NCE Inc.
 *     orders from 2026-10-01, other 1NCE entities from Q4 2026) use
 *     "sensor.net", Platform 1.0 SIMs "iot.1nce.net". No user name or password,
 *     IPv4 only. Context 0 is set with AT+CGDCONT while the radio is off. The
 *     APN that last registered is kept in NVS and used first. Until an APN has
 *     registered on this device (or after 4 failed registrations in a row), a
 *     failed registration tries the other one at the next check-in, so a SIM
 *     batch on the other platform still connects (a wrong APN could never be
 *     fixed over the air).
 *   - Coverage list (Oct 2026): LTE-M in the US and most of the EU, but not in
 *     IT, PT, GR, SK, BG, HR, MT, CY, which have NB-IoT. LTE-M is preferred;
 *     NB-IoT only where no LTE-M cell is found (CONFIG_OL_NBIOT_FALLBACK).
 *     No band lock: the nRF9151 covers the US and EU LTE-M/NB-IoT bands.
 *   - No SMS anywhere in this firmware (250 SMS for the SIM's life; SMS is not
 *     possible on NB-IoT and 1NCE delivers MT-SMS only over GSM).
 */
#include <errno.h>
#include <stdio.h>
#include <string.h>

#include <modem/lte_lc.h>
#include <modem/nrf_modem_lib.h>
#include <nrf_modem_at.h>
#include <zephyr/kernel.h>
#include <zephyr/logging/log.h>

#include "app.h"
#include "ol_time.h"

LOG_MODULE_REGISTER(ol_modem, CONFIG_OL_LOG_LEVEL);

static K_SEM_DEFINE(reg_sem, 0, 1);
static atomic_t registered;
static atomic_t rrc_connected;
static atomic_t psm_granted;
static atomic_t session_open; /* registered (so a PDP session existed) since the radio last went off and was counted */
/* Radio control (radio_on, the APN, every CFUN change) only ever runs on the
 * application work queue (check-ins, lost_work) or in main() before it starts. */
static struct k_work_q *wq;
static bool radio_on;
static bool ever_registered;

/* APNs, in order. An empty fallback means only the first is used. */
static const char *const apns[] = {CONFIG_OL_APN, CONFIG_OL_APN_FALLBACK};
static uint8_t apn_idx;   /* the APN for the next attach */
static uint8_t apn_saved; /* as stored in NVS (the one that last registered) */
static bool apn_verified; /* apn_saved has registered on this device (NVS record present) */
static bool apn_set;      /* the modem's context 0 holds apns[apn_idx] */
static uint8_t reg_fails; /* check-ins without registration in a row, this boot */
static uint8_t conn_fails; /* attempts to reach the server that failed while registered, in a row */
static int64_t reattach_at; /* uptime ms of the last forced re-attach, 0 = none yet */
#define OL_CONN_FAILS 2u /* ... that many: the PDN is dead, attach anew */
#define OL_REATTACH_MIN_MS (3600 * 1000LL) /* 1NCE No-Harm: no attach loop */
static bool modem_up;       /* the modem library runs and the modem is set up */
static atomic_t modem_fault; /* the modem crashed: modem_recover */

/* Once an APN has registered on this device, a coverage gap must not flip it: only this many
 * failed registrations in a row (several days with the no-network back-off; for example a
 * replaced SIM from the other 1NCE platform) start trying the other one again. */
#define OL_APN_UNLOCK_FAILS 4u

static void lost_fn(struct k_work *w);
static K_WORK_DELAYABLE_DEFINE(lost_work, lost_fn);
static void fault_fn(struct k_work *w);
static K_WORK_DEFINE(fault_work, fault_fn);

static size_t apn_count(void)
{
	return CONFIG_OL_APN_FALLBACK[0] != '\0' ? 2u : 1u;
}

/* Default PDP context (cid 0). Only while the radio is off (CFUN=0 or 4). */
static int apn_apply(void)
{
	int rc = nrf_modem_at_printf("AT+CGDCONT=0,\"%s\",\"%s\"", CONFIG_OL_PDN_FAMILY, apns[apn_idx]);

	if (rc != 0) {
		LOG_ERR("APN %s: %d", apns[apn_idx], rc);
		return rc;
	}
	apn_set = true;
	LOG_INF("APN %s, PDP type %s", apns[apn_idx], CONFIG_OL_PDN_FAMILY);
	return 0;
}

static void lte_handler(const struct lte_lc_evt *const evt)
{
	switch (evt->type) {
	case LTE_LC_EVT_NW_REG_STATUS:
		if (evt->nw_reg_status == LTE_LC_NW_REG_REGISTERED_HOME ||
		    evt->nw_reg_status == LTE_LC_NW_REG_REGISTERED_ROAMING) {
			atomic_set(&registered, 1);
			atomic_set(&session_open, 1);
			k_sem_give(&reg_sem);
			(void)k_work_cancel_delayable(&lost_work);
		} else {
			atomic_set(&registered, 0);
			/* Not registered (searching, denied, or our own CFUN=4). lost_fn decides;
			 * k_work_schedule keeps an earlier deadline if one is already pending. */
			if (wq != NULL) {
				(void)k_work_schedule_for_queue(wq, &lost_work, K_SECONDS(CONFIG_OL_LOST_REG_OFF_S));
			}
		}
		break;
	case LTE_LC_EVT_PSM_UPDATE:
		/* active_time is -1 when the network did not grant PSM. */
		atomic_set(&psm_granted, evt->psm_cfg.active_time >= 0 ? 1 : 0);
		LOG_INF("PSM: tau %d s, active %d s", evt->psm_cfg.tau, evt->psm_cfg.active_time);
		break;
	case LTE_LC_EVT_RRC_UPDATE:
		atomic_set(&rrc_connected, evt->rrc_mode == LTE_LC_RRC_MODE_CONNECTED ? 1 : 0);
		break;
	default:
		break;
	}
}

/* Flight mode. */
static void radio_off(void)
{
	if (lte_lc_func_mode_set(LTE_LC_FUNC_MODE_OFFLINE) != 0) {
		return;
	}
	radio_on = false;
	atomic_set(&registered, 0);
	atomic_set(&rrc_connected, 0);
}

/* Registration lost outside a check-in and not back: stop searching on the 12V battery.
 * Runs on the application work queue, so never during a check-in. */
static void lost_fn(struct k_work *w)
{
	ARG_UNUSED(w);
	if (radio_on && !atomic_get(&registered)) {
		LOG_WRN("not registered for %d s: flight mode until the next check-in", CONFIG_OL_LOST_REG_OFF_S);
		radio_off(); /* the ended session is counted at the next modem_idle */
	}
}

/* The modem firmware crashed (CONFIG_NRF_MODEM_LIB_ON_FAULT_APPLICATION_SPECIFIC). Interrupt context. */
void nrf_modem_fault_handler(struct nrf_modem_fault_info *info)
{
	ARG_UNUSED(info);
	atomic_set(&modem_fault, 1);
	if (wq != NULL) {
		(void)k_work_submit_to_queue(wq, &fault_work);
	}
}

static int modem_setup(void);

/* Restart the modem after a crash, or after a start-up that failed. On the application work queue. */
static int modem_recover(void)
{
	LOG_ERR("modem %s: restarting it", modem_up ? "crashed" : "not running");
	transport_close();
	(void)nrf_modem_lib_shutdown();
	modem_up = false;
	radio_on = false;
	apn_set = false;
	atomic_set(&registered, 0);
	atomic_set(&rrc_connected, 0);
	atomic_set(&psm_granted, 0);
	atomic_set(&modem_fault, 0);
	return modem_setup();
}

static void fault_fn(struct k_work *w)
{
	ARG_UNUSED(w);
	if (atomic_get(&modem_fault)) {
		(void)modem_recover(); /* if it fails: again at the next check-in (modem_connect) */
	}
}

int modem_init(struct k_work_q *q)
{
	wq = q;
	return modem_setup();
}

static int modem_setup(void)
{
	int rc = nrf_modem_lib_init();

	if (rc != 0) {
		LOG_ERR("nrf_modem_lib_init: %d", rc);
		return rc;
	}
	modem_up = true;
	lte_lc_register_handler(lte_handler);
#if defined(CONFIG_OL_NBIOT_FALLBACK)
	/* LTE-M first; NB-IoT only where no LTE-M cell is found (1NCE has no LTE-M in some EU countries). */
	rc = lte_lc_system_mode_set(LTE_LC_SYSTEM_MODE_LTEM_NBIOT, LTE_LC_SYSTEM_MODE_PREFER_LTEM);
#else
	/* LTE-M only (protocol 1.2 sizes and energy assume LTE-M). */
	rc = lte_lc_system_mode_set(LTE_LC_SYSTEM_MODE_LTEM, LTE_LC_SYSTEM_MODE_PREFER_AUTO);
#endif
	if (rc != 0) {
		LOG_WRN("system mode: %d", rc);
	}
	/* PSM only. No eDRX request: the device needs no downlink between check-ins. */
	rc = lte_lc_psm_param_set_seconds(CONFIG_OL_PSM_TAU_S, CONFIG_OL_PSM_ACTIVE_S);
	rc = rc ? rc : lte_lc_psm_req(true);
	if (rc != 0) {
		LOG_WRN("psm request: %d", rc);
	}
	(void)nrf_modem_at_printf("AT+CSCON=1");     /* RRC state, so the ADC never samples during TX */
	(void)nrf_modem_at_printf("AT%%XCONNSTAT=1"); /* data counters for the budget (UNVERIFIED on nRF9151) */
	/* APN: the one that last registered, if stored and still configured. */
	apn_verified = store_read(OL_NVS_APN, &apn_saved, sizeof(apn_saved)) == (int)sizeof(apn_saved) &&
		       apn_saved < apn_count();
	if (!apn_verified) {
		apn_saved = 0;
	}
	apn_idx = apn_saved;
	(void)apn_apply();
	/* Credentials can only be written while the radio is off (it is, after init). */
	rc = transport_provision_certs();
	if (rc != 0) {
		LOG_ERR("CA provisioning: %d", rc);
	}
	return 0;
}

int modem_connect(k_timeout_t timeout)
{
	int rc;

	if (!modem_up || atomic_get(&modem_fault)) {
		rc = modem_recover();
		if (rc != 0) {
			return rc;
		}
	}
	if (atomic_get(&registered)) {
		return 0;
	}
	k_sem_reset(&reg_sem);
	if (!radio_on) {
		if (!apn_set) {
			(void)apn_apply(); /* the radio is off: context 0 can change now */
		}
		rc = lte_lc_func_mode_set(LTE_LC_FUNC_MODE_NORMAL);
		if (rc != 0) {
			return rc;
		}
		radio_on = true;
	}
	if (!atomic_get(&registered)) {
		(void)k_sem_take(&reg_sem, timeout);
	}
	if (!atomic_get(&registered)) {
		/* No registration. The cause is not visible here (no coverage, or an APN
		 * the network rejects), so until an APN has worked on this device (or after
		 * OL_APN_UNLOCK_FAILS in a row) the other APN goes first next time. modem_idle
		 * switches the radio off, which is when context 0 can change. */
		if (reg_fails < UINT8_MAX) {
			reg_fails++;
		}
		if (apn_count() > 1u && (!apn_verified || reg_fails >= OL_APN_UNLOCK_FAILS)) {
			apn_idx = (uint8_t)((apn_idx + 1u) % apn_count());
			apn_set = false;
			LOG_INF("next attach with APN %s", apns[apn_idx]);
		}
		return -ETIMEDOUT;
	}
	ever_registered = true;
	reg_fails = 0;
	if (apn_idx != apn_saved || !apn_verified) {
		/* This APN works with this SIM: use it first from now on, also after a reset. */
		apn_saved = apn_idx;
		apn_verified = true;
		(void)store_write(OL_NVS_APN, &apn_saved, sizeof(apn_saved));
		LOG_INF("APN %s registered: kept", apns[apn_idx]);
	}
	return 0;
}

bool modem_ever_registered(void)
{
	return ever_registered;
}

void modem_conn_result(bool ok)
{
	if (ok) {
		conn_fails = 0;
	} else if (conn_fails < UINT8_MAX) {
		conn_fails++;
	}
}

bool modem_idle(bool keep_attached)
{
	if (radio_on && conn_fails >= OL_CONN_FAILS &&
	    (reattach_at == 0 || k_uptime_get() - reattach_at >= OL_REATTACH_MIN_MS)) {
		LOG_WRN("registered, but %u connections in a row failed: detaching", conn_fails);
		conn_fails = 0;
		reattach_at = k_uptime_get();
		radio_off();
	}
	if (radio_on && !atomic_get(&registered)) {
		/* Not registered: stop searching, flight mode (CFUN=4) until the next check-in (D5.4). */
		radio_off();
	} else if (radio_on && !atomic_get(&psm_granted) && !keep_attached) {
		/* No PSM and the car is asleep (or the next check-in is far): flight mode. Never CFUN=0
		 * here: it writes the modem's NVM. */
		radio_off();
	}
	/* Otherwise PSM, or the PDN kept while the car is awake (1NCE No-Harm). */
	if (!radio_on && atomic_get(&session_open)) {
		atomic_set(&session_open, 0);
		return true; /* a registration, and its PDP session, ended since the last count */
	}
	return false;
}

bool modem_psm_granted(void)
{
	return atomic_get(&psm_granted) != 0;
}

bool modem_rrc_connected(void)
{
	return atomic_get(&rrc_connected) != 0;
}

int modem_rsrp_dbm(void)
{
	int idx = 255;

	/* +CESQ: rxlev,ber,rscp,ecno,rsrq,rsrp ; rsrp index 0..97 = -140..-44 dBm, 255 unknown */
	if (nrf_modem_at_scanf("AT+CESQ", "+CESQ: %*d,%*d,%*d,%*d,%*d,%d", &idx) != 1 || idx == 255) {
		return 0;
	}
	return idx - 141;
}

bool modem_temp(int *temp_c)
{
	return nrf_modem_at_scanf("AT%XTEMP?", "%%XTEMP: %d", temp_c) == 1;
}

void modem_info(char *fw, size_t fw_len, char *iccid, size_t iccid_len)
{
	char buf[64];
	char id[24] = {0};
	size_t i;

	fw[0] = '\0';
	iccid[0] = '\0';
	if (nrf_modem_at_cmd(buf, sizeof(buf), "AT+CGMR") == 0) {
		for (i = 0; i + 1 < fw_len && buf[i] != '\0' && buf[i] != '\r' && buf[i] != '\n'; i++) {
			fw[i] = buf[i];
		}
		fw[i] = '\0';
	}
	if (nrf_modem_at_scanf("AT%XICCID", "%%XICCID: %22s", id) == 1) {
		snprintf(iccid, iccid_len, "%s", id);
	}
}

bool modem_network_time(uint32_t *unix_s)
{
	char buf[64];

	if (nrf_modem_at_cmd(buf, sizeof(buf), "AT+CCLK?") != 0) {
		return false;
	}
	return ol_parse_cclk(buf, unix_s);
}

bool modem_data_kb(uint32_t *kb)
{
	unsigned int tx = 0, rx = 0;

	/* %XCONNSTAT: <SMS Tx>,<SMS Rx>,<Data Tx kB>,<Data Rx kB>,<Packet max>,<Packet average> */
	if (nrf_modem_at_scanf("AT%XCONNSTAT?", "%%XCONNSTAT: %*u,%*u,%u,%u", &tx, &rx) != 2) {
		return false;
	}
	*kb = tx + rx;
	return true;
}
