/*
 * Ocean Live device firmware: declarations shared by the Zephyr-side modules.
 * The device logic itself lives in src/logic/ (plain C99, unit tested on a PC).
 */
#ifndef OL_APP_H
#define OL_APP_H

#include <zephyr/kernel.h>

#include "ol_common.h"
#include "ol_http.h"
#include "ol_proto.h"
#include "ol_ring.h"

/* ---------------- store.c: NVS + the reading ring's flash partition ---------------- */

/* NVS record IDs. Never renumber: devices in the field keep these. */
enum {
	OL_NVS_DEVICE_ID = 1,     /* uint8_t[8], written by the factory */
	OL_NVS_CAL = 2,           /* ol_cal_t, written by the factory */
	OL_NVS_SETTINGS = 3,      /* ol_settings_t (applied document) */
	OL_NVS_COUNTERS = 4,      /* struct ol_counters */
	OL_NVS_BUDGET = 5,        /* ol_budget_t */
	OL_NVS_HW = 6,            /* uint32_t hardware revision, factory */
	OL_NVS_APN = 7,           /* uint8_t index of the APN that last registered (modem.c) */
	OL_NVS_DLOG_USED = 8,     /* uint8_t 1: a build with the discovery log wrote CAN frames to the log flash, 0: erased */
	OL_NVS_EVENT_BASE = 0x100, /* + (ern % OL_EVQ_CAP): one event per record */
	OL_NVS_SESSION_BASE = 0x200 /* + (sn % OL_SSQ_CAP) */
};

/* Counters that must survive resets (P2.1, P2.2). */
struct ol_counters {
	uint32_t magic;
	uint32_t seq_reserved;   /* uplink frame counter: numbers below this may have been used */
	uint32_t dseq;           /* last accepted downlink counter */
	uint32_t rn_floor;       /* lowest record number for new readings */
	uint32_t rn_tail;        /* oldest unacked reading */
	uint32_t ern_next;
	uint32_t ern_acked;
	uint32_t ern_ctl_sent;   /* control events delivered while unclaimed (P4.2 step 9) */
	uint32_t sn_next;
	uint32_t sn_acked;
	uint32_t boot;           /* boot counter */
	uint32_t epoch;          /* counter epoch (hello key 9) */
	uint32_t unconfirmed;    /* boots in a row without a verified reply (crash-loop guard) */
	uint32_t last_fw_build;  /* to send hello after a firmware change */
	uint8_t claimed;         /* as last told by the server */
	uint8_t wipe_hello;      /* send hello after a wipe */
	uint8_t dlog_wipe;       /* erase the discovery log at the next CAN power-up */
	uint8_t protect_done;    /* the last upload before self-protect has started (ol_sched_saved_t) */
	uint32_t up_since_boot_ci; /* uptime s, summed over boots, since the last boot check-in started */
	uint32_t revoked_left_s; /* 403: seconds of the 7-day block still to run */
};
#define OL_COUNTERS_MAGIC 0x4F4C4332u /* "OLC2" (layout changed from OLC1; no OLC1 device exists) */

int store_init(void);
int store_read(uint16_t id, void *data, size_t len); /* bytes read, or < 0 */
int store_write(uint16_t id, const void *data, size_t len);
int store_delete(uint16_t id);
const ol_flash_t *store_ring_flash(void);

/* ---------------- measure.c: 12V divider and SAADC ---------------- */

int measure_init(void);
/* Switch the divider on, settle 25 ms, sample (oversampled), switch off. */
int measure_take(int32_t *code);
/* Die temperature from the modem: re-run SAADC calibration after a 10 degC change. */
void measure_note_temp(int temp_c);

/* ---------------- can_domain.c: power, pins, 4 x MCP2518FD (listen only), discovery log ---------------- */

int can_domain_init(struct k_work_q *q); /* all CAN-domain pins disconnected, domain off */
int can_domain_power_on(void);      /* only ever called from the AWAKE path */
void can_domain_power_off(void);
bool can_domain_is_on(void);
uint32_t can_domain_take_activity(void); /* frames + bus errors since the last call */
bool can_domain_take_fault(void);   /* a controller misbehaved since the last call: the domain is off now */
bool can_domain_fault_latched(void); /* ... too often, or in a way that is no glitch: off until reboot */
void can_domain_request_log_wipe(void); /* erase the log flash at the next power-up (release) */
bool can_domain_log_wipe_pending(void);
/* Session summary hooks (provisional, P3.3). */
void can_domain_session_begin(uint32_t sn, uint32_t up, uint32_t unix_now);
void can_domain_session_mv(int32_t mv);
bool can_domain_session_end(uint32_t up, uint32_t unix_now, ol_session_t *out);

