/* Nova firmware, Light build: the Nova Light board (light/, v0.2 as ordered) running the Nova nRF9151
 * firmware (docs/nrf.md, "Light build").
 *
 * Everything that touches the car or the battery is the Light's own tested code, used unchanged from
 * light/firmware: the 12 V measurement and its divider (measure.c), the car state machine (ol_carsm),
 * the four listen-only CAN channels with their write guard and silent pins (can_domain.c,
 * ol_mcp2518fd, ol_mcp_drv), alerts, the reading ring, the 1NCE modem rules (modem.c), the upload
 * scheduler and data budget (ol_sched) and the watchdog set-up. This file is the Light's main.c with
 * its server protocol (CBOR frames to /device/v1/ingest) replaced by the Nova check-in the Ocean Live
 * app and the Nova screens already use (POST /api/box/checkin, fw/lib/lightci).
 *
 * Updates over LTE (docs/nrf.md): a check-in answer may offer a newer Light build. While the car is
 * awake (its DC-DC charges the 12 V), the Light downloads the signed .nova file 1 KB at a time (the modem's
 * TLS takes at most about 2 KB a message) into its staging area, its first page (the header) last, so a
 * half-done download is never mistaken for an image. Once complete, at the next parked reading with at least 12.2 V, it restarts: the Nova bootloader
 * checks the image and installs it (fw/lib/novaboot nb_stage_install). Two failed tries block that version.
 *
 * What the Light keeps from its design: it never transmits on a car bus, never wakes the car or keeps
 * it awake (the CAN side is powered only while the car is awake), never reconnects in a loop, and
 * stays inside the 1NCE data budget.
 *
 * The one exception is the owner-only DEV TX build (CONFIG_OL_LIGHT_TX, fw/nrf/light_tx.conf,
 * driftwood/docs/light-tx-dev.md) for the owner's own test board: signed commands from /admin can
 * transmit on CAN channels 1-3 (lighttx.c), and a "live session" polls the server every 10-60 s while
 * it runs. Every line of it is under #if defined(CONFIG_OL_LIGHT_TX); the default and customer builds
 * are unchanged and listen-only. */
#include <errno.h>
#include <stdlib.h>
#include <string.h>

#include <app_version.h>
#include <zephyr/device.h>
#include <zephyr/drivers/gpio.h>
#include <zephyr/drivers/hwinfo.h>
#include <zephyr/kernel.h>
#include <zephyr/logging/log.h>
#include <zephyr/storage/flash_map.h>
#include <zephyr/sys/reboot.h>
#include <zephyr/task_wdt/task_wdt.h>
#include <pm_config.h>

#include "app.h"
#include "light_ci.h"
#include "light_main.h"
#if defined(CONFIG_OL_RESEARCH)
#include "research.h"
#endif
#if defined(CONFIG_OL_LIGHT_TX)
#include "lighttx.h"
#endif
#include "ol_adc.h"
#include "ol_alerts.h"
#include "ol_carsm.h"
#include "ol_sched.h"
#include "ol_settings.h"

LOG_MODULE_REGISTER(nova_light, CONFIG_OL_LOG_LEVEL);

#define OL_USER DT_PATH(zephyr_user)
#define POSTS_PER_CHECKIN 4u      /* readings requests on one connection */
#define RRC_WAIT_S 5u             /* re-try a measurement while the radio is connected */
#define RRC_WAIT_MAX 24u          /* ... at most 2 minutes, then measure anyway */
#define CLOCK_STEP_S 5            /* adopt server time when it differs by more than 5 s */
#define CONN_OVERHEAD_BYTES 6500u /* per registered attempt when the modem has no counter (Light design) */
#define PDP_SESSION_ROUND_BYTES 1000u

/* Record IDs in the Light's NVS (store.c). 2 calibration, 5 budget, 6 hardware and 7 APN are the
 * Light's own (app.h); this build's counters use their own ID. */
#define NVS_NOVA_COUNTERS 0x20
#define NOVA_COUNTERS_MAGIC 0x4E4C4331u /* "NLC1" */
#define NVS_NOVA_OTA 0x21
/* The monthly data count. The research build keeps its own (and a much larger budget, below): its
 * megabytes of uploads must not use up the normal firmware's 3 MB month, which would leave that firmware on
 * one check-in a day until the month ends if the board goes back to it. */
#if defined(CONFIG_OL_RESEARCH)
#define NVS_BUDGET_REC 0x23
#define RESEARCH_BUDGET_KB 20000u /* only what the status line reports against; the research build never slows down for it */
#else
#define NVS_BUDGET_REC OL_NVS_BUDGET
#endif
#define NOVA_OTA_MAGIC 0x4E4C4F32u /* "NLO2" (1: another order of the pieces) */
#if defined(CONFIG_OL_LIGHT_TX)
/* A live poll on an attached PDN: a TLS handshake and one request, when the modem has no counter. */
#define LIVE_TLS_BYTES 5000u
/* The check-in answers hold a command of up to 712 bytes each in the dev TX build: off the stack. */
#define CI_REPLY static
#else
#define CI_REPLY
#endif

#define OTA_REQ 1024u             /* bytes per download request: the modem's TLS takes about 2 KB with the headers */
#define OTA_PAGE 4096u            /* a flash page: what is erased, written and remembered as done */
#define OTA_PAGES_PER_CHECKIN 32u
#define OTA_MAX_S 300u            /* ... or as many as fit in this time: measuring waits for the download */
#define OTA_MIN_MV 12200          /* restart to install only with at least this much 12 V, parked */
#define OTA_MAX_TRIES 2u
#define NB_IMG_MAGIC 0x4D49564Eu  /* "NVIM", the first word of a .nova file */

