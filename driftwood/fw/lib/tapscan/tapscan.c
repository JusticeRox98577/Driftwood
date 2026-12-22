/* Tap discovery. See include/tapscan.h. */
#include "tapscan.h"

#include <string.h>

#define MAX_PULSES 2048

static const uint32_t serial_rates[] = {
	1200, 2400, 4800, 9600, 10417, 19200, 20000, 33333, 38400, 57600, 83333, 100000, 115200,
	125000, 250000, 500000, 1000000,
};

const uint32_t tap_can_rates[] = {500000, 250000, 125000, 1000000, 83333, 100000, 50000, 33333};
const size_t tap_can_rates_n = sizeof(tap_can_rates) / sizeof(tap_can_rates[0]);

/* the nearest usual rate, if it is within 5 % */
uint32_t tap_snap_rate(uint32_t bps)
{
	uint32_t best = bps, best_d = UINT32_MAX;

	for (size_t i = 0; i < sizeof(serial_rates) / sizeof(serial_rates[0]); i++) {
		uint32_t r = serial_rates[i];
		uint32_t d = bps > r ? bps - r : r - bps;

		if ((uint64_t)d * 100u <= (uint64_t)r * 5u && d < best_d) {
			best = r;
			best_d = d;
		}
	}
	return best;
}

static uint32_t to_ns(const struct tap_capture *c, uint32_t ticks)
{
	return (uint32_t)(((uint64_t)ticks * 1000000000ull) / c->hz);
}

uint8_t tap_level_at(const struct tap_capture *c, uint32_t t)
{
	/* number of edges at or before t */
	size_t lo = 0, hi = c->n;

	while (lo < hi) {
		size_t mid = (lo + hi) / 2;

		if (c->t[mid] <= t) {
			lo = mid + 1;
		} else {
			hi = mid;
		}
	}
	return (uint8_t)((c->start_level ^ (lo & 1u)) & 1u);
}

/* the level held during interval i: i = 0 is before the first edge, i = n after the last */
static uint8_t level_of(const struct tap_capture *c, size_t i)
{
	return (uint8_t)((c->start_level ^ (i & 1u)) & 1u);
}

static void sort_u32(uint32_t *a, size_t n)
{
	/* shell sort: small, no recursion, fine for a couple of thousand values */
	static const size_t gaps[] = {701, 301, 132, 57, 23, 10, 4, 1};

	for (size_t g = 0; g < sizeof(gaps) / sizeof(gaps[0]); g++) {
		size_t gap = gaps[g];

		for (size_t i = gap; i < n; i++) {
			uint32_t v = a[i];
			size_t j = i;

			for (; j >= gap && a[j - gap] > v; j -= gap) {
				a[j] = a[j - gap];
			}
			a[j] = v;
		}
	}
}

/* shortest pulse width that repeats: the bit time of a serial line */
static uint32_t find_unit(const uint32_t *d, size_t n)
{
	static uint32_t s[MAX_PULSES];
	size_t need = n / 50 > 3 ? n / 50 : 3;

	memcpy(s, d, n * sizeof(uint32_t));
	sort_u32(s, n);
	for (size_t i = 0; i < n; i++) {
		size_t j = i;

		if (s[i] == 0) {
			continue;
		}
		while (j < n && (uint64_t)s[j] * 100u <= (uint64_t)s[i] * 130u) {
			j++;
		}
		if (j - i >= need) {
			return s[i + (j - i) / 2]; /* median of the cluster */
		}
	}
	return 0;
}

/* d rounded to a whole number of units, and whether it is within 30 % of a unit of that */
static uint32_t units(uint32_t d, uint32_t unit, bool *fits)
{
	uint32_t k = (d + unit / 2) / unit;
	uint32_t err = d > k * unit ? d - k * unit : k * unit - d;

	*fits = k >= 1 && (uint64_t)err * 100u <= (uint64_t)unit * 30u;
	return k;
}

