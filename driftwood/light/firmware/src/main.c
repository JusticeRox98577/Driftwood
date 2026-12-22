/*
 * Ocean Live device firmware, nRF9151 (nRF Connect SDK / Zephyr).
 *
 * One work queue runs everything, so the 12V measurement, the CAN domain and
 * the check-ins never overlap:
 *
 *   measure_work  every measure interval (D2.2): 12V reading -> car state
 *                 machine -> ring buffer -> alerts -> CAN domain on/off ->
 *                 upload requests. Feeds the main watchdog channel.
 *   canwatch_work every 60 s while the CAN domain is on: a 12V check that is
 *                 not stored, and the bus activity. Switches the domain off
 *                 at the first reading below the awake threshold, whatever
 *                 the owner's measure interval (design 7.5, 10).
 *   checkin_work  asks the upload scheduler whether a check-in is due and runs
 *                 it: CAN domain off for its length (nothing could watch it),
 *                 connect, up to 4 MAC'd frames over one TLS connection,
 *                 apply each verified reply, back to PSM.
 *
 * Decisions (state machine, alerts, scheduling, batching, settings, frames)
 * are made by the pure C99 code in src/logic/, which is unit tested on a PC.
 * This file only connects it to the hardware and storage.
 *
 * Nothing in this firmware transmits on CAN (see can_domain.c).
 */
#include <errno.h>
#include <string.h>

#include <app_version.h>
#include <zephyr/device.h>
#include <zephyr/drivers/gpio.h>
#include <zephyr/drivers/hwinfo.h>
#include <zephyr/kernel.h>
#include <zephyr/logging/log.h>
#include <zephyr/task_wdt/task_wdt.h>

#include "app.h"
#include "ol_adc.h"
#include "ol_alerts.h"
#include "ol_batch.h"
#include "ol_carsm.h"
#include "ol_sched.h"
#include "ol_settings.h"

LOG_MODULE_REGISTER(ol_main, CONFIG_OL_LOG_LEVEL);

#define OL_USER DT_PATH(zephyr_user)
#define OL_EVQ_CAP 64u
#define OL_SSQ_CAP 8u
#define OL_FRAME_READINGS 1000u   /* readings read from flash per frame (RAM bound) */
#define OL_MAX_FRAMES_PER_CHECKIN 4u
#define OL_SEQ_RESERVE 16u        /* frame counters reserved per flash write */
#define OL_RRC_WAIT_S 5u          /* re-try a measurement while the radio is connected */
#define OL_RRC_WAIT_MAX 24u       /* ... at most 2 minutes, then measure anyway */
#define OL_CLOCK_STEP_S 5         /* adopt server time when it differs by more than 5 s */
#define OL_CLOCK_EVENT_S 60       /* log event 11 for corrections above 60 s */
/* Bytes per HTTPS check-in that are not our frames (DNS, TCP, TLS, HTTP headers), used only
 * when the modem's AT%XCONNSTAT counter is not available. Full-handshake figure from
 * protocol 1.2, so the governor errs on the side of saving data. Counted for every attempt
 * that got past registration, including one whose connection then failed (a failed TLS
 * handshake costs about as much). UNVERIFIED (test 8). */
#define OL_CONN_OVERHEAD_BYTES 6500u
/* 1NCE Platform 2.0 counts each PDP session's usage rounded to whole kB when the session ends (its
 * examples round up: 100 B in one session = 1 kB). A session ends whenever the radio leaves a
 * registration (flight mode when PSM is refused): counted as a full 1 kB, so the governor errs on
 * the side of saving data. With PSM the session stays up across uploads and this rarely applies. */
#define OL_PDP_SESSION_ROUND_BYTES 1000u

BUILD_ASSERT(CONFIG_OL_MAIN_WDT_S > 3600 + 120, "main watchdog must outlast the longest measure interval");
BUILD_ASSERT(CONFIG_OL_FIRST_CONNECT_TIMEOUT_S + 120 < CONFIG_OL_CHECKIN_WDT_S &&
		     CONFIG_OL_CONNECT_TIMEOUT_S <= CONFIG_OL_FIRST_CONNECT_TIMEOUT_S,
	     "the registration search must end well inside the check-in watchdog");

/* ---------------- state ---------------- */

struct ol_evrec {
	uint32_t ern;
	uint32_t t_unix; /* 0 = clock not set when logged */
	uint32_t up;
	uint8_t boot8;
	uint8_t type;
	uint8_t nv;
	uint8_t pad;
	int32_t v1;
	int32_t v2;
};

static struct k_work_q ol_wq;
static K_THREAD_STACK_DEFINE(ol_wq_stack, CONFIG_OL_WQ_STACK_SIZE);
static struct k_work_delayable measure_work;
static struct k_work_delayable canwatch_work;
static struct k_work_delayable checkin_work;

static ol_settings_t settings;
static ol_cal_t cal;
static uint8_t did[OL_DID_LEN];
static bool have_did;
static uint32_t hw_rev;
static struct ol_counters ctr;
static ol_budget_t budget;
static ol_carsm_t car;
static ol_alerts_t alerts;
static ol_sched_t sched;
static bool sched_ready;  /* sched holds the persisted state (ctr_save may copy it back) */
static uint32_t up_mark;  /* uptime already added to ctr.up_since_boot_ci */
static ol_badreq_t badreq; /* 400 / 413 handling: frame size and probe mode (P4.1) */
static ol_ring_t ring;
static bool ring_ok;
static uint32_t seq_next;
static bool clock_ok;
static int64_t clock_off; /* Unix = uptime s + clock_off */
static bool hello_due;
static uint32_t reset_reason;
static int rsrp_dbm;
static int temp_c;
static bool sim_known;
static bool sim_present;
static bool can_latched;
static unsigned int rrc_waits;
static int wdt_main = -1;

static struct ol_evrec evq[OL_EVQ_CAP];
static ol_session_t ssq[OL_SSQ_CAP];

/* Frame building buffers (static: too big for a stack). */
static ol_rec_t f_recs[OL_FRAME_READINGS];
static uint32_t f_rns[OL_FRAME_READINGS];
static ol_rd_t f_rd[OL_FRAME_READINGS];
static ol_seg_t f_seg[OL_MAX_SEGMENTS];
static ol_event_t f_ev[OL_EVQ_CAP];
static ol_session_t f_ss[OL_SSQ_CAP];
static uint8_t f_buf[OL_FRAME_MAX + 64];
static uint8_t f_rx[OL_HTTP_RESP_MAX];