BUILD_ASSERT(OTA_PAGE % OTA_REQ == 0u, "a page is a whole number of requests");
BUILD_ASSERT(CONFIG_OL_MAIN_WDT_S > 3600 + 120, "main watchdog must outlast the longest measure interval");
BUILD_ASSERT(CONFIG_OL_FIRST_CONNECT_TIMEOUT_S + 120 < CONFIG_OL_CHECKIN_WDT_S &&
		     CONFIG_OL_CONNECT_TIMEOUT_S <= CONFIG_OL_FIRST_CONNECT_TIMEOUT_S,
	     "the registration search must end well inside the check-in watchdog");

struct counters {
	uint32_t magic;
	uint32_t rn_floor;         /* lowest record number for new readings */
	uint32_t rn_tail;          /* oldest reading the server hasn't acknowledged */
	uint32_t boot;
	uint32_t unconfirmed;      /* boots in a row without a good reply (crash-loop guard) */
	uint32_t up_since_boot_ci; /* uptime s since the last boot check-in started */
	uint8_t protect_done;      /* the last upload before self-protect has started */
	uint8_t pad[3];
	uint32_t sn_next;          /* CAN session numbers */
};

/* An update offered by the server and how far its download got. */
struct ota {
	uint32_t magic;
	uint32_t id, version, size; /* the release being downloaded (0 = none) */
	uint32_t done;              /* bytes stored: the body (after the first page) first, then the first page */
	uint8_t ready, tries, pad[2];
	uint32_t blocked;           /* a version that failed to install twice: never downloaded again */
};

static struct k_work_q wq;
static K_THREAD_STACK_DEFINE(wq_stack, CONFIG_OL_WQ_STACK_SIZE);
static struct k_work_delayable measure_work, canwatch_work, checkin_work;
#if defined(CONFIG_OL_LIGHT_TX)
static struct k_work_delayable live_work;
#endif

static ol_settings_t settings;
static ol_cal_t cal;
static struct counters ctr;
static ol_budget_t budget;
static ol_carsm_t car;
static ol_alerts_t alerts;
static ol_sched_t sched;
static bool sched_ready;
static uint32_t up_mark;
static ol_ring_t ring;
static bool ring_ok;
static bool clock_ok;
static int64_t clock_off; /* Unix = uptime s + clock_off */
static int rsrp_dbm;
static int32_t last_mv;
static bool can_latched;
static unsigned int rrc_waits;
static int wdt_main = -1;
static uint8_t uid[12];

static ol_rec_t recs[LIGHT_CI_MAX_READINGS];
static uint32_t rns[LIGHT_CI_MAX_READINGS];
static char body[LIGHT_CI_BODY_MAX];
static uint8_t rx[OL_HTTP_RESP_MAX];
static struct ota ota;
static uint8_t dl_rx[OTA_REQ + 2048]; /* one answer: its headers (Cloudflare's: a few hundred bytes) and the piece */
static uint8_t dl_page[OTA_PAGE] __aligned(4);

static const struct gpio_dt_spec sim_det = GPIO_DT_SPEC_GET(OL_USER, sim_det_gpios);

static uint32_t up_s(void)
{
	return (uint32_t)(k_uptime_get() / 1000);
}

/* This firmware's version as the .nova header and the server count it (major << 24 | minor << 16 | patch). */
static uint32_t running_version(void)
{
	return ((uint32_t)APP_VERSION_MAJOR << 24) | ((uint32_t)APP_VERSION_MINOR << 16) | (uint32_t)APP_PATCHLEVEL;
}

static uint32_t unix_now(void)
{
	return clock_ok ? (uint32_t)((int64_t)up_s() + clock_off) : 0u;
}

static void ota_maybe_install(int32_t mv, bool measured);

/* The oldest readings the server hasn't got yet, into recs / rns, with Unix times where those are known. None
 * until the clock is set: this boot's would go without their times, and be acknowledged. The answer sets it. */
static size_t readings(void)
{
	size_t n = ring_ok && clock_ok ? ol_ring_read(&ring, ring.tail_rn, recs, rns, LIGHT_CI_MAX_READINGS) : 0u;

	light_ci_clock(recs, n, (uint8_t)(ctr.boot & 0xFFu), up_s(), clock_off);
	return n;
}

/* ---------------- persistence ---------------- */

static void ctr_save(void)
{
	const uint32_t up = up_s();
	const uint32_t add = up - up_mark;

	if (sched_ready) {
		ol_sched_saved_t sv;

		ol_sched_save(&sched, up, &sv);
		ctr.protect_done = sv.protect_done ? 1u : 0u;
	}
	ctr.up_since_boot_ci = (ctr.up_since_boot_ci > UINT32_MAX - add) ? UINT32_MAX : ctr.up_since_boot_ci + add;
	up_mark = up;
	if (store_write(NVS_NOVA_COUNTERS, &ctr, sizeof(ctr)) != 0) {
		LOG_ERR("counters not saved");
	}
}

/* ---------------- CAN domain (the Light's rules) ---------------- */

static void can_switch_off(void)
{
	ol_session_t s;

	(void)can_domain_session_end(up_s(), unix_now(), &s);
	can_domain_power_off();
}

