/*
 * Upload scheduling (P4.1, P4.3, D10) and the data budget governor (P1.6).
 *
 * Guarantees, all enforced here and covered by tests:
 *   - one check-in per upload interval for the car's state;
 *   - after a network failure, one retry after 15 min, then the next slot:
 *     never more than one retry per slot, never a reconnect loop;
 *   - at least OL_MIN_CHECKIN_GAP_S between check-ins, except one immediate
 *     retry after 409 (counter floor) or 413 (frame too large);
 *   - 401: one try per 24 h; 403: one try per 7 days (kept across resets);
 *     429: wait for the later of Retry-After (at most 24 h) and the next slot;
 *   - HTTPS connection failures (TLS, for example a CA change): after 2 in a
 *     row, no 15 min retry until a check-in succeeds;
 *   - no network (registration failed): after 2 in a row, no 15 min retry and
 *     the routine slot doubles per further failure (asleep <= 24 h, awake
 *     <= 1 h) until the network is back or the car wakes (1NCE No-Harm back-off);
 *   - self-protect: one last check-in (why 5, plus at most its one retry),
 *     then nothing until the state machine leaves PROTECT, also across
 *     resets (a brownout loop on a weak battery is not a reconnect loop);
 *   - budget behind pace ("data saver"): awake >= 60 min, asleep >= 6 h;
 *     budget used up: one check-in a day plus alert check-ins.
 * Nothing here can power the CAN domain or send on CAN.
 */
#ifndef OL_SCHED_H
#define OL_SCHED_H

#include "ol_carsm.h"
#include "ol_common.h"

typedef enum {
	OL_BUDGET_NORMAL = 0,
	OL_BUDGET_SAVER = 1,     /* behind pace */
	OL_BUDGET_EXHAUSTED = 2  /* used >= budget */
} ol_budget_state_t;

typedef struct {
	uint32_t month_id;  /* ol_month_id() of the counted month; 0 = unknown */
	uint32_t bytes;     /* tx + rx bytes this month (own count or modem counter) */
} ol_budget_t;

void ol_budget_init(ol_budget_t *b);
/*
 * Add bytes; rolls over to a new month when unix_now (if set) is in a later
 * month. When the clock becomes known for the first time, the bytes counted
 * without a clock (maybe over several months) are capped at this month's pace
 * (budget x elapsed fraction), so they can never leave it "exhausted".
 */
void ol_budget_add(ol_budget_t *b, uint32_t unix_now, uint32_t bytes, uint32_t budget_kb);
uint32_t ol_budget_kb(const ol_budget_t *b);
ol_budget_state_t ol_budget_state(ol_budget_t *b, uint32_t unix_now, uint32_t budget_kb);

typedef enum {
	OL_NET_OK = 0,          /* 200 with a verified reply */
	OL_NET_FAIL = 1,        /* no network, timeout, 5xx, 404, unverifiable reply */
	OL_NET_BAD_REQUEST = 2, /* 400 */
	OL_NET_UNAUTH = 3,      /* 401 */
	OL_NET_REVOKED = 4,     /* 403 */
	OL_NET_SEQ_CONFLICT = 5,/* 409 with a verified seq floor (counter already raised) */
	OL_NET_TOO_LARGE = 6,   /* 413 */
	OL_NET_RATE_LIMITED = 7,/* 429 */
	OL_NET_CONN_FAIL = 8,   /* registered, but the HTTPS connection (DNS, TCP, TLS) failed */
	OL_NET_NO_NETWORK = 9   /* no registration within the connect timeout (no coverage, SIM blocked) */
} ol_net_result_t;

typedef enum { OL_BLOCK_NONE = 0, OL_BLOCK_UNAUTH = 1, OL_BLOCK_REVOKED = 2 } ol_block_t;

