#include "ol_sched.h"
#include "ol_test.h"
#include "ol_time.h"

static ol_sched_t s;
static ol_sched_in_t in;
static uint32_t g_asleep = 14400, g_awake = 900;

static void set_in(uint32_t now, ol_car_state_t car, ol_budget_state_t b)
{
	in.now_up = now;
	in.car = car;
	in.upload_asleep_s = g_asleep;
	in.upload_awake_s = g_awake;
	in.budget = b;
}

static void init_boots(uint32_t now, uint32_t unconfirmed)
{
	ol_sched_saved_t sv;

	memset(&sv, 0, sizeof(sv));
	sv.unconfirmed = unconfirmed;
	ol_sched_init(&s, now, &sv);
}

/* Poll at now; if due, run a check-in with result res. Returns why or -1. */
static int run(uint32_t now, ol_car_state_t car, ol_net_result_t res, uint32_t *wait)
{
	uint8_t why = 0xff;
	uint32_t w = 0;

	set_in(now, car, OL_BUDGET_NORMAL);
	if (!ol_sched_poll(&s, &in, &why, &w)) {
		if (wait) {
			*wait = w;
		}
		return -1;
	}
	ol_sched_begin(&s, &in, why);
	ol_sched_done(&s, &in, res, 0);
	if (wait) {
		*wait = 0;
	}
	return why;
}

/* Simulate minute by minute; count check-ins. */
static unsigned simulate(uint32_t from, uint32_t to, ol_car_state_t car, ol_net_result_t res, uint32_t *last_gap_min)
{
	unsigned n = 0;
	uint32_t t, last = 0;
	bool any = false;

	*last_gap_min = UINT32_MAX;
	for (t = from; t < to; t += 10) {
		if (run(t, car, res, NULL) >= 0) {
			if (any && t - last < *last_gap_min) {
				*last_gap_min = t - last;
			}
			last = t;
			any = true;
			n++;
		}
	}
	return n;
}

static void test_time(void)
{
	uint32_t start = 0, len = 0, u = 0;
	int32_t y;
	uint32_t m, d;

	CHECK_EQ(ol_days_from_civil(1970, 1, 1), 0);
	CHECK_EQ(ol_days_from_civil(2026, 11, 16), 20773);
	ol_civil_from_days(20773, &y, &m, &d);
	CHECK_EQ(y, 2026);
	CHECK_EQ(m, 11);
	CHECK_EQ(d, 16);
	ol_month_bounds(1832976000u + 86400u * 10u, &start, &len); /* 2028-02-11 */
	CHECK_EQ(start, 1832976000u);
	CHECK_EQ(len, 1835481600u - 1832976000u); /* 29 days, leap year */
	CHECK_EQ(ol_month_id(1793491200u), 2026u * 12u + 10u);
	CHECK(ol_parse_cclk("+CCLK: \"26/11/16,12:30:00+04\"", &u)); /* +1 h local */
	CHECK_EQ(u, 1794828600u);
	CHECK(ol_parse_cclk("+CCLK: \"26/11/16,10:30:00-04\"", &u));
	CHECK_EQ(u, 1794828600u);
	CHECK(!ol_parse_cclk("+CCLK: \"70/01/01,00:00:00+00\"", &u)); /* modem default clock */
	CHECK(!ol_parse_cclk("+CCLK: garbage", &u));
}