/* A misbehaving CAN controller: the domain is off until the next wake, after repeated faults until reboot. */
static void can_check_fault(uint32_t up)
{
	uint32_t secs = 0;

	if (can_domain_take_fault()) {
		can_latched = can_domain_fault_latched();
		if (ol_carsm_can_force_off(&car, up, &secs)) {
			can_switch_off();
		}
	}
}

/* While the domain is on: a 12 V check that is not stored and the bus activity, every
 * OL_CAN_WATCH_S. The domain goes off at the first reading below the awake threshold and after
 * 5 min of bus silence. Never switches anything on. */
static void can_watch_fn(struct k_work *w)
{
	ol_carsm_watch_t in;
	int32_t code = 0;
	uint32_t secs = 0;

	ARG_UNUSED(w);
	if (!car.can_on || !can_domain_is_on()) {
		return;
	}
	in.up = up_s();
	in.mv = 0;
	in.measured = false;
	if (!modem_rrc_connected() && ol_carsm_should_measure(&car) && measure_take(&code) == 0) {
		in.mv = ol_adc_to_mv(code, &cal, settings.offset_mv);
		in.measured = true;
	}
	in.can_activity = can_domain_take_activity();
	can_check_fault(in.up);
	if (!car.can_on) {
		return;
	}
	if (ol_carsm_can_watch(&car, &settings, &in, &secs)) {
		can_switch_off();
		return;
	}
	if (in.measured) {
		can_domain_session_mv(in.mv);
	}
	(void)k_work_reschedule_for_queue(&wq, &canwatch_work, K_SECONDS(OL_CAN_WATCH_S));
}

/* ---------------- measurement ---------------- */

static void measure_fn(struct k_work *w)
{
	ol_carsm_in_t in;
	ol_carsm_out_t o;
	ol_alerts_out_t ao;
	ol_rec_t rec;
	uint32_t up, rn = 0, dropped = 0, secs = 0;
	int32_t code = 0, mv = 0;

	ARG_UNUSED(w);
	if (wdt_main >= 0) {
		(void)task_wdt_feed(wdt_main);
	}
	/* Never sample while the radio is connected: TX bursts pull the input down. */
	if (modem_rrc_connected() && rrc_waits < RRC_WAIT_MAX) {
		rrc_waits++;
		(void)k_work_reschedule_for_queue(&wq, &measure_work, K_SECONDS(RRC_WAIT_S));
		return;
	}
	rrc_waits = 0;
	up = up_s();
	can_check_fault(up);

	in.up = up;
	in.measured = ol_carsm_should_measure(&car);
	in.cal_pending = !cal.valid;
	in.can_fitted = IS_ENABLED(CONFIG_OL_VARIANT_CAN) && !can_latched;
	in.can_activity = can_domain_is_on() ? can_domain_take_activity() : 0u;
	if (in.measured) {
		if (measure_take(&code) == 0) {
			mv = ol_adc_to_mv(code, &cal, settings.offset_mv);
			last_mv = mv;
		} else {
			in.measured = false;
		}
	}
	in.mv = mv;
	ol_carsm_step(&car, &settings, &in, &o);

	/* CAN domain: on only when the state machine says the car is awake. */
	if (o.can_on) {
		if (can_domain_power_on() == 0) {
			can_domain_session_begin(ctr.sn_next++, up, unix_now());
			(void)k_work_reschedule_for_queue(&wq, &canwatch_work, K_SECONDS(OL_CAN_WATCH_S));
		} else {
			(void)can_domain_take_fault();
			can_latched = can_domain_fault_latched();
			(void)ol_carsm_can_force_off(&car, up, &secs);
		}
	}
	if (o.can_off) {
		can_switch_off();
	}
	if (can_domain_is_on() && in.measured) {
		can_domain_session_mv(mv);
	}

	/* Store the reading. Time is Unix if the clock is known, else seconds since boot. */
	rec.t = clock_ok ? unix_now() : up;
	rec.mv = in.measured ? (uint16_t)mv : 0u;
	rec.fl = (uint8_t)(o.flags | (clock_ok ? 0u : OL_FL_NOCLOCK));
	rec.boot8 = (uint8_t)(ctr.boot & 0xFFu);
	if (ring_ok) {
		if (ol_ring_append(&ring, &rec, &rn, &dropped) != 0) {
			LOG_ERR("ring append failed");
		}
		if (dropped > 0u) {
			ctr.rn_tail = ring.tail_rn;
			ctr_save();
		}
	}

	ol_alerts_step(&alerts, &settings, up, mv, o.flags, &ao);
	if (ao.upload != 0u) {
		ol_sched_alert(&sched);
	}
	if (o.flush_upload) {
		ol_sched_flush(&sched);
	}
	if (o.protect_upload) {
		ol_sched_protect(&sched);
	}

	ota_maybe_install(mv, in.measured);

	(void)k_work_reschedule_for_queue(&wq, &measure_work, K_SECONDS(o.next_measure_s));
	(void)k_work_reschedule_for_queue(&wq, &checkin_work, K_NO_WAIT);
}

/* ---------------- check-ins ---------------- */