static const struct gpio_dt_spec sim_det = GPIO_DT_SPEC_GET(OL_USER, sim_det_gpios);

/* ---------------- time ---------------- */

static uint32_t up_s(void)
{
	return (uint32_t)(k_uptime_get() / 1000);
}

static uint32_t unix_now(void)
{
	return clock_ok ? (uint32_t)((int64_t)up_s() + clock_off) : 0u;
}

static uint8_t boot8(void)
{
	return (uint8_t)(ctr.boot & 0xFFu);
}

/* ---------------- persistence ---------------- */

static void ctr_save(void)
{
	const uint32_t up = up_s();
	const uint32_t add = up - up_mark;

	/* The scheduler state that must survive a reset (protect upload started,
	 * 403 block), and the uptime since the last boot check-in (crash-loop guard). */
	if (sched_ready) {
		ol_sched_saved_t sv;

		ol_sched_save(&sched, up, &sv);
		ctr.protect_done = sv.protect_done ? 1u : 0u;
		ctr.revoked_left_s = sv.revoked_left_s;
	}
	ctr.up_since_boot_ci = (ctr.up_since_boot_ci > UINT32_MAX - add) ? UINT32_MAX : ctr.up_since_boot_ci + add;
	up_mark = up;
	if (store_write(OL_NVS_COUNTERS, &ctr, sizeof(ctr)) != 0) {
		LOG_ERR("counters not saved");
	}
}

static void settings_save(void)
{
	(void)store_write(OL_NVS_SETTINGS, &settings, sizeof(settings));
}

/* A frame counter: strictly increasing, reserved in flash before it is used (P2.2). */
static int seq_alloc(uint32_t *seq)
{
	if (seq_next >= ctr.seq_reserved) {
		struct ol_counters next = ctr;

		next.seq_reserved = seq_next + OL_SEQ_RESERVE;
		if (store_write(OL_NVS_COUNTERS, &next, sizeof(next)) != 0) {
			return -EIO; /* never send a counter that is not safely stored: ctr keeps the old limit */
		}
		ctr = next;
	}
	*seq = seq_next++;
	return 0;
}

/* ---------------- events (P3.3) ---------------- */

static void ev_log(uint8_t type, uint8_t nv, int32_t v1, int32_t v2)
{
	struct ol_evrec e = {
		.ern = ctr.ern_next++,
		.t_unix = unix_now(),
		.up = up_s(),
		.boot8 = boot8(),
		.type = type,
		.nv = nv,
		.v1 = v1,
		.v2 = v2,
	};

	evq[e.ern % OL_EVQ_CAP] = e; /* if 64 events are unacked, the oldest is replaced */
	(void)store_write((uint16_t)(OL_NVS_EVENT_BASE + e.ern % OL_EVQ_CAP), &e, sizeof(e));
	ctr_save();
	LOG_INF("event %u type %u v1 %d v2 %d", e.ern, type, v1, v2);
}

static uint32_t ev_time(const struct ol_evrec *e)
{
	if (e->t_unix != 0u) {
		return e->t_unix;
	}
	if (clock_ok && e->boot8 == boot8()) {
		return (uint32_t)((int64_t)e->up + clock_off);
	}
	return 0; /* clock never set in that boot */
}

static bool ev_is_control(uint8_t type)
{
	/* Counted by the server even for unclaimed devices (P4.2 step 9). */
	return type == OL_EV_SETTINGS_APPLIED || type == OL_EV_TRIM_APPLIED || type == OL_EV_WIPED;
}

/* Collect pending events, oldest first. Unclaimed: only control events not yet delivered. */
static size_t ev_collect(ol_event_t *out, size_t cap, bool claimed)
{
	uint32_t from = (claimed ? ctr.ern_acked : MAX(ctr.ern_acked, ctr.ern_ctl_sent)) + 1u;
	uint32_t ern;
	size_t n = 0;

	for (ern = from; ern < ctr.ern_next && n < cap; ern++) {
		const struct ol_evrec *e = &evq[ern % OL_EVQ_CAP];

		if (e->ern != ern || (!claimed && !ev_is_control(e->type))) {
			continue;
		}
		out[n].ern = e->ern;
		out[n].t = ev_time(e);
		out[n].type = e->type;
		out[n].nv = e->nv;
		out[n].v1 = e->v1;
		out[n].v2 = e->v2;
		n++;
	}
	return n;
}

static void ev_load(void)
{
	uint32_t i;

	for (i = 0; i < OL_EVQ_CAP; i++) {
		struct ol_evrec e;

		if (store_read((uint16_t)(OL_NVS_EVENT_BASE + i), &e, sizeof(e)) == (int)sizeof(e) && e.ern != 0u &&
		    e.ern % OL_EVQ_CAP == i && e.ern < ctr.ern_next) {
			evq[i] = e;
		}
	}
}

/* ---------------- sessions (provisional CAN summaries) ---------------- */

static void ss_store(const ol_session_t *s)
{
	ssq[s->sn % OL_SSQ_CAP] = *s;
	(void)store_write((uint16_t)(OL_NVS_SESSION_BASE + s->sn % OL_SSQ_CAP), s, sizeof(*s));
}

static size_t ss_collect(ol_session_t *out, size_t cap)
{
	uint32_t sn;
	size_t n = 0;

	for (sn = ctr.sn_acked + 1u; sn < ctr.sn_next && n < cap; sn++) {
		if (ssq[sn % OL_SSQ_CAP].sn == sn) {
			out[n++] = ssq[sn % OL_SSQ_CAP];
		}
	}
	return n;
}

static void ss_load(void)
{
	uint32_t i;

	for (i = 0; i < OL_SSQ_CAP; i++) {
		ol_session_t s;

		if (store_read((uint16_t)(OL_NVS_SESSION_BASE + i), &s, sizeof(s)) == (int)sizeof(s) && s.sn != 0u &&
		    s.sn % OL_SSQ_CAP == i && s.sn < ctr.sn_next) {
			ssq[i] = s;
		}
	}
}

/* ---------------- CAN domain switching ---------------- */

static void can_switch_off(uint32_t secs)
{
	ol_session_t s;

	if (can_domain_session_end(up_s(), unix_now(), &s)) {
		ss_store(&s);
	}
	can_domain_power_off();
	ev_log(OL_EV_CAN_OFF, 1, (int32_t)secs, 0);
	if (!can_domain_log_wipe_pending() && ctr.dlog_wipe) {
		ctr.dlog_wipe = 0;
		ctr_save();
	}
}