#if defined(CONFIG_OL_RESEARCH)
#include "ol_mcp2518fd.h" /* ol_can_frame_t */
/* Research build only (driftwood/docs/light-research.md). Nothing here transmits. */
typedef bool (*can_domain_frame_hook_t)(uint8_t ch, const ol_can_frame_t *f); /* false: don't log it */
typedef void (*can_domain_error_hook_t)(uint8_t ch, uint32_t errors);
void can_domain_set_research_hooks(can_domain_frame_hook_t frame_hook, can_domain_error_hook_t error_hook);
int can_domain_set_rate(uint8_t ch, uint32_t nominal, uint32_t data); /* restarts that channel if on */
/* The log sector written `back` sectors before the current one (0 = current): its 4 KB and sequence. */
int can_domain_log_sector(uint32_t back, uint8_t *buf, size_t cap, uint32_t *seq);
uint32_t can_domain_log_seq(void);
#endif

#if defined(CONFIG_OL_LIGHT_TX)
#include "ol_mcp_drv.h" /* ol_mcp_txf_t, ol_mcp_txstat_t */
/* Owner-only dev TX build (driftwood/docs/light-tx-dev.md): one signed command, CH1-3 only.
 * Never powers the domain on (-ENODEV when it is off); ch 4 / 0 -> -EPERM. */
int can_domain_tx_begin(uint8_t ch, ol_mcp_txstat_t *st);
int can_domain_tx_frame(uint8_t ch, const ol_mcp_txf_t *f, ol_mcp_txstat_t *st);
int can_domain_tx_end(uint8_t ch, ol_mcp_txstat_t *st); /* always after a begin */
#endif

/* ---------------- modem.c: LTE-M (NB-IoT fallback), PSM, 1NCE APN, modem info ---------------- */

int modem_init(struct k_work_q *q);       /* q: the application work queue (all radio control runs there) */
int modem_connect(k_timeout_t timeout);   /* wait for registration (starts it if needed); -ETIMEDOUT = no network */
bool modem_ever_registered(void);         /* registered at least once since boot */
/* After each attempt to reach the server while registered: true = any HTTP answer. Failures in a row mean
 * a dead PDN: modem_idle then detaches, so the next check-in attaches anew (at most once an hour). */
void modem_conn_result(bool ok);
/*
 * After a check-in (or when the car stops being awake): stay in PSM; else, if
 * keep_attached (ol_keep_attached: car awake, next check-in within 2 h), keep
 * the PDN; else flight mode (CFUN=4). Returns true if a registration, and with
 * it a PDP session, ended (1NCE rounds each session's usage up to whole kB).
 */
bool modem_idle(bool keep_attached);
bool modem_psm_granted(void);
bool modem_rrc_connected(void);
int modem_rsrp_dbm(void);                 /* 0 = unknown */
bool modem_temp(int *temp_c);
void modem_info(char *fw, size_t fw_len, char *iccid, size_t iccid_len);
bool modem_network_time(uint32_t *unix_s);
bool modem_data_kb(uint32_t *kb);         /* AT%XCONNSTAT tx + rx kB, if supported */

/* ---------------- transport.c: HTTPS to api.oceanlive.org (P1.5) ---------------- */

int transport_provision_certs(void);      /* modem must be offline */
int transport_open(void);
/* One request/response on the open connection. Returns 0 and *resp, or < 0 on a network error. */
int transport_post(const uint8_t *frame, size_t len, bool last, uint8_t *rx, size_t rx_cap, ol_http_resp_t *resp,
		   size_t *rx_len);
/* Any request on the open connection: head (request line + headers + blank line), then body (may be empty). */
int transport_exchange(const char *head, size_t head_len, const uint8_t *body, size_t body_len, uint8_t *rx,
		       size_t rx_cap, ol_http_resp_t *resp, size_t *rx_len);
void transport_close(void);

/* ---------------- crypto.c: device key in PSA protected storage ---------------- */

int crypto_init(void);
bool crypto_has_key(void);
int crypto_mac(void *ctx, const uint8_t label[6], const uint8_t did[OL_DID_LEN], uint32_t seq, const uint8_t *body,
	       size_t body_len, uint8_t mac[OL_MAC_LEN]);
int crypto_random(void *buf, size_t len);
#if defined(CONFIG_OL_FACTORY_SHELL)
int crypto_import_key(const uint8_t key[32]);
#endif

#endif /* OL_APP_H */