static void test_budget(void)
{
	ol_budget_t b;
	const uint32_t nov1 = 1793491200u, day = 86400u;

	ol_budget_init(&b);
	/* No clock: only the absolute limit applies. */
	ol_budget_add(&b, 0, 2000000u, 3000);
	CHECK_EQ(ol_budget_kb(&b), 2000);
	CHECK_EQ(ol_budget_state(&b, 0, 3000), OL_BUDGET_NORMAL);
	/* The first known month adopts the bytes counted so far. */
	CHECK_EQ(ol_budget_state(&b, nov1 + 20u * day, 3000), OL_BUDGET_NORMAL); /* pace 2000 */
	/* Day 10 of 30: pace 1000 kB, slack 300. */
	ol_budget_init(&b);
	ol_budget_add(&b, nov1 + 10u * day, 1301000u, 3000);
	CHECK_EQ(ol_budget_state(&b, nov1 + 10u * day, 3000), OL_BUDGET_SAVER);
	ol_budget_init(&b);
	ol_budget_add(&b, nov1 + 10u * day, 1300000u, 3000);
	CHECK_EQ(ol_budget_state(&b, nov1 + 10u * day, 3000), OL_BUDGET_NORMAL);
	ol_budget_add(&b, nov1 + 11u * day, 1700000u, 3000);
	CHECK_EQ(ol_budget_state(&b, nov1 + 11u * day, 3000), OL_BUDGET_EXHAUSTED);
	/* New month: counter restarts. */
	CHECK_EQ(ol_budget_state(&b, nov1 + 31u * day, 3000), OL_BUDGET_NORMAL);
	CHECK_EQ(ol_budget_kb(&b), 0);
	/* Months without a clock (for example a long run of 404s): over the budget, so one
	 * check-in a day meanwhile, but once the clock is known only this month's pace of it
	 * is kept, so the device is not stuck "exhausted" for the rest of the month. */
	ol_budget_init(&b);
	ol_budget_add(&b, 0, 5000000u, 3000);
	CHECK_EQ(ol_budget_state(&b, 0, 3000), OL_BUDGET_EXHAUSTED);
	CHECK_EQ(ol_budget_state(&b, nov1 + 3u * day, 3000), OL_BUDGET_NORMAL);
	CHECK_EQ(ol_budget_kb(&b), 300); /* 3000 kB x 3/30 */
	ol_budget_add(&b, nov1 + 3u * day, 4000u, 3000);
	CHECK_EQ(ol_budget_kb(&b), 304); /* later bytes are all counted */
	/* The same through ol_budget_add when the clock arrives with the bytes. */
	ol_budget_init(&b);
	ol_budget_add(&b, 0, 5000000u, 3000);
	ol_budget_add(&b, nov1 + 15u * day, 7000u, 3000);
	CHECK_EQ(ol_budget_kb(&b), 1507);
}