/* A misbehaving CAN controller: the domain is off until the next wake, after repeated faults until reboot. */
static void can_check_fault(uint32_t up)
{
	uint32_t secs = 0;

	if (can_domain_take_fault()) {
		can_latched = can_domain_fault_latched();
		if (ol_carsm_can_force_off(&car, up, &secs)) {
			can_switch_off(secs);
		}
	}
}

/*
 * CAN watch (OL_CAN_WATCH_S): while the domain is on, a 12V check that is not
 * stored and the bus activity, whatever the owner's measure interval. The
 * domain goes off at the first reading below the awake threshold and after
 * 5 min of bus silence. Never switches anything on.
 */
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
	/* Same rules as a stored reading: never while the radio transmits (D2.1), and
	 * not while the overvoltage guard holds. Bus silence is checked either way. */
	if (!modem_rrc_connected() && ol_carsm_should_measure(&car) && measure_take(&code) == 0) {
		in.mv = ol_adc_to_mv(code, &cal, settings.offset_mv);
		in.measured = true;
	}
	in.can_activity = can_domain_take_activity();
	can_check_fault(in.up);
	if (!car.can_on) {
		return; /* the fault check switched it off */
	}
	if (ol_carsm_can_watch(&car, &settings, &in, &secs)) {
		can_switch_off(secs);
		return;
	}
	if (in.measured) {
		can_domain_session_mv(in.mv);
	}
	(void)k_work_reschedule_for_queue(&ol_wq, &canwatch_work, K_SECONDS(OL_CAN_WATCH_S));
}

/* ---------------- measurement ---------------- */

static void sim_check(void)
{
	bool present;

	/* Card detect: the switch is open with a card in. Pull-up only while checking. */
	if (gpio_pin_configure_dt(&sim_det, GPIO_INPUT | GPIO_PULL_UP) != 0) {
		return;
	}
	k_busy_wait(50);
	present = gpio_pin_get_dt(&sim_det) == 1;
	(void)gpio_pin_configure_dt(&sim_det, GPIO_DISCONNECTED);
	if (sim_known && present != sim_present) {
		ev_log(OL_EV_SIM, 1, present ? 1 : 0, 0);
	}
	sim_known = true;
	sim_present = present;
}

static void measure_fn(struct k_work *w)
{
	ol_carsm_in_t in;
	ol_carsm_out_t o;
	ol_alerts_out_t ao;
	ol_rec_t rec;
	uint32_t up, rn = 0, dropped = 0, secs = 0;
	int32_t code = 0, mv = 0;
	int code_i;

	ARG_UNUSED(w);
	if (wdt_main >= 0) {
		(void)task_wdt_feed(wdt_main);
	}
	/* Never sample while the radio is connected: TX bursts pull the input down (D2.1). */
	if (modem_rrc_connected() && rrc_waits < OL_RRC_WAIT_MAX) {
		rrc_waits++;
		(void)k_work_reschedule_for_queue(&ol_wq, &measure_work, K_SECONDS(OL_RRC_WAIT_S));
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
		} else {
			in.measured = false; /* recorded as a skipped reading */
		}
	}
	in.mv = mv;
	ol_carsm_step(&car, &settings, &in, &o);

	if (o.awake_start) {
		ev_log(OL_EV_AWAKE_START, 1, mv, 0);
	}
	if (o.awake_end) {
		ev_log(OL_EV_AWAKE_END, 1, (int32_t)o.awake_secs, 0);
	}
	if (o.protect_enter) {
		ev_log(OL_EV_PROTECT_ENTER, 1, mv, 0);
	}
	if (o.protect_exit) {
		ev_log(OL_EV_PROTECT_EXIT, 1, mv, 0);
	}

	/* CAN domain: on only when the state machine says the car is awake. */
	if (o.can_on) {
		if (can_domain_power_on() == 0) {
			can_domain_session_begin(ctr.sn_next++, up, unix_now());
			ev_log(OL_EV_CAN_ON, 1, OL_CAN_ON_REASON_CAR_AWAKE, 0);
			(void)k_work_reschedule_for_queue(&ol_wq, &canwatch_work, K_SECONDS(OL_CAN_WATCH_S));
		} else {
			(void)can_domain_take_fault();
			can_latched = can_domain_fault_latched();
			(void)ol_carsm_can_force_off(&car, up, &secs);
		}
	}
	if (o.can_off) {
		can_switch_off(o.can_on_secs);
	}
	if (can_domain_is_on() && in.measured) {
		can_domain_session_mv(mv);
	}

	/* Store the reading. Time is Unix if the clock is known, else seconds since boot. */
	rec.t = clock_ok ? unix_now() : up;
	rec.mv = in.measured ? (uint16_t)mv : 0u;
	rec.fl = (uint8_t)(o.flags | (clock_ok ? 0u : OL_FL_NOCLOCK));
	rec.boot8 = boot8();
	if (ring_ok) {
		if (ol_ring_append(&ring, &rec, &rn, &dropped) != 0) {
			LOG_ERR("ring append failed");
		}
		if (dropped > 0u) {
			ev_log(OL_EV_RING_OVERFLOW, 1, (int32_t)dropped, 0);
			ctr.rn_tail = ring.tail_rn;
			ctr_save();
		}
	}

	/* Alerts (P3.6) and the uploads they may trigger. */
	ol_alerts_step(&alerts, &settings, up, mv, o.flags, &ao);
	for (code_i = 1; code_i < OL_ALERT_COUNT; code_i++) {
		if (ao.opened & (1u << code_i)) {
			ev_log(OL_EV_ALERT, 2, code_i, mv);
		}
	}
	if (ao.upload != 0u) {
		ol_sched_alert(&sched);
	}
	if (o.flush_upload) {
		ol_sched_flush(&sched);
	}
	if (o.protect_upload) {
		ol_sched_protect(&sched);
	}

	(void)k_work_reschedule_for_queue(&ol_wq, &measure_work, K_SECONDS(o.next_measure_s));
	(void)k_work_reschedule_for_queue(&ol_wq, &checkin_work, K_NO_WAIT);
}

/* ---------------- replies ---------------- */

