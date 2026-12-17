#include "ol_sched.h"

#include "ol_time.h"

/* Awake check-ins stay within the keep-attached window in data saver and in the no-network back-off. */
OL_STATIC_ASSERT(OL_SAVER_AWAKE_MIN_S <= OL_KEEP_ATTACHED_MAX_S, saver_awake_within_keep_attached);
OL_STATIC_ASSERT(OL_NO_NET_MAX_AWAKE_S <= OL_KEEP_ATTACHED_MAX_S, no_net_awake_within_keep_attached);
OL_STATIC_ASSERT(OL_NO_NET_FAILS_NO_RETRY >= 1u, no_net_fails_no_retry_min);

/* ---------------- Budget ---------------- */

void ol_budget_init(ol_budget_t *b)
{
	b->month_id = 0;
	b->bytes = 0;
}

/* budget_kb x the elapsed fraction of the month, in bytes. */
static uint64_t pace_bytes(uint32_t unix_now, uint32_t budget_kb)
{
	uint32_t start, len;

	ol_month_bounds(unix_now, &start, &len);
	return ((uint64_t)budget_kb * 1000u * (uint64_t)(unix_now - start)) / (uint64_t)len;
}

static void budget_roll(ol_budget_t *b, uint32_t unix_now, uint32_t budget_kb)
{
	uint32_t id;

	if (unix_now == 0) {
		return; /* clock not set: keep counting into the current month */
	}
	id = ol_month_id(unix_now);
	if (b->month_id == 0) {
		/* First time the clock is known: adopt this month. What was counted
		 * without a clock may span several months, so at most this month's
		 * pace of it is kept. */
		uint64_t cap = pace_bytes(unix_now, budget_kb);

		b->month_id = id;
		if ((uint64_t)b->bytes > cap) {
			b->bytes = (uint32_t)cap;
		}
	} else if (id != b->month_id) {
		b->month_id = id;
		b->bytes = 0;
	}
}

void ol_budget_add(ol_budget_t *b, uint32_t unix_now, uint32_t bytes, uint32_t budget_kb)
{
	budget_roll(b, unix_now, budget_kb);
	b->bytes = (b->bytes > UINT32_MAX - bytes) ? UINT32_MAX : b->bytes + bytes;
}

uint32_t ol_budget_kb(const ol_budget_t *b)
{
	return b->bytes / 1000u;
}

ol_budget_state_t ol_budget_state(ol_budget_t *b, uint32_t unix_now, uint32_t budget_kb)
{
	uint32_t used_kb, start, len;
	uint64_t pace;

	budget_roll(b, unix_now, budget_kb);
	used_kb = ol_budget_kb(b);
	if (used_kb >= budget_kb) {
		return OL_BUDGET_EXHAUSTED;
	}
	if (unix_now == 0) {
		return OL_BUDGET_NORMAL; /* pace unknown without a clock */
	}
	ol_month_bounds(unix_now, &start, &len);
	pace = ((uint64_t)budget_kb * (uint64_t)(unix_now - start)) / (uint64_t)len;
	if ((uint64_t)used_kb > pace + OL_SAVER_SLACK_KB) {
		return OL_BUDGET_SAVER;
	}
	return OL_BUDGET_NORMAL;
}

/* ---------------- Scheduler ---------------- */

bool ol_sched_boot_allowed(const ol_sched_saved_t *saved)
{
	return saved == NULL || saved->unconfirmed < OL_BOOT_CHECKIN_MAX_UNCONFIRMED ||
	       saved->up_since_boot_ci >= OL_BOOT_GUARD_RESET_S;
}