/* Persisted scheduler state across a reset (protect upload, 403 block, crash-loop guard). */
static void test_saved(void)
{
	ol_sched_saved_t sv;
	uint32_t wait = 0;
	uint8_t why = 0;
	unsigned n;
	uint32_t gap = 0;

	/* Reboot while in PROTECT after the last upload started: nothing at all. */
	memset(&sv, 0, sizeof(sv));
	sv.unconfirmed = 1;
	sv.protect_done = true;
	ol_sched_init(&s, 0, &sv);
	ol_sched_protect(&s); /* the first reading after the reset is below the cutoff again */
	CHECK_EQ(run(0, OL_CAR_PROTECT, OL_NET_OK, &wait), -1);
	CHECK_EQ(wait, UINT32_MAX);
	n = simulate(10, 3u * 86400u, OL_CAR_PROTECT, OL_NET_OK, &gap);
	CHECK_EQ(n, 0);
	/* Resume (PARKED): the flag clears, so a later PROTECT gets its last upload again. */
	CHECK_EQ(run(3u * 86400u, OL_CAR_PARKED, OL_NET_OK, NULL), OL_WHY_SCHEDULED);
	CHECK(!s.protect_done);
	ol_sched_protect(&s);
	CHECK_EQ(run(3u * 86400u + 100u, OL_CAR_PROTECT, OL_NET_FAIL, NULL), OL_WHY_PROTECT);
	CHECK(s.protect_done);
	ol_sched_save(&s, 3u * 86400u + 100u, &sv);
	CHECK(sv.protect_done);

	/* Crash loop straight into PROTECT (3 boots without a verified reply): no protect upload. */
	memset(&sv, 0, sizeof(sv));
	sv.unconfirmed = 3;
	ol_sched_init(&s, 0, &sv);
	ol_sched_protect(&s);
	CHECK_EQ(run(0, OL_CAR_PROTECT, OL_NET_OK, &wait), -1);
	CHECK_EQ(wait, UINT32_MAX);

	/* Crash-loop guard: the boot check-in comes back 24 h of uptime after the last one. */
	memset(&sv, 0, sizeof(sv));
	sv.unconfirmed = 7;
	sv.up_since_boot_ci = OL_BOOT_GUARD_RESET_S - 1u;
	CHECK(!ol_sched_boot_allowed(&sv));
	ol_sched_init(&s, 0, &sv);
	CHECK_EQ(run(0, OL_CAR_PARKED, OL_NET_OK, NULL), -1);
	sv.up_since_boot_ci = OL_BOOT_GUARD_RESET_S;
	CHECK(ol_sched_boot_allowed(&sv));
	ol_sched_init(&s, 0, &sv);
	CHECK_EQ(run(0, OL_CAR_PARKED, OL_NET_OK, NULL), OL_WHY_BOOT);
	CHECK(ol_sched_boot_allowed(NULL));

	/* 403 survives a reset: no boot check-in, one try when the rest of the 7 days is up. */
	init_boots(0, 0);
	CHECK_EQ(run(0, OL_CAR_PARKED, OL_NET_REVOKED, NULL), OL_WHY_BOOT);
	ol_sched_save(&s, 1000, &sv);
	CHECK_EQ(sv.revoked_left_s, OL_BLOCK_REVOKED_S - 1000u);
	sv.unconfirmed = 1;
	sv.up_since_boot_ci = 0;
	ol_sched_init(&s, 0, &sv);
	CHECK_EQ(run(0, OL_CAR_PARKED, OL_NET_OK, NULL), -1);
	n = simulate(10, OL_BLOCK_REVOKED_S - 1000u, OL_CAR_PARKED, OL_NET_OK, &gap);
	CHECK_EQ(n, 0);
	CHECK_EQ(run(OL_BLOCK_REVOKED_S - 1000u, OL_CAR_PARKED, OL_NET_OK, NULL), OL_WHY_SCHEDULED);
	ol_sched_save(&s, OL_BLOCK_REVOKED_S, &sv);
	CHECK_EQ(sv.revoked_left_s, 0);
	/* 401 is not kept across a reset (importing the device and replugging must check in at once). */
	init_boots(0, 0);
	CHECK_EQ(run(0, OL_CAR_PARKED, OL_NET_UNAUTH, NULL), OL_WHY_BOOT);
	ol_sched_save(&s, 10, &sv);
	CHECK_EQ(sv.revoked_left_s, 0);

	/* 429 with an absurd Retry-After waits at most 24 h (and never wraps around). */
	init_boots(0, 0);
	set_in(0, OL_CAR_PARKED, OL_BUDGET_NORMAL);
	CHECK(ol_sched_poll(&s, &in, &why, &wait));
	ol_sched_begin(&s, &in, why);
	ol_sched_done(&s, &in, OL_NET_RATE_LIMITED, 0xFFFFFFF0u);
	ol_sched_alert(&s);
	CHECK_EQ(run(100, OL_CAR_PARKED, OL_NET_OK, &wait), -1);
	CHECK_EQ(wait, OL_RETRY_AFTER_MAX_S - 100u);
	CHECK_EQ(run(OL_RETRY_AFTER_MAX_S, OL_CAR_PARKED, OL_NET_OK, NULL), OL_WHY_ALERT);

	/* HTTPS connection failures: one 15 min retry, then (2 in a row) only the slots. */
	init_boots(0, 0);
	CHECK_EQ(run(0, OL_CAR_PARKED, OL_NET_CONN_FAIL, NULL), OL_WHY_BOOT);
	CHECK_EQ(run(900, OL_CAR_PARKED, OL_NET_CONN_FAIL, NULL), OL_WHY_RETRY);
	CHECK_EQ(run(14400, OL_CAR_PARKED, OL_NET_CONN_FAIL, NULL), OL_WHY_SCHEDULED);
	CHECK_EQ(run(14400 + 900, OL_CAR_PARKED, OL_NET_OK, &wait), -1); /* no retry */
	CHECK_EQ(wait, 14400 - 900);
	CHECK_EQ(run(2 * 14400, OL_CAR_PARKED, OL_NET_OK, NULL), OL_WHY_SCHEDULED);
	CHECK_EQ(s.conn_fails, 0);
	CHECK_EQ(run(3 * 14400, OL_CAR_PARKED, OL_NET_CONN_FAIL, NULL), OL_WHY_SCHEDULED);
	CHECK_EQ(run(3 * 14400 + 900, OL_CAR_PARKED, OL_NET_OK, NULL), OL_WHY_RETRY); /* first in a row again */
	/* An ordinary network failure in between also restarts the count. */
	init_boots(0, 0);
	CHECK_EQ(run(0, OL_CAR_PARKED, OL_NET_CONN_FAIL, NULL), OL_WHY_BOOT);
	CHECK_EQ(run(900, OL_CAR_PARKED, OL_NET_FAIL, NULL), OL_WHY_RETRY);
	CHECK_EQ(run(14400, OL_CAR_PARKED, OL_NET_CONN_FAIL, NULL), OL_WHY_SCHEDULED);
	CHECK_EQ(run(14400 + 900, OL_CAR_PARKED, OL_NET_OK, NULL), OL_WHY_RETRY);
}