static void clock_from_server(uint32_t server_t)
{
	int64_t now = (int64_t)up_s();
	int64_t diff;

	if (!clock_ok) {
		clock_off = (int64_t)server_t - now;
		clock_ok = true;
		return;
	}
	diff = (int64_t)server_t - (now + clock_off);
	if (diff > OL_CLOCK_STEP_S || diff < -OL_CLOCK_STEP_S) {
		clock_off += diff;
		if (diff > OL_CLOCK_EVENT_S || diff < -OL_CLOCK_EVENT_S) {
			ev_log(OL_EV_CLOCK_SET, 1, (int32_t)diff, 0);
		}
	}
}

/* Erase readings, events and summaries; every counter continues (P2.4). */
static uint32_t clear_history(void)
{
	uint32_t last = ring_ok ? ring.head_rn - 1u : 0u, i;

	if (ring_ok && ol_ring_wipe(&ring, &last) == 0) {
		ctr.rn_floor = ring.head_rn;
		ctr.rn_tail = ring.tail_rn;
	}
	for (i = 0; i < OL_EVQ_CAP; i++) {
		memset(&evq[i], 0, sizeof(evq[i]));
		(void)store_delete((uint16_t)(OL_NVS_EVENT_BASE + i));
	}
	for (i = 0; i < OL_SSQ_CAP; i++) {
		memset(&ssq[i], 0, sizeof(ssq[i]));
		(void)store_delete((uint16_t)(OL_NVS_SESSION_BASE + i));
	}
	ctr.ern_acked = ctr.ern_next - 1u;
	ctr.ern_ctl_sent = ctr.ern_acked;
	ctr.sn_acked = ctr.sn_next - 1u;
	return last;
}

static void do_wipe(void)
{
	/* Release / transfer: the old owner's readings, events and summaries go,
	 * settings return to firmware defaults (sv = 0), counters continue. */
	uint32_t last = clear_history();

	ol_settings_defaults(&settings);
	settings_save();
	ol_alerts_init(&alerts);
	ctr.dlog_wipe = 1;
	can_domain_request_log_wipe();
	ctr.wipe_hello = 1;
	hello_due = true;
	ctr_save();
	ev_log(OL_EV_WIPED, 1, (int32_t)last, 0);
	LOG_INF("wiped up to reading %u", last);
}

#if defined(CONFIG_OL_FACTORY_SHELL)
/* Factory step 2: bench readings (11.000 / 14.000 V) must never reach an owner. */
static K_SEM_DEFINE(factory_sem, 0, 1);
static int factory_rc;

static void factory_fn(struct k_work *w)
{
	ARG_UNUSED(w);
	(void)clear_history();
	ctr_save();
	factory_rc = ring_ok ? 0 : -ENODEV;
	k_sem_give(&factory_sem);
}

static K_WORK_DEFINE(factory_work, factory_fn);

int app_factory_clear(void)
{
	k_sem_reset(&factory_sem);
	(void)k_work_submit_to_queue(&ol_wq, &factory_work);
	return k_sem_take(&factory_sem, K_SECONDS(60)) == 0 ? factory_rc : -ETIMEDOUT;
}
#endif

static void apply_settings(const ol_settings_raw_t *raw)
{
	ol_settings_t ns;
	uint32_t mask = 0;

	if (ol_settings_from_raw(raw, &ns, &mask) != 0) {
		LOG_WRN("settings without a valid version ignored");
		return;
	}
	if (ns.version <= settings.version) {
		return; /* already applied */
	}
	if (ns.has_trim_ref) {
		ol_rec_t r;
		int32_t off = settings.offset_mv;
		int code = OL_TRIM_NO_READING;

		/* Nearest resting, calibrated reading within 10 min of the multimeter reading (P3.5). */
		if (ring_ok && ol_ring_find_nearest(&ring, ns.trim_ref_t, OL_TRIM_WINDOW_S, OL_FL_RESTING,
						    OL_FL_SKIPPED | OL_FL_CALPEND, &r)) {
			code = ol_trim_compute(settings.offset_mv, ns.trim_ref_mv, r.mv, &off);
			ns.offset_mv = off;
		}
		ev_log(OL_EV_TRIM_APPLIED, 2, ns.offset_mv, code);
		ns.has_trim_ref = false;
	}
	settings = ns;
	settings_save();
	ev_log(OL_EV_SETTINGS_APPLIED, 2, (int32_t)settings.version, (int32_t)mask);
}

/* ---------------- frames ---------------- */

/* What one uplink frame carried. */
struct frame_plan {
	bool claimed;      /* built for a claimed device (records and all events) */
	bool more;         /* more to send after this frame */
	bool hello;        /* carried hello */
	bool content;      /* carried readings, events or sessions */
	uint32_t max_ctl;  /* highest control event included (0 = none) */
	uint32_t max_ern;  /* highest event included (0 = none) */
	uint32_t max_sn;   /* highest session included (0 = none) */
	uint32_t last_rn;  /* last reading included (when n_rd > 0) */
	size_t n_rd;
	size_t n_ev;
	size_t n_ss;
};

static void apply_reply(const ol_down_t *d, const struct frame_plan *p)
{
	if (d->has_time) {
		clock_from_server(d->server_time);
	}
	/* A frame built while unclaimed carried control events only, so its acks can
	 * only refer to records it never sent: applying them could free readings,
	 * events or sessions that were never uploaded. */
	if (p->claimed) {
		if (d->has_ack_rn && ring_ok && ol_ring_ack(&ring, d->ack_rn)) {
			ctr.rn_tail = ring.tail_rn;
		}
		if (d->has_ack_ern && d->ack_ern > ctr.ern_acked) {
			ctr.ern_acked = MIN(d->ack_ern, ctr.ern_next - 1u);
		}
		if (d->has_ack_sn && d->ack_sn > ctr.sn_acked) {
			ctr.sn_acked = MIN(d->ack_sn, ctr.sn_next - 1u);
		}
	}
	if (p->max_ctl > ctr.ern_ctl_sent) {
		ctr.ern_ctl_sent = p->max_ctl; /* delivered: the server counted them */
	}
	if (d->has_claimed) {
		ctr.claimed = d->claimed ? 1u : 0u;
	}
	if (d->cmd_present) {
		/* Remote-command envelope (reserved): never parsed, never acted on in v1. */
		ev_log(OL_EV_CMD_REJECTED, 0, 0, 0);
	}
	if (d->wipe) {
		do_wipe();
	}
	if (d->has_settings) {
		apply_settings(&d->settings);
	}
	ctr.unconfirmed = 0;
	ctr_save();
}

/*
 * The oldest records alone were refused (400 at the smallest frame, after a
 * status-only frame went through: ol_badreq_answer). Free them without upload
 * so they cannot block every later upload, and log it (event 12: v1 readings,
 * v2 events + sessions).
 */