static void sim_check(void)
{
	/* Card detect: the switch is open with a card in. Pull-up only while checking. */
	if (gpio_pin_configure_dt(&sim_det, GPIO_INPUT | GPIO_PULL_UP) != 0) {
		return;
	}
	k_busy_wait(50);
	if (gpio_pin_get_dt(&sim_det) != 1) {
		LOG_WRN("no SIM card");
	}
	(void)gpio_pin_configure_dt(&sim_det, GPIO_DISCONNECTED);
}

static void clock_set(uint32_t server_t)
{
	const int64_t off = (int64_t)server_t - (int64_t)up_s();

	if (!clock_ok || llabs(off - clock_off) > CLOCK_STEP_S) {
		clock_off = off;
		clock_ok = true;
	}
}

static uint8_t open_alerts(void)
{
	uint8_t bits = 0;

	for (int i = 1; i < OL_ALERT_COUNT; i++) {
		if (alerts.open[i]) {
			bits |= (uint8_t)(1u << i);
		}
	}
	return bits;
}

static void budget_count(uint32_t bytes)
{
	ol_budget_add(&budget, unix_now(), bytes, settings.budget_kb);
	(void)store_write(NVS_BUDGET_REC, &budget, sizeof(budget));
}

/* Outside a check-in: flight mode unless PSM holds the radio, or the car is awake with the next
 * check-in within 2 h (1NCE No-Harm: keep the PDN). Never leaves the PDN up while the car sleeps. */
static void radio_release(uint32_t next_checkin_s)
{
	bool keep = ol_keep_attached(car.state, next_checkin_s);

#if defined(CONFIG_OL_LIGHT_TX)
	keep = keep || lighttx_live(); /* dev TX live session: the PDN stays up for the 10-60 s polls */
#endif
	if (modem_idle(keep)) {
		budget_count(PDP_SESSION_ROUND_BYTES);
	}
}

/* ---------------- updates over LTE ---------------- */

static void ota_save(void)
{
	(void)store_write(NVS_NOVA_OTA, &ota, sizeof(ota));
}

static void ota_forget(void)
{
	const uint32_t blocked = ota.blocked;

	memset(&ota, 0, sizeof(ota));
	ota.magic = NOVA_OTA_MAGIC;
	ota.blocked = blocked;
	ota_save();
}

/* Which flash page comes next: the ones after the first page, then the first page (the header). */
static void ota_next(uint32_t *off, uint32_t *len)
{
	const uint32_t first = MIN(OTA_PAGE, ota.size);
	const uint32_t body = ota.size - first;

	if (ota.done < body) {
		*off = first + ota.done;
		*len = MIN(OTA_PAGE, body - ota.done);
	} else {
		*off = 0;
		*len = first;
	}
}

static bool ota_wanted(const struct light_ci_reply *r)
{
	return r->has_update && r->update_version > running_version() && r->update_version != ota.blocked &&
	       r->update_size > 0x200u && r->update_size <= PM_NOVA_STAGING_SIZE;
}

/* One flash page of the update into dl_page, in requests small enough for the modem's TLS. Counts the bytes
 * moved. False: stop here, the page is asked for again next time. */
static bool ota_fetch(uint32_t off, uint32_t len, bool last, int wdt_ci, uint32_t *bytes)
{
	char head[256];

	for (uint32_t got = 0; got < len;) {
		const uint32_t want = MIN(OTA_REQ, len - got);
		const bool end = last && got + want == len;
		size_t hl, rx_len = 0;
		ol_http_resp_t resp;
		int rc = -ENOMEM;

		hl = light_ci_get_head(head, sizeof(head), CONFIG_OL_API_HOST, ota.id, off + got, want, APP_VERSION_STRING,
				       end);
		if (hl > 0u) {
			rc = transport_exchange(head, hl, NULL, 0, dl_rx, sizeof(dl_rx), &resp, &rx_len);
		}
		*bytes += hl + rx_len;
		if (rc != 0) {
			LOG_WRN("update download: %d", rc);
			return false;
		}
		if (wdt_ci >= 0) {
			(void)task_wdt_feed(wdt_ci);
		}
		if (resp.status != 206 || resp.body_len != want) {
			LOG_WRN("update download: HTTP %d, %u bytes", resp.status, (unsigned)resp.body_len);
			return false;
		}
		memcpy(&dl_page[got], resp.body, want);
		got += want;
		if (resp.conn_close && got < len) {
			return false;
		}
	}
	return true;
}

/* Some of the offered update, on a connection of its own. Returns the bytes moved. */
static uint32_t ota_download(const struct light_ci_reply *r, int wdt_ci)
{
	const struct flash_area *fa;
	const uint32_t start = up_s();
	uint32_t bytes = 0;

	if (flash_area_open(PM_NOVA_STAGING_ID, &fa) != 0) {
		return 0;
	}
	if (ota.id != r->update_id || ota.version != r->update_version || ota.size != r->update_size) {
		/* a new offer: start over, and make sure no old header is left in the first page */
		ota_forget();
		ota.id = r->update_id;
		ota.version = r->update_version;
		ota.size = r->update_size;
		if (flash_area_erase(fa, 0, OTA_PAGE) != 0) {
			flash_area_close(fa);
			return 0;
		}
		ota_save();
		LOG_INF("update %u offered (%u bytes)", ota.version, ota.size);
	}
	if (ota.ready || transport_open() != 0) {
		flash_area_close(fa);
		return 0;
	}
	for (uint32_t k = 0; k < OTA_PAGES_PER_CHECKIN && ota.done < ota.size; k++) {
		uint32_t off, len, wlen;
		const bool last = k + 1u == OTA_PAGES_PER_CHECKIN || up_s() - start >= OTA_MAX_S;

		ota_next(&off, &len);
		if (!ota_fetch(off, len, last, wdt_ci, &bytes)) {
			break;
		}
		/* internal flash: whole words (pad the last page with 0xFF) */
		wlen = ROUND_UP(len, 4u);
		memset(&dl_page[len], 0xFF, wlen - len);
		if (flash_area_erase(fa, off, OTA_PAGE) != 0 || flash_area_write(fa, off, dl_page, wlen) != 0) {
			LOG_ERR("staging write failed");
			break;
		}
		ota.done += len;
		ota_save();
		if (last) {
			break;
		}
	}
	transport_close();
	if (ota.done >= ota.size) {
		ota.ready = 1;
		ota_save();
		LOG_INF("update %u downloaded: installs at the next parked reading", ota.version);
	}
	flash_area_close(fa);
	return bytes;
}