/* No network (registration failed): one retry, then slots that double up to a cap (1NCE No-Harm back-off). */
static void test_no_network(void)
{
	uint32_t wait = 0, gap = 0;
	unsigned n;

	/* Asleep, 4 h slots: 0 (boot), 900 (retry), then 8 h, 16 h, 24 h (cap), 24 h ... */
	init_boots(0, 0);
	CHECK_EQ(run(0, OL_CAR_PARKED, OL_NET_NO_NETWORK, NULL), OL_WHY_BOOT);
	CHECK_EQ(s.net_fails, 1);
	CHECK_EQ(run(899, OL_CAR_PARKED, OL_NET_NO_NETWORK, NULL), -1);
	CHECK_EQ(run(900, OL_CAR_PARKED, OL_NET_NO_NETWORK, NULL), OL_WHY_RETRY);
	CHECK_EQ(s.net_fails, 2);
	CHECK_EQ(run(1800, OL_CAR_PARKED, OL_NET_NO_NETWORK, &wait), -1); /* no second retry */
	CHECK_EQ(wait, 2u * 14400u - 1800u);
	CHECK_EQ(run(2u * 14400u, OL_CAR_PARKED, OL_NET_NO_NETWORK, NULL), OL_WHY_SCHEDULED);
	CHECK_EQ(run(2u * 14400u + 900u, OL_CAR_PARKED, OL_NET_NO_NETWORK, &wait), -1); /* no retry */
	CHECK_EQ(wait, 2u * 14400u + 4u * 14400u - (2u * 14400u + 900u));
	CHECK_EQ(run(6u * 14400u, OL_CAR_PARKED, OL_NET_NO_NETWORK, NULL), OL_WHY_SCHEDULED);
	CHECK_EQ(run(6u * 14400u + 10u, OL_CAR_PARKED, OL_NET_NO_NETWORK, &wait), -1);
	CHECK_EQ(wait, OL_NO_NET_MAX_ASLEEP_S - 10u); /* 4 h x 8 capped at 24 h */
	/* Alerts still go at once (minimum gap only). */
	ol_sched_alert(&s);
	CHECK_EQ(run(6u * 14400u + 60u, OL_CAR_PARKED, OL_NET_NO_NETWORK, NULL), OL_WHY_ALERT);
	/* The network is back: normal slots again. */
	CHECK_EQ(run(6u * 14400u + 60u + OL_NO_NET_MAX_ASLEEP_S, OL_CAR_PARKED, OL_NET_OK, NULL), OL_WHY_SCHEDULED);
	CHECK_EQ(s.net_fails, 0);
	CHECK_EQ(run(6u * 14400u + 70u + OL_NO_NET_MAX_ASLEEP_S, OL_CAR_PARKED, OL_NET_OK, &wait), -1);
	CHECK_EQ(wait, 14400u - 10u);

	/* 10 days without a network while parked: 12 attempts instead of 120. */
	init_boots(0, 0);
	n = simulate(0, 10u * 86400u, OL_CAR_PARKED, OL_NET_NO_NETWORK, &gap);
	CHECK_EQ(n, 12u);
	init_boots(0, 0);
	n = simulate(0, 10u * 86400u, OL_CAR_PARKED, OL_NET_FAIL, &gap);
	CHECK_EQ(n, 120u);

	/* Any answer from the network (even an error) ends the back-off. */
	init_boots(0, 0);
	CHECK_EQ(run(0, OL_CAR_PARKED, OL_NET_NO_NETWORK, NULL), OL_WHY_BOOT);
	CHECK_EQ(run(900, OL_CAR_PARKED, OL_NET_NO_NETWORK, NULL), OL_WHY_RETRY);
	CHECK_EQ(run(2u * 14400u, OL_CAR_PARKED, OL_NET_FAIL, NULL), OL_WHY_SCHEDULED);
	CHECK_EQ(s.net_fails, 0);
	CHECK_EQ(run(2u * 14400u + 900u, OL_CAR_PARKED, OL_NET_OK, NULL), OL_WHY_RETRY); /* normal 15 min retry */

	/* Awake: the stretch stops at 1 h. 15 min slots: 0, 900 (retry), 1800, 5400, 9000 ... */
	init_boots(0, 0);
	CHECK_EQ(run(0, OL_CAR_AWAKE, OL_NET_NO_NETWORK, NULL), OL_WHY_BOOT);
	CHECK_EQ(run(900, OL_CAR_AWAKE, OL_NET_NO_NETWORK, NULL), OL_WHY_RETRY);
	CHECK_EQ(run(1799, OL_CAR_AWAKE, OL_NET_NO_NETWORK, NULL), -1);
	CHECK_EQ(run(1800, OL_CAR_AWAKE, OL_NET_NO_NETWORK, NULL), OL_WHY_AWAKE);
	CHECK_EQ(run(1810, OL_CAR_AWAKE, OL_NET_NO_NETWORK, &wait), -1);
	CHECK_EQ(wait, OL_NO_NET_MAX_AWAKE_S - 10u);
	CHECK_EQ(run(1800u + OL_NO_NET_MAX_AWAKE_S, OL_CAR_AWAKE, OL_NET_NO_NETWORK, NULL), OL_WHY_AWAKE);
	CHECK_EQ(run(1810u + OL_NO_NET_MAX_AWAKE_S, OL_CAR_AWAKE, OL_NET_NO_NETWORK, &wait), -1);
	CHECK_EQ(wait, OL_NO_NET_MAX_AWAKE_S - 10u);

	/* The car wakes after a long dead spell: the count starts over (it may have moved). */
	init_boots(0, 0);
	(void)simulate(0, 3u * 86400u, OL_CAR_PARKED, OL_NET_NO_NETWORK, &gap);
	CHECK(s.net_fails >= 4u);
	CHECK_EQ(run(3u * 86400u, OL_CAR_AWAKE, OL_NET_NO_NETWORK, NULL), OL_WHY_AWAKE); /* overdue: at once */
	CHECK_EQ(s.net_fails, 1);
	CHECK_EQ(run(3u * 86400u + 900u, OL_CAR_AWAKE, OL_NET_OK, NULL), OL_WHY_RETRY);

	/* Self-protect keeps its last upload and that upload's one retry. */
	init_boots(0, 0);
	CHECK_EQ(run(0, OL_CAR_PARKED, OL_NET_OK, NULL), OL_WHY_BOOT);
	ol_sched_protect(&s);
	CHECK_EQ(run(100, OL_CAR_PROTECT, OL_NET_NO_NETWORK, NULL), OL_WHY_PROTECT);
	CHECK_EQ(run(1000, OL_CAR_PROTECT, OL_NET_NO_NETWORK, NULL), OL_WHY_RETRY);
	n = simulate(1010, 5u * 86400u, OL_CAR_PROTECT, OL_NET_NO_NETWORK, &gap);
	CHECK_EQ(n, 0);

	/* The exhausted-budget day is already the cap; the stretch never shortens a slot. */
	init_boots(0, 0);
	s.net_fails = 5;
	set_in(0, OL_CAR_PARKED, OL_BUDGET_EXHAUSTED);
	CHECK_EQ(ol_sched_slot_interval(&s, &in), 86400);
	set_in(0, OL_CAR_PARKED, OL_BUDGET_NORMAL);
	in.upload_asleep_s = 86400;
	CHECK_EQ(ol_sched_slot_interval(&s, &in), 86400);
	s.net_fails = UINT32_MAX;
	in.upload_asleep_s = 3600;
	CHECK_EQ(ol_sched_slot_interval(&s, &in), OL_NO_NET_MAX_ASLEEP_S);
	s.net_fails = 1;
	CHECK_EQ(ol_sched_slot_interval(&s, &in), 3600);

	/* PDN kept between check-ins only while the car is awake and the next check-in is within 2 h. */
	CHECK(ol_keep_attached(OL_CAR_AWAKE, 900));
	CHECK(ol_keep_attached(OL_CAR_AWAKE, OL_KEEP_ATTACHED_MAX_S));
	CHECK(!ol_keep_attached(OL_CAR_AWAKE, OL_KEEP_ATTACHED_MAX_S + 1u));
	CHECK(!ol_keep_attached(OL_CAR_PARKED, 60));
	CHECK(!ol_keep_attached(OL_CAR_PROTECT, 60));
	CHECK(!ol_keep_attached(OL_CAR_BOOT, 60));
}