static void skip_batch(const struct frame_plan *p)
{
	if (p->n_rd > 0u && ring_ok && ol_ring_ack(&ring, p->last_rn)) {
		ctr.rn_tail = ring.tail_rn;
	}
	if (p->claimed) {
		if (p->max_ern > ctr.ern_acked) {
			ctr.ern_acked = p->max_ern;
		}
		if (p->max_sn > ctr.sn_acked) {
			ctr.sn_acked = p->max_sn;
		}
	}
	if (p->max_ctl > ctr.ern_ctl_sent) {
		ctr.ern_ctl_sent = p->max_ctl;
	}
	LOG_WRN("server refused the oldest records (400): %u readings, %u events, %u sessions skipped",
		(unsigned)p->n_rd, (unsigned)p->n_ev, (unsigned)p->n_ss);
	ev_log(OL_EV_RING_OVERFLOW, 2, (int32_t)p->n_rd, (int32_t)(p->n_ev + p->n_ss)); /* also saves ctr */
}

/*
 * Just claimed: readings from more than 7 days before are freed instead of
 * sent (the consent text says up to 7 days before pairing; the server would
 * drop them anyway). Stops at the first reading inside the window.
 */
static void drop_preclaim_readings(void)
{
	uint32_t floor_t, from, last_old = 0, freed = 0;
	bool done = false;
	size_t n, i;

	if (!ring_ok || !clock_ok || unix_now() <= OL_PRECLAIM_S) {
		return;
	}
	floor_t = unix_now() - OL_PRECLAIM_S;
	from = ring.tail_rn;
	while (!done) {
		n = ol_ring_read(&ring, from, f_recs, f_rns, OL_FRAME_READINGS);
		if (n == 0u) {
			break;
		}
		for (i = 0; i < n; i++) {
			uint32_t t = f_recs[i].t;
			bool known = (f_recs[i].fl & OL_FL_NOCLOCK) == 0u;

			if (!known && f_recs[i].boot8 == boot8() && t <= up_s()) {
				t = (uint32_t)((int64_t)t + clock_off); /* earlier in this boot */
				known = true;
			}
			if (known && t >= floor_t) {
				done = true;
				break;
			}
			/* Older than the window, or from a boot that never had a clock
			 * (flag 5: the server drops those anyway). */
			last_old = f_rns[i];
			freed++;
		}
		from = f_rns[n - 1u] + 1u;
	}
	if (last_old != 0u && ol_ring_ack(&ring, last_old)) {
		ctr.rn_tail = ring.tail_rn;
		LOG_INF("claimed: %u readings from before the 7-day window freed, not sent", freed);
	}
}

static void fill_status(ol_status_t *st, uint32_t pend)
{
	ol_budget_state_t bs = ol_budget_state(&budget, unix_now(), settings.budget_kb);

	st->fw[0] = APP_VERSION_MAJOR;
	st->fw[1] = APP_VERSION_MINOR;
	st->fw[2] = APP_PATCHLEVEL;
	st->fwb = CONFIG_OL_FW_BUILD_ID;
	st->sv = settings.version;
	st->rsrp = rsrp_dbm;
	st->tmp = temp_c;
	st->kb = ol_budget_kb(&budget);
	st->pend = pend;
	st->fails = sched.fails;
	st->mode = (modem_psm_granted() ? OL_MODE_PSM : 0u) | (car.state == OL_CAR_PROTECT ? OL_MODE_PROTECT : 0u) |
		   (bs != OL_BUDGET_NORMAL ? OL_MODE_SAVER : 0u) | (can_domain_is_on() ? OL_MODE_CAN_ON : 0u) |
		   (!cal.valid ? OL_MODE_CALPEND : 0u) | (ctr.claimed ? 0u : OL_MODE_UNCLAIMED);
}

static void fill_hello(ol_hello_t *h)
{
	memset(h, 0, sizeof(*h));
	h->hw_rev = hw_rev;
	h->variant = IS_ENABLED(CONFIG_OL_VARIANT_CAN) ? OL_VARIANT_CAN4 : OL_VARIANT_12V;
	modem_info(h->modem_fw, sizeof(h->modem_fw), h->iccid, sizeof(h->iccid));
	h->reset_reason = reset_reason;
	h->has_cal = cal.valid;
	h->cal_gain_ppm = cal.gain_ppm;
	h->cal_offset_uv = cal.offset_uv;
	h->cal_t = cal.at;
	h->ring_cap = ring_ok ? ol_ring_capacity(&ring) : 0u;
	h->features = OL_FEAT_12V | OL_FEAT_GOVERNOR | (IS_ENABLED(CONFIG_OL_VARIANT_CAN) ? OL_FEAT_CAN_LISTEN : 0u) |
		      (IS_ENABLED(CONFIG_OL_DISCOVERY_LOG) ? OL_FEAT_DISCOVERY : 0u);
	h->epoch = ctr.epoch;
}

/* Readings waiting in the ring, oldest first, with uptime stamps converted when possible. */
static size_t rd_collect(void)
{
	size_t n, i;

	if (!ring_ok) {
		return 0;
	}
	n = ol_ring_read(&ring, ring.tail_rn, f_recs, f_rns, OL_FRAME_READINGS);
	for (i = 0; i < n; i++) {
		f_rd[i].rn = f_rns[i];
		f_rd[i].t = f_recs[i].t;
		f_rd[i].mv = f_recs[i].mv;
		f_rd[i].fl = f_recs[i].fl;
		/* A reading taken earlier in this boot before the clock was set (P3.3). */
		if ((f_rd[i].fl & OL_FL_NOCLOCK) && clock_ok && f_recs[i].boot8 == boot8() && f_recs[i].t <= up_s()) {
			f_rd[i].t = (uint32_t)((int64_t)f_recs[i].t + clock_off);
			f_rd[i].fl &= (uint8_t)~OL_FL_NOCLOCK;
		}
	}
	return n;
}