void ol_sched_init(ol_sched_t *s, uint32_t now_up, const ol_sched_saved_t *saved)
{
	const bool boot_ok = ol_sched_boot_allowed(saved);

	s->base_up = now_up;
	s->last_attempt_up = now_up;
	s->any_attempt = false;
	s->boot_pending = boot_ok;
	s->flush_pending = false;
	s->protect_pending = false;
	s->alert_pending = false;
	s->retry_pending = false;
	s->retry_immediate = false;
	s->retry_at_up = 0;
	s->retry_spent = false;
	s->not_before_set = false;
	s->not_before_up = 0;
	s->block = OL_BLOCK_NONE;
	s->block_until_up = 0;
	s->fails = 0;
	s->shrink = false;
	s->last_car = OL_CAR_BOOT;
	s->conn_fails = 0;
	s->net_fails = 0;
	/* Booting straight into PROTECT in a crash loop counts as "already done". */
	s->protect_done = saved != NULL && (saved->protect_done || !boot_ok);
	if (saved != NULL && saved->revoked_left_s > 0u) {
		/* 403 survives a reset: the rest of the 7 days (time switched off not counted). */
		s->block = OL_BLOCK_REVOKED;
		s->block_until_up = now_up + ol_min_u32(saved->revoked_left_s, OL_BLOCK_REVOKED_S);
	}
}

void ol_sched_save(const ol_sched_t *s, uint32_t now_up, ol_sched_saved_t *out)
{
	out->protect_done = s->protect_done;
	out->revoked_left_s = 0;
	if (s->block == OL_BLOCK_REVOKED && !ol_time_reached(now_up, s->block_until_up)) {
		out->revoked_left_s = s->block_until_up - now_up;
	}
}

void ol_sched_flush(ol_sched_t *s)
{
	s->flush_pending = true;
}

void ol_sched_protect(ol_sched_t *s)
{
	if (!s->protect_done) {
		s->protect_pending = true;
	}
}

void ol_sched_alert(ol_sched_t *s)
{
	s->alert_pending = true;
}

uint32_t ol_sched_interval(const ol_sched_in_t *in)
{
	uint32_t iv;

	if (in->budget == OL_BUDGET_EXHAUSTED) {
		return OL_EXHAUSTED_INTERVAL_S;
	}
	if (in->car == OL_CAR_AWAKE) {
		iv = in->upload_awake_s;
		if (in->budget == OL_BUDGET_SAVER) {
			iv = ol_max_u32(iv, OL_SAVER_AWAKE_MIN_S);
		}
	} else {
		iv = in->upload_asleep_s;
		if (in->budget == OL_BUDGET_SAVER) {
			iv = ol_max_u32(iv, OL_SAVER_ASLEEP_MIN_S);
		}
	}
	/* Never below the minimum gap, whatever the caller passes. */
	return ol_max_u32(iv, OL_MIN_CHECKIN_GAP_S);
}

uint32_t ol_sched_slot_interval(const ol_sched_t *s, const ol_sched_in_t *in)
{
	const uint32_t iv = ol_sched_interval(in);
	uint32_t cap, shift;
	uint64_t v;

	if (s->net_fails < OL_NO_NET_FAILS_NO_RETRY) {
		return iv;
	}
	/* No network for a while: double per failure, capped; never shorter than normal. */
	cap = (in->car == OL_CAR_AWAKE) ? OL_NO_NET_MAX_AWAKE_S : OL_NO_NET_MAX_ASLEEP_S;
	shift = ol_min_u32(s->net_fails - 1u, OL_NO_NET_MAX_SHIFT);
	v = (uint64_t)iv << shift;
	if (v > (uint64_t)cap) {
		v = cap;
	}
	return ol_max_u32(iv, (uint32_t)v);
}

bool ol_keep_attached(ol_car_state_t car, uint32_t next_checkin_s)
{
	return car == OL_CAR_AWAKE && next_checkin_s <= OL_KEEP_ATTACHED_MAX_S;
}

#define OL_MAX_CAND 6

typedef struct {
	size_t n;
	uint32_t at[OL_MAX_CAND];
	uint8_t why[OL_MAX_CAND]; /* in priority order: first = most important */
} ol_cands_t;

static void consider(ol_cands_t *c, uint32_t at, uint8_t why)
{
	if (c->n < OL_MAX_CAND) {
		c->at[c->n] = at;
		c->why[c->n] = why;
		c->n++;
	}
}