void test_sched(void)
{
	uint32_t wait = 0, gap = 0, t;
	uint8_t why;
	unsigned n;

	test_time();
	test_budget();
	test_saved();
	test_no_network();

	/* Boot check-in first, then one per asleep interval. */
	init_boots(0, 1);
	CHECK_EQ(run(0, OL_CAR_PARKED, OL_NET_OK, NULL), OL_WHY_BOOT);
	CHECK_EQ(run(10, OL_CAR_PARKED, OL_NET_OK, &wait), -1);
	CHECK_EQ(wait, 14400 - 10);
	CHECK_EQ(run(14400, OL_CAR_PARKED, OL_NET_OK, NULL), OL_WHY_SCHEDULED);
	/* Car wakes: awake interval counted from the last check-in. */
	CHECK_EQ(run(14400 + 600, OL_CAR_AWAKE, OL_NET_OK, NULL), -1);
	CHECK_EQ(run(14400 + 900, OL_CAR_AWAKE, OL_NET_OK, NULL), OL_WHY_AWAKE);
	/* Car sleeps: one flush now. */
	ol_sched_flush(&s);
	CHECK_EQ(run(14400 + 1000, OL_CAR_PARKED, OL_NET_OK, NULL), OL_WHY_SCHEDULED);
	CHECK_EQ(run(14400 + 1100, OL_CAR_PARKED, OL_NET_OK, &wait), -1);
	CHECK_EQ(wait, 14400 - 100);

	/* Crash-loop guard: no boot check-in after 3 unconfirmed boots. */
	init_boots(0, 3);
	CHECK_EQ(run(0, OL_CAR_PARKED, OL_NET_OK, &wait), -1);
	CHECK_EQ(wait, 14400);

	/* Network failure: one retry after 15 min, then the next slot. */
	init_boots(0, 0);
	CHECK_EQ(run(0, OL_CAR_PARKED, OL_NET_FAIL, NULL), OL_WHY_BOOT);
	CHECK_EQ(s.fails, 1);
	CHECK_EQ(run(899, OL_CAR_PARKED, OL_NET_FAIL, NULL), -1);
	CHECK_EQ(run(900, OL_CAR_PARKED, OL_NET_FAIL, NULL), OL_WHY_RETRY);
	CHECK_EQ(run(1800, OL_CAR_PARKED, OL_NET_FAIL, &wait), -1);
	CHECK_EQ(wait, 14400 - 1800);
	CHECK_EQ(run(14400, OL_CAR_PARKED, OL_NET_OK, NULL), OL_WHY_SCHEDULED);
	CHECK_EQ(s.fails, 0);

	/* No reconnect loop: always failing for 2 days asleep = 2 attempts per 4 h slot. */
	init_boots(0, 0);
	n = simulate(0, 2u * 86400u, OL_CAR_PARKED, OL_NET_FAIL, &gap);
	CHECK_EQ(n, 2u * 12u);
	CHECK(gap >= 900);
	/* Awake at 5 min with failures: never closer than the minimum gap. */
	init_boots(0, 0);
	g_awake = 300;
	n = simulate(0, 86400u, OL_CAR_AWAKE, OL_NET_FAIL, &gap);
	g_awake = 900;
	CHECK(gap >= 300);
	CHECK(n <= 86400u / 300u + 1u);

	/* 409 / 413: one immediate retry, then the slot. */
	init_boots(0, 0);
	CHECK_EQ(run(0, OL_CAR_PARKED, OL_NET_SEQ_CONFLICT, NULL), OL_WHY_BOOT);
	CHECK_EQ(run(0, OL_CAR_PARKED, OL_NET_SEQ_CONFLICT, NULL), OL_WHY_RETRY);
	CHECK_EQ(run(10, OL_CAR_PARKED, OL_NET_SEQ_CONFLICT, NULL), -1);
	init_boots(0, 0);
	CHECK_EQ(run(0, OL_CAR_PARKED, OL_NET_TOO_LARGE, NULL), OL_WHY_BOOT);
	CHECK(s.shrink);
	CHECK_EQ(run(0, OL_CAR_PARKED, OL_NET_OK, NULL), OL_WHY_RETRY);
	CHECK(!s.shrink);
	/* 400: smaller frames next time, no retry. */
	init_boots(0, 0);
	CHECK_EQ(run(0, OL_CAR_PARKED, OL_NET_BAD_REQUEST, NULL), OL_WHY_BOOT);
	CHECK(s.shrink);
	CHECK_EQ(run(1000, OL_CAR_PARKED, OL_NET_OK, NULL), -1);

	/* 429: the later of Retry-After and the next slot (alerts too). */
	init_boots(0, 0);
	set_in(0, OL_CAR_PARKED, OL_BUDGET_NORMAL);
	CHECK(ol_sched_poll(&s, &in, &why, &wait));
	ol_sched_begin(&s, &in, why);
	ol_sched_done(&s, &in, OL_NET_RATE_LIMITED, 20000);
	CHECK_EQ(run(14400, OL_CAR_PARKED, OL_NET_OK, &wait), -1);
	CHECK_EQ(wait, 20000 - 14400);
	ol_sched_alert(&s);
	CHECK_EQ(run(15000, OL_CAR_PARKED, OL_NET_OK, NULL), -1);
	CHECK_EQ(run(20000, OL_CAR_PARKED, OL_NET_OK, NULL), OL_WHY_ALERT);

	/* 401: one try per 24 h, also when that try fails on the network. */
	init_boots(0, 0);
	CHECK_EQ(run(0, OL_CAR_PARKED, OL_NET_UNAUTH, NULL), OL_WHY_BOOT);
	ol_sched_alert(&s);
	CHECK_EQ(run(14400, OL_CAR_PARKED, OL_NET_OK, NULL), -1);
	CHECK_EQ(run(86399, OL_CAR_PARKED, OL_NET_OK, NULL), -1);
	CHECK_EQ(run(86400, OL_CAR_PARKED, OL_NET_FAIL, NULL), OL_WHY_SCHEDULED);
	CHECK_EQ(run(86400 + 900, OL_CAR_PARKED, OL_NET_OK, NULL), -1);
	CHECK_EQ(run(2u * 86400u - 1u, OL_CAR_PARKED, OL_NET_OK, NULL), -1);
	CHECK_EQ(run(2u * 86400u, OL_CAR_PARKED, OL_NET_OK, NULL), OL_WHY_SCHEDULED);
	CHECK_EQ(s.block, OL_BLOCK_NONE);
	/* 403: one try per 7 days. */
	init_boots(0, 0);
	CHECK_EQ(run(0, OL_CAR_PARKED, OL_NET_REVOKED, NULL), OL_WHY_BOOT);
	n = simulate(10, 7u * 86400u, OL_CAR_PARKED, OL_NET_REVOKED, &gap);
	CHECK_EQ(n, 0);
	CHECK_EQ(run(7u * 86400u, OL_CAR_PARKED, OL_NET_REVOKED, NULL), OL_WHY_SCHEDULED);
	n = simulate(7u * 86400u + 10u, 14u * 86400u, OL_CAR_PARKED, OL_NET_REVOKED, &gap);
	CHECK_EQ(n, 0);

	/* Self-protect: the last upload, its one retry, then nothing. */
	init_boots(0, 0);
	CHECK_EQ(run(0, OL_CAR_PARKED, OL_NET_OK, NULL), OL_WHY_BOOT);
	ol_sched_protect(&s);
	ol_sched_alert(&s);
	CHECK_EQ(run(100, OL_CAR_PROTECT, OL_NET_FAIL, NULL), OL_WHY_PROTECT);
	CHECK_EQ(run(1000, OL_CAR_PROTECT, OL_NET_FAIL, NULL), OL_WHY_RETRY);
	n = simulate(1010, 5u * 86400u, OL_CAR_PROTECT, OL_NET_OK, &gap);
	CHECK_EQ(n, 0);
	set_in(5u * 86400u, OL_CAR_PROTECT, OL_BUDGET_NORMAL);
	CHECK(!ol_sched_poll(&s, &in, &why, &wait));
	CHECK_EQ(wait, UINT32_MAX);
	/* Leaving protect: routine uploads resume (the slot is long overdue). */
	CHECK_EQ(run(5u * 86400u + 10u, OL_CAR_PARKED, OL_NET_OK, NULL), OL_WHY_SCHEDULED);

	/* Alerts go at once, but never closer than the minimum gap. */
	init_boots(0, 0);
	CHECK_EQ(run(0, OL_CAR_PARKED, OL_NET_OK, NULL), OL_WHY_BOOT);
	ol_sched_alert(&s);
	CHECK_EQ(run(30, OL_CAR_PARKED, OL_NET_OK, &wait), -1);
	CHECK_EQ(wait, 30);
	CHECK_EQ(run(60, OL_CAR_PARKED, OL_NET_OK, NULL), OL_WHY_ALERT);

	/* Data saver and exhausted budget. */
	init_boots(0, 0);
	set_in(0, OL_CAR_AWAKE, OL_BUDGET_SAVER);
	CHECK_EQ(ol_sched_interval(&in), 3600);
	in.car = OL_CAR_PARKED;
	CHECK_EQ(ol_sched_interval(&in), 21600);
	in.upload_asleep_s = 43200;
	CHECK_EQ(ol_sched_interval(&in), 43200);
	in.budget = OL_BUDGET_EXHAUSTED;
	CHECK_EQ(ol_sched_interval(&in), 86400);
	in.car = OL_CAR_AWAKE;
	CHECK_EQ(ol_sched_interval(&in), 86400);
	/* Exhausted: flush suppressed, alerts still go. */
	init_boots(0, 2);
	set_in(0, OL_CAR_PARKED, OL_BUDGET_EXHAUSTED);
	CHECK(ol_sched_poll(&s, &in, &why, &wait));
	CHECK_EQ(why, OL_WHY_BOOT);
	ol_sched_begin(&s, &in, why);
	ol_sched_done(&s, &in, OL_NET_OK, 0);
	ol_sched_flush(&s);
	set_in(600, OL_CAR_PARKED, OL_BUDGET_EXHAUSTED);
	CHECK(!ol_sched_poll(&s, &in, &why, &wait));
	CHECK_EQ(wait, 86400 - 600);
	ol_sched_alert(&s);
	CHECK(ol_sched_poll(&s, &in, &why, &wait));
	CHECK_EQ(why, OL_WHY_ALERT);

	/* Interval floor even with a nonsense setting. */
	set_in(0, OL_CAR_AWAKE, OL_BUDGET_NORMAL);
	in.upload_awake_s = 1;
	CHECK_EQ(ol_sched_interval(&in), OL_MIN_CHECKIN_GAP_S);

	/* Uptime wrap: scheduling keeps working across 2^32. */
	init_boots(0xFFFFFF00u, 0);
	CHECK_EQ(run(0xFFFFFF00u, OL_CAR_PARKED, OL_NET_OK, NULL), OL_WHY_BOOT);
	t = 0xFFFFFF00u + 14400u; /* wraps */
	CHECK_EQ(run(t - 10u, OL_CAR_PARKED, OL_NET_OK, NULL), -1);
	CHECK_EQ(run(t, OL_CAR_PARKED, OL_NET_OK, NULL), OL_WHY_SCHEDULED);
}