/* Build one uplink frame into f_buf. Returns its length (0 on error). */
static size_t build_frame(uint8_t why, bool last_allowed, struct frame_plan *plan)
{
	ol_status_t st;
	ol_hello_t h;
	ol_up_body_t b;
	ol_batch_limits_t lim;
	const bool claimed = ctr.claimed != 0u;
	/* 400 handling (P4.1): a status-only probe, then records without hello. */
	const ol_frame_mode_t mode = badreq.mode;
	size_t nev, nss = 0, nrd = 0, nused = 0, body, len, i;
	uint32_t pend_total = ring_ok ? ol_ring_pending(&ring) : 0u, seq;
	uint8_t *body_at = f_buf + OL_FRAME_ENV_MAX;

	memset(&b, 0, sizeof(b));
	memset(plan, 0, sizeof(*plan));
	plan->claimed = claimed;
	nev = ev_collect(f_ev, OL_EVQ_CAP, claimed);
	if (claimed) {
		nss = ss_collect(f_ss, OL_SSQ_CAP);
		nrd = rd_collect();
	}
	fill_status(&st, pend_total); /* upper bound while planning; exact value below */
	if (hello_due && mode == OL_FM_NORMAL) {
		fill_hello(&h);
		b.hello = &h;
	}
	b.now = unix_now();
	b.up = up_s();
	b.boot = ctr.boot;
	b.why = why;
	b.status = &st;
	lim.max_body = ol_batch_body_budget(badreq.frame_max);
	lim.max_readings = OL_MAX_READINGS;
	lim.max_events = OL_MAX_EVENTS;
	lim.max_sessions = OL_MAX_SESSIONS;
	if (mode == OL_FM_STATUS_ONLY) {
		body = ol_batch_fill(&b, &lim, f_ev, 0, f_ss, 0, f_rd, 0, f_seg, OL_MAX_SEGMENTS, &nused);
	} else {
		body = ol_batch_fill(&b, &lim, f_ev, nev, f_ss, nss, f_rd, nrd, f_seg, OL_MAX_SEGMENTS, &nused);
	}
	if (body == 0u) {
		return 0;
	}
	if (mode == OL_FM_STATUS_ONLY) {
		/* Go on to the no-hello frame in this check-in if the probe passes. */
		plan->more = nev > 0u || nss > 0u || nrd > 0u || hello_due;
	} else {
		/* More readable data after this frame? (Torn flash slots are counted in
		 * pend_total but can never be read, so they must not keep "more" true.) */
		bool more_rd = nused < nrd ||
			       (nrd == OL_FRAME_READINGS && ring_ok && f_rd[nrd - 1u].rn + 1u < ring.head_rn);

		plan->more = claimed && (more_rd || b.nev < nev || b.nss < nss);
	}
	st.pend = (nused > 0u && ring_ok) ? ring.head_rn - (f_rd[nused - 1u].rn + 1u) : pend_total;
	plan->hello = b.hello != NULL;
	plan->n_rd = nused;
	plan->n_ev = b.nev;
	plan->n_ss = b.nss;
	plan->content = nused > 0u || b.nev > 0u || b.nss > 0u;
	plan->last_rn = nused > 0u ? f_rd[nused - 1u].rn : 0u;
	plan->max_ern = b.nev > 0u ? f_ev[b.nev - 1u].ern : 0u;
	plan->max_sn = b.nss > 0u ? f_ss[b.nss - 1u].sn : 0u;
	for (i = 0; i < b.nev; i++) {
		if (ev_is_control(f_ev[i].type)) {
			plan->max_ctl = f_ev[i].ern; /* only what this frame really carried */
		}
	}
	/* why = 6 (backlog) on every frame but the last of a check-in (P4.3). */
	b.why = (plan->more && !last_allowed) ? (uint8_t)OL_WHY_BACKLOG : why;
	body = ol_up_body_encode(&b, body_at, sizeof(f_buf) - OL_FRAME_ENV_MAX);
	if (body == 0u || seq_alloc(&seq) != 0) {
		return 0;
	}
	len = ol_frame_build(f_buf, sizeof(f_buf), did, seq, body_at, body, crypto_mac, NULL);
	LOG_INF("frame seq %u: %u B, %u readings, %u events, why %u, mode %u", seq, (unsigned)len, (unsigned)nused,
		(unsigned)b.nev, b.why, (unsigned)mode);
	return len;
}

/* ---------------- check-in ---------------- */

static ol_net_result_t map_status(int code)
{
	switch (code) {
	case 200:
		return OL_NET_OK;
	case 400:
		return OL_NET_BAD_REQUEST;
	case 401:
		return OL_NET_UNAUTH;
	case 403:
		return OL_NET_REVOKED;
	case 409:
		return OL_NET_SEQ_CONFLICT;
	case 413:
		return OL_NET_TOO_LARGE;
	case 429:
		return OL_NET_RATE_LIMITED;
	default:
		return OL_NET_FAIL; /* 404 (device endpoints off), 5xx, anything else */
	}
}

static void budget_count(uint32_t bytes)
{
	ol_budget_add(&budget, unix_now(), bytes, settings.budget_kb);
	(void)store_write(OL_NVS_BUDGET, &budget, sizeof(budget));
}

/* Outside a check-in: flight mode unless PSM holds the radio, or the car is awake with the next
 * check-in within 2 h (1NCE No-Harm: keep the PDN). Never leaves the PDN up while the car sleeps. */
static void radio_release(uint32_t next_checkin_s)
{
	if (modem_idle(ol_keep_attached(car.state, next_checkin_s))) {
		budget_count(OL_PDP_SESSION_ROUND_BYTES);
	}
}