/* Parked, enough 12 V, a complete download: restart into the bootloader, which installs it. */
static void ota_maybe_install(int32_t mv, bool measured)
{
	const struct flash_area *fa;
	uint32_t magic = 0;

	if (!ota.ready || car.state != OL_CAR_PARKED || !measured || mv < OTA_MIN_MV) {
		return;
	}
	if (flash_area_open(PM_NOVA_STAGING_ID, &fa) == 0) {
		(void)flash_area_read(fa, 0, &magic, sizeof(magic));
		flash_area_close(fa);
	}
	ota.tries++;
	if (magic != NB_IMG_MAGIC || ota.tries > OTA_MAX_TRIES) {
		/* the staged copy is gone (the bootloader refused it) or keeps failing */
		LOG_WRN("update %u not installable: blocked", ota.version);
		ota.blocked = ota.version;
		ota_forget();
		return;
	}
	ota_save();
	LOG_INF("restarting to install update %u", ota.version);
	k_msleep(100); /* let the log out */
	sys_reboot(SYS_REBOOT_COLD);
}

static ol_net_result_t map_status(int code)
{
	switch (code) {
	case 200:
		return OL_NET_OK;
	case 429:
		return OL_NET_RATE_LIMITED;
	default:
		return OL_NET_FAIL; /* 4xx, 5xx: one retry, then the next slot (never a loop) */
	}
}