static uint32_t later(uint32_t a, uint32_t b)
{
	return ol_time_reached(a, b) ? a : b;
}

bool ol_sched_poll(ol_sched_t *s, const ol_sched_in_t *in, uint8_t *why, uint32_t *wait_s)
{
	const uint32_t now = in->now_up;
	ol_cands_t c;
	uint32_t due;
	size_t i;
	bool immediate = false;

	c.n = 0;
	if (in->car == OL_CAR_AWAKE && s->last_car != OL_CAR_AWAKE) {
		s->net_fails = 0; /* the car woke: it may leave the dead spot, so the back-off starts over */
	}
	s->last_car = in->car;
	if (in->car != OL_CAR_PROTECT) {
		s->protect_pending = false;
	}
	if (in->car == OL_CAR_PARKED || in->car == OL_CAR_AWAKE) {
		s->protect_done = false; /* out of PROTECT: a later one gets its last upload again */
	}

	if (in->car == OL_CAR_PROTECT) {
		/* Only the last upload (and its one retry). No routine, alert or boot check-ins. */
		s->boot_pending = false;
		s->alert_pending = false;
		s->flush_pending = false;
		if (s->block != OL_BLOCK_NONE || s->protect_done) {
			s->protect_pending = false;
		}
		if (s->protect_pending) {
			consider(&c, now, OL_WHY_PROTECT);
		}
		if (s->retry_pending && s->block == OL_BLOCK_NONE) {
			consider(&c, s->retry_at_up, OL_WHY_RETRY);
			immediate = s->retry_immediate;
		}
	} else if (s->block != OL_BLOCK_NONE) {
		/* 401 / 403: a single routine try when the block period ends. */
		consider(&c, s->block_until_up, OL_WHY_SCHEDULED);
	} else {
		if (s->alert_pending) {
			consider(&c, now, OL_WHY_ALERT);
		}
		if (s->boot_pending) {
			consider(&c, now, OL_WHY_BOOT);
		}
		if (s->retry_pending) {
			consider(&c, s->retry_at_up, OL_WHY_RETRY);
			immediate = s->retry_immediate;
		}
		if (s->flush_pending && in->budget != OL_BUDGET_EXHAUSTED) {
			consider(&c, now, OL_WHY_SCHEDULED);
		}
		consider(&c, s->base_up + ol_sched_slot_interval(s, in),
			 in->car == OL_CAR_AWAKE ? OL_WHY_AWAKE : OL_WHY_SCHEDULED);
	}

	if (c.n == 0u) {
		*wait_s = UINT32_MAX;
		return false;
	}
	/* Earliest due time over all candidates. */
	due = c.at[0];
	for (i = 1; i < c.n; i++) {
		if ((int32_t)(c.at[i] - due) < 0) {
			due = c.at[i];
		}
	}
	/* Floors: minimum gap (not for the one immediate 409/413 retry) and 429 Retry-After. */
	if (s->any_attempt && !(immediate && ol_time_reached(now, s->retry_at_up))) {
		due = later(due, s->last_attempt_up + OL_MIN_CHECKIN_GAP_S);
	}
	if (s->not_before_set) {
		due = later(due, s->not_before_up);
	}
	if (!ol_time_reached(now, due)) {
		*wait_s = due - now;
		return false;
	}
	/* Due: report the most important reason that is due now. */
	for (i = 0; i < c.n; i++) {
		if (ol_time_reached(now, c.at[i])) {
			*why = c.why[i];
			*wait_s = 0;
			return true;
		}
	}
	*why = c.why[0];
	*wait_s = 0;
	return true;
}