static ol_net_result_t do_checkin(uint8_t why, bool keep_attached, uint32_t *retry_after)
{
	ol_net_result_t res = OL_NET_FAIL;
	uint32_t kb0 = 0, kb1 = 0, bytes = 0, frames;
	bool kb_ok = false, conn_close = false;
	int wdt_ci, rc, t;

	*retry_after = 0;
	if (!have_did || !crypto_has_key()) {
		LOG_ERR("not provisioned (device ID or key missing): no upload");
		return OL_NET_FAIL;
	}
	wdt_ci = task_wdt_add(CONFIG_OL_CHECKIN_WDT_S * 1000u, NULL, NULL);
	sim_check();
	/* Until the first registration since boot the modem may need a full band scan (US + EU,
	 * LTE-M then NB-IoT): a longer first search. Afterwards the short one (12V energy). */
	rc = modem_connect(K_SECONDS(modem_ever_registered() ? CONFIG_OL_CONNECT_TIMEOUT_S
							       : CONFIG_OL_FIRST_CONNECT_TIMEOUT_S));
	if (wdt_ci >= 0) {
		(void)task_wdt_feed(wdt_ci);
	}
	if (rc != 0) {
		LOG_WRN("no network: %d", rc);
		res = OL_NET_NO_NETWORK; /* back-off in ol_sched (1NCE No-Harm) */
		goto out;
	}
	if (!clock_ok) {
		uint32_t nt;

		if (modem_network_time(&nt)) {
			clock_from_server(nt);
		}
	}
	rsrp_dbm = modem_rsrp_dbm();
	if (modem_temp(&t)) {
		temp_c = t;
		measure_note_temp(t);
	}
	kb_ok = modem_data_kb(&kb0);
	/* Registered: from here an attempt costs data even if the connection then fails. */
	bytes += OL_CONN_OVERHEAD_BYTES;
	rc = transport_open();
	if (rc != 0) {
		modem_conn_result(false);
		LOG_WRN("HTTPS connection: %d", rc);
		res = OL_NET_CONN_FAIL; /* after 2 in a row, no 15 min retry (ol_sched) */
		goto out;
	}
	for (frames = 0; frames < OL_MAX_FRAMES_PER_CHECKIN && !conn_close; frames++) {
		struct frame_plan plan = {0};
		const bool last_allowed = (frames + 1u == OL_MAX_FRAMES_PER_CHECKIN);
		size_t len = build_frame(why, last_allowed, &plan), rx_len = 0;
		ol_http_resp_t resp;
		ol_down_t down;
		ol_badreq_act_t act;
		uint32_t dseq = 0;
		bool last = last_allowed || !plan.more;
		const bool was_claimed = ctr.claimed != 0u;

		if (len == 0u) {
			res = OL_NET_FAIL;
			break;
		}
		if (wdt_ci >= 0) {
			(void)task_wdt_feed(wdt_ci);
		}
		rc = transport_post(f_buf, len, last, f_rx, sizeof(f_rx), &resp, &rx_len);
		bytes += (uint32_t)(len + rx_len);
		modem_conn_result(rc == 0);
		if (rc != 0) {
			LOG_WRN("post: %d", rc);
			res = OL_NET_FAIL;
			break;
		}
		res = map_status(resp.status);
		conn_close = resp.conn_close;
		if (resp.status == 200 || resp.status == 409) {
			rc = ol_down_parse(resp.body, resp.body_len, did, ctr.dseq, crypto_mac, NULL, &dseq, &down);
			if (rc != OL_DOWN_OK) {
				/* An unverifiable reply changes nothing (P2.2). */
				LOG_WRN("reply rejected: %d", rc);
				res = OL_NET_FAIL;
				break;
			}
			ctr.dseq = dseq;
			if (resp.status == 409) {
				if (!down.has_seq_floor) {
					res = OL_NET_FAIL;
					break;
				}
				/* Counter lost on the device: continue above the server's floor. */
				seq_next = down.seq_floor + 1u;
				ctr.seq_reserved = seq_next;
				ctr_save();
				break;
			}
			apply_reply(&down, &plan);
			act = ol_badreq_answer(&badreq, 200, len, plan.hello, plan.content);
			if ((plan.hello || act == OL_BR_DROP_HELLO) && !down.wipe) {
				/* Delivered (a wipe asks for a new one), or refused by the server
				 * while the same records went through without it: then it is not
				 * sent again until the next boot, so it cannot block uploads. */
				if (!plan.hello) {
					LOG_WRN("hello refused by the server (400): not sent again this boot");
				}
				hello_due = false;
				ctr.wipe_hello = 0;
			}
			if (!was_claimed && ctr.claimed) {
				drop_preclaim_readings();
				if (ring_ok && ol_ring_pending(&ring) > 0u) {
					/* Just claimed: start sending the backlog without waiting for the next slot. */
					ol_sched_flush(&sched);
				}
			}
			if (!plan.more) {
				break;
			}
			continue;
		}
		if (resp.status == 400 || resp.status == 413) {
			/* Smaller frames, then a status-only probe, then (only if the oldest
			 * records alone are refused) skip them: P4.1, ol_badreq_answer. */
			act = ol_badreq_answer(&badreq, resp.status, len, plan.hello, plan.content);
			LOG_WRN("frame refused (%d): next frame up to %u B, mode %u", resp.status,
				(unsigned)badreq.frame_max, (unsigned)badreq.mode);
			if (act == OL_BR_SKIP_BATCH) {
				skip_batch(&plan);
			}
		}
		if (resp.status == 429 && resp.has_retry_after) {
			*retry_after = resp.retry_after;
		}
		break;
	}
	transport_close();
out:
	if (modem_data_kb(&kb1) && kb_ok && kb1 >= kb0) {
		bytes = (kb1 - kb0) * 1000u; /* the modem's own count, when it has one */
	}
	if (modem_idle(keep_attached)) {
		bytes += OL_PDP_SESSION_ROUND_BYTES; /* the PDP session ended: 1NCE rounds it up */
	}
	if (bytes > 0u) {
		budget_count(bytes);
	}
	if (wdt_ci >= 0) {
		(void)task_wdt_delete(wdt_ci);
	}
	LOG_INF("check-in why %u: result %d, %u bytes", why, res, bytes);
	return res;
}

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
	if (!ol_sched_poll(&sched, &in, &why, &wait)) {
		/* Runs after every measurement: a PDN kept while the car was awake goes as soon as the
		 * car is no longer awake, even when no flush check-in follows (budget used up). */
		radio_release(wait);
		if (wait != UINT32_MAX) {
			(void)k_work_reschedule_for_queue(&ol_wq, &checkin_work, K_SECONDS(wait));
		}
		return;
	}
	boot_now = sched.boot_pending;
	ol_sched_begin(&sched, &in, why);
	if (boot_now) {
		ctr.up_since_boot_ci = 0; /* crash-loop guard: counts from this boot check-in */
		up_mark = up_s();
	}
	/* The check-in holds the work queue for its whole length (up to the check-in
	 * watchdog), so nothing could watch the CAN domain or drain its FIFOs: off. */
	paused = ol_carsm_can_pause(&car, up_s(), &secs);
	if (paused) {
		can_switch_off(secs); /* logs event 10, which also saves the counters */
	} else if (why == OL_WHY_PROTECT || boot_now) {
		ctr_save(); /* "last protect upload started" is stored before the radio goes on */
	}
	res = do_checkin(why, ol_keep_attached(car.state, ol_sched_slot_interval(&sched, &in)), &retry_after);
	in.now_up = up_s();
	ol_sched_done(&sched, &in, res, retry_after);
	ctr_save(); /* acks, counters and the scheduler's persisted state (403 block) */
	if (paused && k_ticks_to_ms_floor64(k_work_delayable_remaining_get(&measure_work)) >
			      (uint64_t)OL_CAN_WATCH_S * 1000u) {
		/* Measure now rather than at the owner's interval: powers CAN again if the car is still awake. */
		(void)k_work_reschedule_for_queue(&ol_wq, &measure_work, K_NO_WAIT);
	}
	/* Look again shortly (an immediate 409/413 retry, or the next slot's wait). */
	(void)k_work_reschedule_for_queue(&ol_wq, &checkin_work, K_SECONDS(1));
}