static ol_net_result_t do_checkin(bool keep_attached, uint32_t *retry_after)
{
	ol_net_result_t res = OL_NET_FAIL;
	uint32_t kb0 = 0, kb1 = 0, bytes = 0;
	bool kb_ok = false;
	int wdt_ci, rc, t;
	CI_REPLY struct light_ci_reply offer;
	CI_REPLY struct light_ci_reply last_reply;

	memset(&offer, 0, sizeof(offer));
	memset(&last_reply, 0, sizeof(last_reply));
	*retry_after = 0;
	wdt_ci = task_wdt_add(CONFIG_OL_CHECKIN_WDT_S * 1000u, NULL, NULL);
	sim_check();
	/* Until the first registration since boot the modem may need a full band scan. */
	rc = modem_connect(K_SECONDS(modem_ever_registered() ? CONFIG_OL_CONNECT_TIMEOUT_S
							       : CONFIG_OL_FIRST_CONNECT_TIMEOUT_S));
	if (wdt_ci >= 0) {
		(void)task_wdt_feed(wdt_ci);
	}
	if (rc != 0) {
		LOG_WRN("no network: %d", rc);
		res = OL_NET_NO_NETWORK;
		goto out;
	}
	if (!clock_ok) {
		uint32_t nt;

		if (modem_network_time(&nt)) {
			clock_set(nt);
		}
	}
	rsrp_dbm = modem_rsrp_dbm();
	if (modem_temp(&t)) {
		measure_note_temp(t);
	}
	kb_ok = modem_data_kb(&kb0);
	bytes += CONN_OVERHEAD_BYTES;
	rc = transport_open();
	if (rc != 0) {
		modem_conn_result(false);
		LOG_WRN("HTTPS connection: %d", rc);
		res = OL_NET_CONN_FAIL;
		goto out;
	}
	for (uint32_t post = 0; post < POSTS_PER_CHECKIN; post++) {
		struct light_ci_status s = {
			.fw = running_version(),
			.v12_mv = last_mv,
			.awake = car.state == OL_CAR_AWAKE,
			.state = (uint8_t)car.state,
			.rsrp_dbm = rsrp_dbm,
			.budget_kb = ol_budget_kb(&budget),
			.alerts = open_alerts(),
		};
		size_t n = readings();
		size_t len, rx_len = 0;
		ol_http_resp_t resp;
		CI_REPLY struct light_ci_reply reply;
		const uint32_t tail0 = ring.tail_rn;
		const bool had_clock = clock_ok;
		const bool last = post + 1u == POSTS_PER_CHECKIN || ol_ring_pending(&ring) <= n;

		memcpy(s.uid, uid, sizeof(uid));
		len = light_ci_build(body, sizeof(body), &s, recs, rns, n);
		if (len == 0u) {
			res = OL_NET_FAIL;
			break;
		}
#if defined(CONFIG_OL_LIGHT_TX)
		{
			const size_t tl = lighttx_append(body, sizeof(body), len);

			len = tl > 0u ? tl : len; /* doesn't fit: this request goes without the TX results */
		}
#endif
		if (wdt_ci >= 0) {
			(void)task_wdt_feed(wdt_ci);
		}
		rc = transport_post((const uint8_t *)body, len, last, rx, sizeof(rx), &resp, &rx_len);
		bytes += (uint32_t)(len + rx_len);
		modem_conn_result(rc == 0);
		if (rc != 0) {
			LOG_WRN("post: %d", rc);
			res = OL_NET_FAIL;
			break;
		}
		res = map_status(resp.status);
		if (resp.status == 429 && resp.has_retry_after) {
			*retry_after = resp.retry_after;
		}
		if (res != OL_NET_OK) {
			break;
		}
		if (!light_ci_parse((const char *)resp.body, resp.body_len, &reply)) {
			LOG_WRN("HTTP 200 without a check-in answer");
			res = OL_NET_FAIL;
			break;
		}
		if (reply.has_time) {
			clock_set(reply.time);
		}
		if (reply.has_update) {
			offer = reply;
		}
		last_reply = reply;
#if defined(CONFIG_OL_LIGHT_TX)
		lighttx_on_reply(&reply);
#endif
		/* Free only what the server says it stored, and only from this request. */
		if (n > 0u && reply.has_ack && reply.ack >= rns[0] && reply.ack <= rns[n - 1u] &&
		    ol_ring_ack(&ring, reply.ack)) {
			ctr.rn_tail = ring.tail_rn;
		}
		ctr.unconfirmed = 0;
		if (last || resp.conn_close || (ring.tail_rn == tail0 && (had_clock || !clock_ok))) {
			break; /* nothing acknowledged: the same readings again would change nothing */
		}
	}
	transport_close();
#if defined(CONFIG_OL_LIGHT_TX)
	lighttx_after_post(); /* a command runs in its own work item, after this check-in */
#endif
	/* an update: only while the car is awake (its DC-DC, not the 12 V battery, pays) and within budget.
	 * The owner-only dev TX build takes its (dev channel) updates even with the month used up: its live
	 * sessions can use up a normal month, and the owner's bug fixes must still arrive over LTE. */
	if (res == OL_NET_OK && ota_wanted(&offer) && car.state == OL_CAR_AWAKE &&
	    (IS_ENABLED(CONFIG_OL_LIGHT_TX) ||
	     ol_budget_state(&budget, unix_now(), settings.budget_kb) != OL_BUDGET_EXHAUSTED)) {
		bytes += ota_download(&offer, wdt_ci);
	}
#if defined(CONFIG_OL_RESEARCH)
	if (res == OL_NET_OK) {
		research_apply(&last_reply, unix_now());
		if (car.state == OL_CAR_AWAKE) {
			bytes += research_upload(wdt_ci, uid);
		}
	}
#endif
out:
	if (modem_data_kb(&kb1) && kb_ok && kb1 >= kb0) {
		bytes = (kb1 - kb0) * 1000u; /* the modem's own count, when it has one */
	}
#if defined(CONFIG_OL_LIGHT_TX)
	/* a live session this check-in's answer just started: keep the PDN for its polls */
	keep_attached = keep_attached || lighttx_live();
#endif
	if (modem_idle(keep_attached)) {
		bytes += PDP_SESSION_ROUND_BYTES; /* the PDP session ended: 1NCE rounds it up */
	}
	if (bytes > 0u) {
		budget_count(bytes);
	}
	if (wdt_ci >= 0) {
		(void)task_wdt_delete(wdt_ci);
	}
	LOG_INF("check-in: result %d, %u bytes", res, bytes);
	return res;
}

#if defined(CONFIG_OL_LIGHT_TX)
/* ---------------- dev TX live session (lighttx.c) ----------------
 * While /admin keeps a live session open, one check-in POST every lighttx_poll_s() (10-60 s) on the
 * attached PDN: the same body, answer handling and command execution as a check-in, no update
 * download. The scheduled check-ins (with updates) go on as before. The bytes go into the normal
 * data budget (which does not slow the board down during a session) and into the live count. */

static void live_schedule(void)
{
	if (lighttx_live()) {
		(void)k_work_reschedule_for_queue(&wq, &live_work, K_SECONDS(lighttx_poll_s()));
	} else {
		(void)k_work_cancel_delayable(&live_work);
	}
}