void ol_sched_begin(ol_sched_t *s, const ol_sched_in_t *in, uint8_t why)
{
	const uint32_t now = in->now_up;

	s->last_attempt_up = now;
	s->any_attempt = true;
	/* While blocked, this is the period's single try: the next one is a full
	 * period away whatever the result (no retry, no loop). */
	if (s->block == OL_BLOCK_UNAUTH) {
		s->block_until_up = now + OL_BLOCK_UNAUTH_S;
	} else if (s->block == OL_BLOCK_REVOKED) {
		s->block_until_up = now + OL_BLOCK_REVOKED_S;
	}
	if (why != OL_WHY_RETRY) {
		/* A new slot: the interval restarts and it gets its own single retry. */
		s->base_up = now;
		s->retry_spent = false;
	}
	if (why == OL_WHY_PROTECT) {
		s->protect_done = true; /* the caller persists this before the radio goes on */
	}
	s->retry_pending = false;
	s->retry_immediate = false;
	/* One check-in carries everything that is pending. */
	s->boot_pending = false;
	s->flush_pending = false;
	s->alert_pending = false;
	s->protect_pending = false;
	if (s->not_before_set && ol_time_reached(now, s->not_before_up)) {
		s->not_before_set = false;
	}
}

static void arm_retry(ol_sched_t *s, uint32_t at, bool immediate)
{
	if (s->retry_spent) {
		return; /* never more than one retry per slot */
	}
	s->retry_pending = true;
	s->retry_immediate = immediate;
	s->retry_at_up = at;
	s->retry_spent = true;
}

void ol_sched_done(ol_sched_t *s, const ol_sched_in_t *in, ol_net_result_t res, uint32_t retry_after_s)
{
	const uint32_t now = in->now_up;

	if (res != OL_NET_CONN_FAIL) {
		s->conn_fails = 0;
	}
	if (res != OL_NET_NO_NETWORK) {
		s->net_fails = 0; /* the network answered (even with an error) */
	}
	if (res == OL_NET_OK) {
		s->fails = 0;
		s->block = OL_BLOCK_NONE;
		s->retry_pending = false;
		s->retry_immediate = false;
		s->shrink = false;
		s->not_before_set = false;
		return;
	}
	if (s->fails < UINT32_MAX) {
		s->fails++;
	}
	switch (res) {
	case OL_NET_FAIL:
		arm_retry(s, now + OL_RETRY_AFTER_FAIL_S, false);
		break;
	case OL_NET_BAD_REQUEST:
		s->shrink = true; /* smaller frames at the next slot, no immediate retry */
		break;
	case OL_NET_UNAUTH:
		s->block = OL_BLOCK_UNAUTH;
		s->block_until_up = now + OL_BLOCK_UNAUTH_S;
		s->retry_pending = false;
		break;
	case OL_NET_REVOKED:
		s->block = OL_BLOCK_REVOKED;
		s->block_until_up = now + OL_BLOCK_REVOKED_S;
		s->retry_pending = false;
		break;
	case OL_NET_SEQ_CONFLICT:
		arm_retry(s, now, true);
		break;
	case OL_NET_TOO_LARGE:
		s->shrink = true;
		arm_retry(s, now, true);
		break;
	case OL_NET_RATE_LIMITED:
		s->not_before_set = true;
		s->not_before_up = now + ol_min_u32(retry_after_s, OL_RETRY_AFTER_MAX_S);
		s->retry_pending = false;
		break;
	case OL_NET_CONN_FAIL:
		/* Each failed HTTPS connection still costs a handshake's worth of data:
		 * after a few in a row (for example a server certificate the device
		 * does not trust) only the scheduled slots try again. */
		if (s->conn_fails < UINT32_MAX) {
			s->conn_fails++;
		}
		if (s->conn_fails < OL_CONN_FAILS_NO_RETRY) {
			arm_retry(s, now + OL_RETRY_AFTER_FAIL_S, false);
		}
		break;
	case OL_NET_NO_NETWORK:
		/* No registration (no coverage, SIM blocked, wrong APN): one 15 min retry,
		 * then only the slots, which ol_sched_slot_interval stretches. */
		if (s->net_fails < UINT32_MAX) {
			s->net_fails++;
		}
		if (s->net_fails < OL_NO_NET_FAILS_NO_RETRY) {
			arm_retry(s, now + OL_RETRY_AFTER_FAIL_S, false);
		}
		break;
	default:
		arm_retry(s, now + OL_RETRY_AFTER_FAIL_S, false);
		break;
	}
}