static bool check_pwm(const uint32_t *d, size_t n, const struct tap_capture *c, struct tap_line_result *r)
{
	uint64_t sum = 0, high = 0;
	uint32_t pmin = UINT32_MAX, pmax = 0;
	size_t periods = 0;

	if (n < 6) {
		return false;
	}
	/* pulses 1..n-? are complete; pair them (a high and a low) into periods */
	for (size_t i = 0; i + 1 < n; i += 2) {
		uint32_t p = d[i] + d[i + 1];

		pmin = p < pmin ? p : pmin;
		pmax = p > pmax ? p : pmax;
		sum += p;
		/* pulse i lies in interval i + 1 */
		high += level_of(c, i + 1) ? d[i] : d[i + 1];
		periods++;
	}
	if (!periods || !pmin) {
		return false;
	}
	uint64_t mean = sum / periods;

	if ((uint64_t)(pmax - pmin) * 100u > mean * 10u) {
		return false; /* period varies more than 10 % */
	}
	r->kind = TAP_K_PWM;
	r->rate = mean ? (uint32_t)(1000000000ull / mean) : 0;
	r->duty_pct = (uint8_t)(high * 100u / sum);
	r->confidence = 100;
	return true;
}

void tap_analyze(const struct tap_capture *c, struct tap_line_result *r)
{
	static uint32_t d[MAX_PULSES];
	size_t np = 0;
	uint32_t longest = 0;
	uint8_t longest_level = c->start_level;

	memset(r, 0, sizeof(*r));
	r->edges = (uint32_t)c->n;
	r->idle_high = c->start_level;

	if (c->n == 0) {
		r->kind = c->start_level ? TAP_K_STATIC_HIGH : TAP_K_STATIC_LOW;
		r->confidence = 100;
		return;
	}

	/* idle level = the level of the longest quiet interval, ends of the window included */
	for (size_t i = 0; i <= c->n; i++) {
		uint32_t a = i ? c->t[i - 1] : 0;
		uint32_t b = i < c->n ? c->t[i] : c->len;
		uint32_t len = b > a ? b - a : 0;

		if (len > longest) {
			longest = len;
			longest_level = level_of(c, i);
		}
	}
	r->idle_high = longest_level;

	/* complete pulses, in ns */
	for (size_t i = 0; i + 1 < c->n && np < MAX_PULSES; i++) {
		d[np++] = to_ns(c, c->t[i + 1] - c->t[i]);
	}
	if (np < 4) {
		r->kind = TAP_K_UNKNOWN;
		return;
	}

	uint32_t unit = find_unit(d, np);

	r->unit_ns = unit;
	if (unit && unit < 4000) {
		/* < 4 us: shorter than the card can time with an interrupt per edge */
		r->kind = TAP_K_FAST;
		r->rate = tap_snap_rate((uint32_t)(1000000000ull / unit));
		return;
	}
	if (check_pwm(d, np, c, r)) {
		return;
	}
	if (!unit) {
		r->kind = TAP_K_UNKNOWN;
		return;
	}

	/* serial: every pulse is a whole number of bits, except gaps between bytes (idle level, long) */
	size_t ok = 0, counted = 0, run = 0;
	uint64_t ok_ns = 0, ok_bits = 0;
	bool after_break = false;

	for (size_t i = 0; i < np; i++) {
		uint8_t lvl = level_of(c, i + 1);
		bool fits;
		uint32_t k = units(d[i], unit, &fits);

		if (lvl == r->idle_high && k > 10) {
			run = 0;
			after_break = false;
			continue; /* idle gap */
		}
		if (lvl != r->idle_high && k >= 11) {
			after_break = true; /* LIN break: 13+ dominant bits */
			run = 0;
			continue;
		}
		counted++;
		if (fits && k <= 10) {
			ok++;
			ok_ns += d[i];
			ok_bits += k;
		}
		/* LIN: break, delimiter (1-4 bits), then the 0x55 sync = 9 single-bit pulses from the start bit */
		if (after_break) {
			if (fits && k == 1) {
				if (++run >= 8) {
					r->lin_break = 1;
					after_break = false;
				}
			} else if (run > 0 || lvl != r->idle_high || k > 4) {
				after_break = false;
				run = 0;
			}
		}
	}
	r->confidence = counted ? (uint8_t)(ok * 100u / counted) : 0;
	if (r->confidence >= 80) {
		r->kind = r->lin_break ? TAP_K_LIN : TAP_K_UART;
		/* over all the bits: a late interrupt on one edge makes one pulse longer and the next one shorter, so
		 * this is much closer than the length of a single bit (19200 and 20000 are 4 % apart) */
		r->rate = tap_snap_rate((uint32_t)((1000000000ull * ok_bits + ok_ns / 2) / ok_ns));
	} else {
		r->kind = TAP_K_UNKNOWN;
	}
}