typedef struct {
	uint32_t base_up;          /* the current slot interval counts from here */
	uint32_t last_attempt_up;
	bool any_attempt;
	bool boot_pending;
	bool flush_pending;
	bool protect_pending;
	bool alert_pending;
	bool retry_pending;
	bool retry_immediate;      /* 409/413: retry at once (still the slot's one retry) */
	uint32_t retry_at_up;
	bool retry_spent;          /* the slot's one retry has been used */
	bool not_before_set;
	uint32_t not_before_up;    /* 429 Retry-After */
	ol_block_t block;
	uint32_t block_until_up;
	uint32_t fails;            /* failures since the last success (status.fails) */
	bool shrink;               /* 400/413: send smaller frames next time */
	ol_car_state_t last_car;
	bool protect_done;         /* the last upload before self-protect has started */
	uint32_t conn_fails;       /* OL_NET_CONN_FAIL in a row */
	uint32_t net_fails;        /* OL_NET_NO_NETWORK in a row (reset when the car wakes) */
} ol_sched_t;

/* Scheduler state that survives a reset (main.c keeps it in struct ol_counters). */
typedef struct {
	uint32_t unconfirmed;      /* boots in a row without a verified reply, this one included */
	uint32_t up_since_boot_ci; /* uptime s, summed over boots, since the last boot check-in started */
	bool protect_done;         /* the last protect upload has started; cleared once out of PROTECT */
	uint32_t revoked_left_s;   /* 403: seconds of the block still to run (0 = not blocked) */
} ol_sched_saved_t;

typedef struct {
	uint32_t now_up;
	ol_car_state_t car;
	uint32_t upload_asleep_s;
	uint32_t upload_awake_s;
	ol_budget_state_t budget;
} ol_sched_in_t;

/*
 * saved: what was persisted (NULL = a new device). Crash-loop guard: from
 * OL_BOOT_CHECKIN_MAX_UNCONFIRMED boots in a row without a verified reply
 * on, the boot check-in (and a protect upload right at boot) is skipped, so
 * a crash loop cannot become a reconnect loop - unless the last boot
 * check-in started at least OL_BOOT_GUARD_RESET_S of uptime ago, so that
 * unplugging and replugging still checks in at once on a device that has
 * simply had no network (or was not imported yet).
 */
void ol_sched_init(ol_sched_t *s, uint32_t now_up, const ol_sched_saved_t *saved);

/* Fill the scheduler's part of *out (protect_done, revoked_left_s) for persisting. */
void ol_sched_save(const ol_sched_t *s, uint32_t now_up, ol_sched_saved_t *out);

/* True if a boot check-in is allowed with this persisted state. */
bool ol_sched_boot_allowed(const ol_sched_saved_t *saved);

/* The car state machine asked for a flush (car went to sleep) or a last protect upload. */
void ol_sched_flush(ol_sched_t *s);
void ol_sched_protect(ol_sched_t *s);
/* An alert opened and passed the per-type 6 h limit. */
void ol_sched_alert(ol_sched_t *s);

/*
 * Should a check-in start now? Returns true and *why, or false and *wait_s
 * (seconds until the next one is due; UINT32_MAX = nothing scheduled, for
 * example in PROTECT after the last upload).
 */
bool ol_sched_poll(ol_sched_t *s, const ol_sched_in_t *in, uint8_t *why, uint32_t *wait_s);

/* Call when the check-in decided by ol_sched_poll starts. */
void ol_sched_begin(ol_sched_t *s, const ol_sched_in_t *in, uint8_t why);

/* Call once when the check-in ends. retry_after_s is used with OL_NET_RATE_LIMITED. */
void ol_sched_done(ol_sched_t *s, const ol_sched_in_t *in, ol_net_result_t res, uint32_t retry_after_s);

/* Effective upload interval for the car state and budget state. */
uint32_t ol_sched_interval(const ol_sched_in_t *in);

/* The routine slot actually used: ol_sched_interval, stretched by the no-network back-off. */
uint32_t ol_sched_slot_interval(const ol_sched_t *s, const ol_sched_in_t *in);

/*
 * After a check-in, when the network did not grant PSM: keep the radio
 * registered (PDN up) instead of flight mode? Only while the car is awake and
 * the next check-in is at most OL_KEEP_ATTACHED_MAX_S away (1NCE No-Harm).
 */
bool ol_keep_attached(ol_car_state_t car, uint32_t next_checkin_s);

#endif /* OL_SCHED_H */