static void live_fn(struct k_work *w)
{
	uint32_t kb0 = 0, kb1 = 0, bytes = 0;
	bool kb_ok = false;
	int wdt_ci, rc;
	CI_REPLY struct light_ci_reply reply;

	ARG_UNUSED(w);
	if (!lighttx_live()) {
		/* over: the normal schedule applies its own radio rules (no forced detach here) */
		(void)k_work_reschedule_for_queue(&wq, &checkin_work, K_NO_WAIT);
		return;
	}
	wdt_ci = task_wdt_add(CONFIG_OL_CHECKIN_WDT_S * 1000u, NULL, NULL);
	rc = modem_connect(K_SECONDS(CONFIG_OL_CONNECT_TIMEOUT_S));
	if (rc != 0) {
		LOG_WRN("live poll: no network: %d", rc);
		goto out;
	}
	kb_ok = modem_data_kb(&kb0);
	bytes += LIVE_TLS_BYTES;
	if (transport_open() != 0) {
		modem_conn_result(false);
		goto out;
	}
	{
		struct light_ci_status s = {
			.fw = running_version(),
			.v12_mv = last_mv,
			.awake = car.state == OL_CAR_AWAKE,
			.state = (uint8_t)car.state,
			.rsrp_dbm = rsrp_dbm,
			.budget_kb = ol_budget_kb(&budget),
			.alerts = open_alerts(),
		};
		size_t n = readings();
		size_t len, tl, rx_len = 0;
		ol_http_resp_t resp;

		memcpy(s.uid, uid, sizeof(uid));
		len = light_ci_build(body, sizeof(body), &s, recs, rns, n);
		tl = len > 0u ? lighttx_append(body, sizeof(body), len) : 0u;
		len = tl > 0u ? tl : len;
		rc = len > 0u ? transport_post((const uint8_t *)body, len, true, rx, sizeof(rx), &resp, &rx_len) : -EINVAL;
		bytes += (uint32_t)(len + rx_len);
		if (len > 0u) {
			modem_conn_result(rc == 0);
		}
		if (rc == 0 && resp.status == 200 && light_ci_parse((const char *)resp.body, resp.body_len, &reply)) {
			if (reply.has_time) {
				clock_set(reply.time);
			}
			lighttx_on_reply(&reply);
			if (n > 0u && reply.has_ack && reply.ack >= rns[0] && reply.ack <= rns[n - 1u] &&
			    ol_ring_ack(&ring, reply.ack)) {
				ctr.rn_tail = ring.tail_rn;
			}
			ctr.unconfirmed = 0;
		} else {
			LOG_WRN("live poll: %d, HTTP %d", rc, rc == 0 ? resp.status : 0);
		}
	}
	transport_close();
	lighttx_after_post();
out:
	if (modem_data_kb(&kb1) && kb_ok && kb1 >= kb0) {
		bytes = (kb1 - kb0) * 1000u;
	}
	if (modem_idle(true)) {
		bytes += PDP_SESSION_ROUND_BYTES;
	}
	budget_count(bytes);
	lighttx_count_live(bytes);
	if (wdt_ci >= 0) {
		(void)task_wdt_delete(wdt_ci);
	}
	LOG_INF("live poll: %u bytes", bytes);
	live_schedule();
	if (!lighttx_live()) {
		/* session over: back to the normal schedule (and its radio rules) */
		(void)k_work_reschedule_for_queue(&wq, &checkin_work, K_NO_WAIT);
	}
}
#endif

static void checkin_fn(struct k_work *w)
{
	ol_sched_in_t in;
	uint8_t why = 0;
	uint32_t wait = 0, retry_after = 0, secs = 0;
	ol_net_result_t res;
	bool boot_now, paused;

	ARG_UNUSED(w);
	in.now_up = up_s();
	in.car = car.state;
	in.upload_asleep_s = settings.upload_asleep_s;
	in.upload_awake_s = settings.upload_awake_s;
	in.budget = ol_budget_state(&budget, unix_now(), settings.budget_kb);
#if defined(CONFIG_OL_RESEARCH)
	/* The research build does not pace itself: the owner chose to spend the SIM's data on captures. The
	 * bytes are still counted (in its own record) and reported at check-ins. */
	in.budget = OL_BUDGET_NORMAL;
#endif
#if defined(CONFIG_OL_LIGHT_TX)
	if (lighttx_live()) {
		in.budget = OL_BUDGET_NORMAL; /* a live session is not slowed down; its bytes are still counted */
	}
#endif
	if (!ol_sched_poll(&sched, &in, &why, &wait)) {
		radio_release(wait);
		if (wait != UINT32_MAX) {
			(void)k_work_reschedule_for_queue(&wq, &checkin_work, K_SECONDS(wait));
		}
		return;
	}
	boot_now = sched.boot_pending;
	ol_sched_begin(&sched, &in, why);
	if (boot_now) {
		ctr.up_since_boot_ci = 0;
		up_mark = up_s();
	}
	/* The check-in holds the work queue, so nothing could watch the CAN domain: off meanwhile. The
	 * research build keeps it on (listen-only): its uploads read the log flash, on the CAN side. */
	paused = (IS_ENABLED(CONFIG_OL_RESEARCH) || IS_ENABLED(CONFIG_OL_LIGHT_TX)) ? false
										      : ol_carsm_can_pause(&car, up_s(), &secs);
	if (paused) {
		can_switch_off();
	}
	ctr_save(); /* "last protect upload started" is stored before the radio goes on */
#if defined(CONFIG_OL_LIGHT_TX)
	res = do_checkin(ol_keep_attached(car.state, ol_sched_slot_interval(&sched, &in)) || lighttx_live(),
			 &retry_after);
	live_schedule();
#else
	res = do_checkin(ol_keep_attached(car.state, ol_sched_slot_interval(&sched, &in)), &retry_after);
#endif
	in.now_up = up_s();
	ol_sched_done(&sched, &in, res, retry_after);
	ctr_save();
	if (paused && k_ticks_to_ms_floor64(k_work_delayable_remaining_get(&measure_work)) >
			      (uint64_t)OL_CAN_WATCH_S * 1000u) {
		/* Measure now: powers CAN again if the car is still awake. */
		(void)k_work_reschedule_for_queue(&wq, &measure_work, K_NO_WAIT);
	}
	(void)k_work_reschedule_for_queue(&wq, &checkin_work, K_SECONDS(1));
}

/* ---------------- factory (light_factory.c) ---------------- */

int light_store_cal(const ol_cal_t *c)
{
	int rc = store_write(OL_NVS_CAL, c, sizeof(*c));

	if (rc == 0) {
		cal = *c;
	}
	return rc;
}