int tap_uart_decode(const struct tap_capture *c, uint32_t baud, bool idle_high, uint8_t *out, size_t cap,
		    uint32_t *framing)
{
	uint64_t bit; /* ticks per bit, 24.8 fixed point */
	uint8_t idle = idle_high ? 1 : 0;
	size_t e = 0;
	int count = 0;

	if (framing) {
		*framing = 0;
	}
	if (!baud || !c->hz) {
		return 0;
	}
	bit = ((uint64_t)c->hz << 8) / baud;
	while (e < c->n && (size_t)count < cap) {
		uint32_t t0 = c->t[e];

		/* a start bit begins on an edge from idle to active */
		if (tap_level_at(c, t0) == idle) {
			e++;
			continue;
		}
		uint64_t stop_at = ((uint64_t)t0 << 8) + bit * 19 / 2; /* middle of the stop bit */

		if ((stop_at >> 8) > c->len) {
			break; /* byte runs past the window */
		}
		uint8_t v = 0;

		for (int b = 0; b < 8; b++) {
			uint32_t ts = (uint32_t)((((uint64_t)t0 << 8) + bit * (uint64_t)(2 * b + 3) / 2) >> 8);
			uint8_t l = tap_level_at(c, ts) ^ (uint8_t)(idle ^ 1u);

			v |= (uint8_t)(l << b);
		}
		if (tap_level_at(c, (uint32_t)(stop_at >> 8)) == idle) {
			out[count++] = v;
		} else if (framing) {
			(*framing)++;
		}
		/* next start bit: first edge after the middle of the stop bit */
		while (e < c->n && c->t[e] <= (uint32_t)(stop_at >> 8)) {
			e++;
		}
	}
	return count;
}

int tap_can_best(const struct tap_can_try *t, size_t n)
{
	int best = -1;
	int64_t best_score = 0;

	for (size_t i = 0; i < n; i++) {
		/* a wrong bit rate gives error frames and no good frames */
		int64_t score = (int64_t)t[i].frames * 4 - (int64_t)t[i].errors;

		if (t[i].frames > 0 && score > best_score) {
			best_score = score;
			best = (int)i;
		}
	}
	return best;
}

void tap_seen_init(struct tap_seen *s)
{
	memset(s, 0, sizeof(*s));
}

static uint32_t crc32_tail(const uint8_t *p, uint8_t len)
{
	uint32_t c = 0xFFFFFFFFu;

	for (uint8_t i = 8; i < len; i++) {
		c ^= p[i];
		for (int b = 0; b < 8; b++) {
			c = (c & 1u) ? (c >> 1) ^ 0xEDB88320u : c >> 1;
		}
	}
	return ~c;
}

bool tap_seen_changed(struct tap_seen *s, uint32_t id, const uint8_t *data, uint8_t len)
{
	uint8_t head = len < 8 ? len : 8;
	uint32_t tail = crc32_tail(data, len);

	for (size_t i = 0; i < s->n; i++) {
		if (s->id[i] != id) {
			continue;
		}
		bool same = s->len[i] == len && memcmp(s->data[i], data, head) == 0 && s->crc[i] == tail;

		if (!same) {
			s->len[i] = len;
			memcpy(s->data[i], data, head);
			s->crc[i] = tail;
		}
		return !same;
	}
	if (s->n < TAP_SEEN_MAX) {
		s->id[s->n] = id;
		s->len[s->n] = len;
		memcpy(s->data[s->n], data, head);
		s->crc[s->n] = tail;
		s->n++;
	}
	return true;
}