/* ---------------- boot ---------------- */

static uint32_t read_reset_reason(void)
{
	uint32_t cause = 0;

	/* Zephyr's portable reset cause (RESET_* bits). The contract asks for the
	 * nRF RESETREAS bits; on the non-secure side hwinfo is the supported path. */
	if (hwinfo_get_reset_cause(&cause) == 0) {
		(void)hwinfo_clear_reset_cause();
	}
	return cause;
}

static void load_state(void)
{
	int n;

	if (store_read(OL_NVS_COUNTERS, &ctr, sizeof(ctr)) != (int)sizeof(ctr) || ctr.magic != OL_COUNTERS_MAGIC) {
		memset(&ctr, 0, sizeof(ctr));
		ctr.magic = OL_COUNTERS_MAGIC;
		ctr.seq_reserved = 1;
		ctr.rn_floor = 1;
		ctr.rn_tail = 1;
		ctr.ern_next = 1;
		ctr.sn_next = 1;
		(void)crypto_random(&ctr.epoch, sizeof(ctr.epoch)); /* new counter epoch (P2.1) */
		LOG_INF("counters initialised, epoch %08x", ctr.epoch);
	}
	ctr.boot++;
	ctr.unconfirmed++;
	seq_next = ctr.seq_reserved; /* skip any number that may have been used before the reset */
	ctr.last_fw_build = CONFIG_OL_FW_BUILD_ID;
	hello_due = true; /* boot frames always carry hello (P3.3), which also covers a firmware change */

	n = store_read(OL_NVS_SETTINGS, &settings, sizeof(settings));
	if (n != (int)sizeof(settings)) {
		ol_settings_defaults(&settings);
	} else if (ol_settings_clamp(&settings) != 0u) {
		LOG_WRN("stored settings were out of range and have been clamped");
	}
	if (store_read(OL_NVS_CAL, &cal, sizeof(cal)) != (int)sizeof(cal)) {
		memset(&cal, 0, sizeof(cal)); /* calibration pending (flag 2) */
	}
	have_did = store_read(OL_NVS_DEVICE_ID, did, sizeof(did)) == (int)sizeof(did);
	if (store_read(OL_NVS_HW, &hw_rev, sizeof(hw_rev)) != (int)sizeof(hw_rev)) {
		hw_rev = 0;
	}
	if (store_read(OL_NVS_BUDGET, &budget, sizeof(budget)) != (int)sizeof(budget)) {
		ol_budget_init(&budget);
	}
	ev_load();
	ss_load();
	if (store_ring_flash() != NULL) {
		ring_ok = ol_ring_mount(&ring, store_ring_flash(), ctr.rn_floor, ctr.rn_tail) == 0;
		if (ring_ok) {
			ctr.rn_tail = ring.tail_rn;
		}
	}
	if (ctr.dlog_wipe) {
		can_domain_request_log_wipe();
	}
	ctr_save();
}

int main(void)
{
	const struct device *wdt = DEVICE_DT_GET(DT_ALIAS(ol_wdt));
	int rc;

	LOG_INF("Ocean Live device %s (build %08x)", APP_VERSION_STRING, CONFIG_OL_FW_BUILD_ID);
	reset_reason = read_reset_reason();

	k_work_queue_init(&ol_wq);
	k_work_queue_start(&ol_wq, ol_wq_stack, K_THREAD_STACK_SIZEOF(ol_wq_stack), CONFIG_OL_WQ_PRIORITY, NULL);
	k_work_init_delayable(&measure_work, measure_fn);
	k_work_init_delayable(&canwatch_work, can_watch_fn);
	k_work_init_delayable(&checkin_work, checkin_fn);

	/* Hardware first: CAN domain off with every pin disconnected, divider off. */
	rc = can_domain_init(&ol_wq);
	if (rc != 0) {
		LOG_ERR("CAN domain init: %d", rc);
	}
	rc = measure_init();
	if (rc != 0) {
		LOG_ERR("measure init: %d", rc);
	}
	rc = crypto_init();
	if (rc != 0) {
		LOG_ERR("crypto init: %d", rc);
	}
	rc = store_init();
	if (rc != 0) {
		LOG_ERR("storage: %d (no persistence, no uploads)", rc);
	}
	load_state();

	if (device_is_ready(wdt) && task_wdt_init(wdt) == 0) {
		wdt_main = task_wdt_add(CONFIG_OL_MAIN_WDT_S * 1000u, NULL, NULL);
	} else {
		LOG_ERR("watchdog not available");
	}

	ol_carsm_init(&car);
	ol_alerts_init(&alerts);
	ol_badreq_init(&badreq);
	{
		const ol_sched_saved_t sv = {
			.unconfirmed = ctr.unconfirmed,
			.up_since_boot_ci = ctr.up_since_boot_ci,
			.protect_done = ctr.protect_done != 0u,
			.revoked_left_s = ctr.revoked_left_s,
		};

		if (!ol_sched_boot_allowed(&sv)) {
			LOG_WRN("%u boots without a verified reply: no boot check-in (crash-loop guard)", ctr.unconfirmed);
		}
		ol_sched_init(&sched, up_s(), &sv);
		sched_ready = true;
	}

	ev_log(OL_EV_BOOT, 2, (int32_t)reset_reason, (int32_t)CONFIG_OL_FW_BUILD_ID);
	if (reset_reason == 0u && ctr.boot > 1u) {
		/* Power-on reset after the first boot: the supply dropped (unplug or brownout). */
		ev_log(OL_EV_BROWNOUT, 0, 0, 0);
	}
	if (!cal.valid) {
		LOG_WRN("no factory calibration: absolute 12V alerts are off (flag 2)");
	}

	rc = modem_init(&ol_wq);
	if (rc != 0) {
		LOG_ERR("modem init: %d", rc);
	}
	(void)k_work_reschedule_for_queue(&ol_wq, &measure_work, K_NO_WAIT);
	return 0;
}