const ol_cal_t *light_cal(void)
{
	return &cal;
}

const uint8_t *light_uid(void)
{
	return uid;
}

#if defined(CONFIG_OL_LIGHT_TX)
/* Dev TX: commands only while the car is awake and the CAN domain is already on. */
static bool tx_can_ready(void)
{
	return car.state == OL_CAR_AWAKE && car.can_on && can_domain_is_on() && !can_latched;
}

/* For a command's expiry: the network's time, never the server's (the server relays the commands, so its
 * clock must not decide that an old one is still good). 0 = unknown: the command is refused. */
static uint32_t tx_unix_now(void)
{
	uint32_t t = 0;

	return modem_network_time(&t) ? t : 0u;
}
#endif

/* ---------------- boot ---------------- */

static void load_state(void)
{
	if (store_read(NVS_NOVA_COUNTERS, &ctr, sizeof(ctr)) != (int)sizeof(ctr) || ctr.magic != NOVA_COUNTERS_MAGIC) {
		memset(&ctr, 0, sizeof(ctr));
		ctr.magic = NOVA_COUNTERS_MAGIC;
		ctr.rn_floor = 1;
		ctr.rn_tail = 1;
		ctr.sn_next = 1;
	}
	ctr.boot++;
	ctr.unconfirmed++;
	ol_settings_defaults(&settings);
#if defined(CONFIG_OL_RESEARCH)
	settings.upload_awake_s = 300; /* research: check in (and upload) every 5 minutes while the car is awake */
	settings.budget_kb = RESEARCH_BUDGET_KB;
#endif
	if (store_read(OL_NVS_CAL, &cal, sizeof(cal)) != (int)sizeof(cal)) {
		memset(&cal, 0, sizeof(cal)); /* calibration pending: absolute 12 V alerts off */
	}
	if (store_read(NVS_BUDGET_REC, &budget, sizeof(budget)) != (int)sizeof(budget)) {
		ol_budget_init(&budget);
	}
	if (store_read(NVS_NOVA_OTA, &ota, sizeof(ota)) != (int)sizeof(ota) || ota.magic != NOVA_OTA_MAGIC) {
		memset(&ota, 0, sizeof(ota));
		ota.magic = NOVA_OTA_MAGIC;
	}
	if (ota.version != 0u && running_version() >= ota.version) {
		LOG_INF("update %u installed", ota.version);
		ota_forget();
	}
	if (store_ring_flash() != NULL) {
		ring_ok = ol_ring_mount(&ring, store_ring_flash(), ctr.rn_floor, ctr.rn_tail) == 0;
		if (ring_ok) {
			ctr.rn_tail = ring.tail_rn;
		}
	}
	ctr_save();
}

int main(void)
{
	const struct device *wdt = DEVICE_DT_GET(DT_ALIAS(ol_wdt));
	int rc;

	LOG_INF("Nova firmware %s, Light build", APP_VERSION_STRING);
	memset(uid, 0, sizeof(uid));
	(void)hwinfo_get_device_id(uid, sizeof(uid)); /* FICR DEVICEID, the same ID as SuperNova uses */

	k_work_queue_init(&wq);
	k_work_queue_start(&wq, wq_stack, K_THREAD_STACK_SIZEOF(wq_stack), CONFIG_OL_WQ_PRIORITY, NULL);
	k_work_init_delayable(&measure_work, measure_fn);
	k_work_init_delayable(&canwatch_work, can_watch_fn);
	k_work_init_delayable(&checkin_work, checkin_fn);
#if defined(CONFIG_OL_LIGHT_TX)
	k_work_init_delayable(&live_work, live_fn);
#endif

	/* Hardware first: CAN domain off with every pin disconnected, divider off. */
	rc = can_domain_init(&wq);
	if (rc != 0) {
		LOG_ERR("CAN domain init: %d", rc);
	}
	rc = measure_init();
	if (rc != 0) {
		LOG_ERR("measure init: %d", rc);
	}
	rc = store_init();
	if (rc != 0) {
		LOG_ERR("storage: %d", rc);
	}
	load_state();
#if defined(CONFIG_OL_RESEARCH)
	research_init(&wq);
#endif
#if defined(CONFIG_OL_LIGHT_TX)
	lighttx_init(&wq, uid, tx_can_ready, tx_unix_now);
#endif

	if (device_is_ready(wdt) && task_wdt_init(wdt) == 0) {
		wdt_main = task_wdt_add(CONFIG_OL_MAIN_WDT_S * 1000u, NULL, NULL);
	} else {
		LOG_ERR("watchdog not available");
	}

	ol_carsm_init(&car);
	ol_alerts_init(&alerts);
	{
		const ol_sched_saved_t sv = {
			.unconfirmed = ctr.unconfirmed,
			.up_since_boot_ci = ctr.up_since_boot_ci,
			.protect_done = ctr.protect_done != 0u,
			.revoked_left_s = 0,
		};

		ol_sched_init(&sched, up_s(), &sv);
		sched_ready = true;
	}
	if (!cal.valid) {
		LOG_WRN("no factory calibration: absolute 12V alerts are off");
	}
	rc = modem_init(&wq);
	if (rc != 0) {
		LOG_ERR("modem init: %d", rc);
	}
	(void)k_work_reschedule_for_queue(&wq, &measure_work, K_NO_WAIT);
	return 0;
}
