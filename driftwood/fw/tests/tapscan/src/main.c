/* Tap discovery: synthetic waveforms in, classification out. */
#include <zephyr/ztest.h>
#include <string.h>

#include "tapscan.h"

#define HZ 64000000u

static uint32_t edges[4096];

/* waveform builder: append `bits` bit times at `level` */
struct wave {
	struct tap_capture c;
	uint8_t level;
	uint64_t now; /* ticks, 16.16 fixed point */
	uint64_t bit;
	uint32_t jitter; /* ticks, alternating +/- on each edge */
};

static void w_init(struct wave *w, uint32_t baud, uint8_t idle)
{
	memset(w, 0, sizeof(*w));
	w->c.hz = HZ;
	w->c.start_level = idle;
	w->c.t = edges;
	w->level = idle;
	w->bit = ((uint64_t)HZ << 16) / baud;
}

static void w_hold(struct wave *w, uint8_t level, uint32_t bits)
{
	if (level != w->level) {
		uint32_t t = (uint32_t)(w->now >> 16);

		if (w->jitter) {
			t += (w->c.n & 1) ? w->jitter : 0;
		}
		edges[w->c.n++] = t;
		w->level = level;
	}
	w->now += w->bit * bits;
}

static void w_byte(struct wave *w, uint8_t v, uint8_t idle)
{
	w_hold(w, idle ^ 1, 1); /* start */
	for (int b = 0; b < 8; b++) {
		w_hold(w, ((v >> b) & 1) ^ (idle ^ 1), 1);
	}
	w_hold(w, idle, 1); /* stop */
}

static void w_end(struct wave *w, uint32_t idle_bits)
{
	w_hold(w, w->level, idle_bits);
	w->c.len = (uint32_t)(w->now >> 16);
}

ZTEST(tapscan, test_static)
{
	struct tap_capture c = {.hz = HZ, .len = HZ / 2, .start_level = 1, .t = edges, .n = 0};
	struct tap_line_result r;

	tap_analyze(&c, &r);
	zassert_equal(r.kind, TAP_K_STATIC_HIGH);
	c.start_level = 0;
	tap_analyze(&c, &r);
	zassert_equal(r.kind, TAP_K_STATIC_LOW);
}

ZTEST(tapscan, test_uart_19200)
{
	static const uint8_t msg[] = "touch 12,345 \x00\xFF\x55\xAA";
	struct wave w;
	struct tap_line_result r;
	uint8_t out[96];
	uint32_t framing;

	w_init(&w, 19200, 1);
	w.jitter = 64 * 2; /* 2 us of interrupt latency on every other edge */
	w_hold(&w, 1, 30);
	for (int rep = 0; rep < 4; rep++) {
		for (size_t i = 0; i < sizeof(msg) - 1; i++) {
			w_byte(&w, msg[i], 1);
		}
		w_hold(&w, 1, 40);
	}
	w_end(&w, 50);
	tap_analyze(&w.c, &r);
	zassert_equal(r.kind, TAP_K_UART, "kind %d conf %d", r.kind, r.confidence);
	zassert_equal(r.rate, 19200, "rate %u", r.rate);
	zassert_true(r.idle_high);
	zassert_false(r.lin_break);

	int n = tap_uart_decode(&w.c, r.rate, r.idle_high, out, sizeof(out), &framing);

	zassert_equal(n, 4 * (int)(sizeof(msg) - 1), "decoded %d", n);
	zassert_mem_equal(out, msg, sizeof(msg) - 1);
	zassert_equal(framing, 0);
}

ZTEST(tapscan, test_uart_20000_is_not_19200)
{
	struct wave w;
	struct tap_line_result r;

	/* clean edges: 2 us of jitter on the shortest pulse would read as 20833 and hide the wrong answer */
	w_init(&w, 20000, 1);
	w_hold(&w, 1, 30);
	for (int i = 0; i < 40; i++) {
		w_byte(&w, (uint8_t)(i * 37 + 5), 1);
	}
	w_end(&w, 50);
	tap_analyze(&w.c, &r);
	zassert_equal(r.kind, TAP_K_UART);
	zassert_equal(r.rate, 20000, "rate %u", r.rate);
}

ZTEST(tapscan, test_uart_inverted)
{
	struct wave w;
	struct tap_line_result r;
	uint8_t out[16];

	w_init(&w, 9600, 0);
	w_hold(&w, 0, 20);
	for (int i = 0; i < 12; i++) {
		w_byte(&w, (uint8_t)(0x30 + i), 0);
	}
	w_end(&w, 30);
	tap_analyze(&w.c, &r);
	zassert_equal(r.kind, TAP_K_UART);
	zassert_equal(r.rate, 9600);
	zassert_false(r.idle_high);
	zassert_equal(tap_uart_decode(&w.c, 9600, false, out, sizeof(out), NULL), 12);
	zassert_equal(out[0], 0x30);
	zassert_equal(out[11], 0x3B);
}

ZTEST(tapscan, test_lin)
{
	struct wave w;
	struct tap_line_result r;

	w_init(&w, 19200, 1);
	w_hold(&w, 1, 20);
	for (int f = 0; f < 5; f++) {
		w_hold(&w, 0, 13); /* break */
		w_hold(&w, 1, 1);  /* delimiter */
		w_byte(&w, 0x55, 1);
		w_byte(&w, 0x3C, 1); /* protected id */
		for (int i = 0; i < 8; i++) {
			w_byte(&w, (uint8_t)(f * 8 + i), 1);
		}
		w_byte(&w, 0x5A, 1); /* checksum */
		w_hold(&w, 1, 60);
	}
	w_end(&w, 20);
	tap_analyze(&w.c, &r);
	zassert_equal(r.kind, TAP_K_LIN, "kind %d conf %d", r.kind, r.confidence);
	zassert_equal(r.rate, 19200);
}

ZTEST(tapscan, test_pwm)
{
	struct wave w;
	struct tap_line_result r;

	/* 1 kHz, 25 % duty: unit = 250 us */
	w_init(&w, 4000, 0);
	for (int i = 0; i < 50; i++) {
		w_hold(&w, 1, 1);
		w_hold(&w, 0, 3);
	}
	w_end(&w, 0);
	tap_analyze(&w.c, &r);
	zassert_equal(r.kind, TAP_K_PWM, "kind %d", r.kind);
	zassert_within(r.rate, 1000, 5);
	zassert_within(r.duty_pct, 25, 2);
}

ZTEST(tapscan, test_fast)
{
	struct wave w;
	struct tap_line_result r;

	/* 500 kbit/s traffic: 2 us bits */
	w_init(&w, 500000, 1);
	for (int i = 0; i < 40; i++) {
		w_byte(&w, (uint8_t)(i * 37), 1);
	}
	w_end(&w, 100);
	tap_analyze(&w.c, &r);
	zassert_equal(r.kind, TAP_K_FAST);
	zassert_equal(r.rate, 500000);
}

ZTEST(tapscan, test_noise)
{
	struct tap_capture c = {.hz = HZ, .start_level = 1, .t = edges};
	struct tap_line_result r;
	uint32_t t = 0, x = 12345;

	for (int i = 0; i < 200; i++) {
		x = x * 1103515245u + 12345u;
		t += 640 * 10 + (x >> 8) % (64 * 900); /* 10..910 us, random */
		edges[c.n++] = t;
	}
	c.len = t + 1000;
	tap_analyze(&c, &r);
	zassert_equal(r.kind, TAP_K_UNKNOWN, "kind %d conf %d", r.kind, r.confidence);
}

ZTEST(tapscan, test_snap)
{
	zassert_equal(tap_snap_rate(19000), 19200);
	zassert_equal(tap_snap_rate(10300), 10417);
	zassert_equal(tap_snap_rate(495000), 500000);
	zassert_equal(tap_snap_rate(700000), 700000);
	/* 19200 and 20000 are both within 5 %: the nearest one */
	zassert_equal(tap_snap_rate(20000), 20000);
	zassert_equal(tap_snap_rate(19900), 20000);
	zassert_equal(tap_snap_rate(19300), 19200);
}

ZTEST(tapscan, test_decode_without_a_rate)
{
	struct wave w;
	uint8_t out[4];

	/* a line whose rate was never found (0): nothing decoded, no division by zero */
	w_init(&w, 9600, 1);
	w_byte(&w, 0x55, 1);
	w_end(&w, 10);
	zassert_equal(tap_uart_decode(&w.c, 0, true, out, sizeof(out), NULL), 0);
}

ZTEST(tapscan, test_can_best)
{
	struct tap_can_try t[] = {
		{500000, 0, 0, 120, 0}, {250000, 0, 0, 0, 0}, {125000, 0, 0, 96, 0}, {1000000, 0, 0, 127, 0},
	};

	zassert_equal(tap_can_best(t, 4), -1);
	t[1].frames = 340;
	zassert_equal(tap_can_best(t, 4), 1);
	t[0].frames = 2; /* a few lucky frames at the wrong rate, lots of errors */
	zassert_equal(tap_can_best(t, 4), 1);
}

ZTEST(tapscan, test_seen)
{
	static struct tap_seen s;
	uint8_t a[8] = {1, 2, 3, 4, 5, 6, 7, 8};
	uint8_t fd[64] = {0};

	tap_seen_init(&s);
	zassert_true(tap_seen_changed(&s, 0x123, a, 8));
	zassert_false(tap_seen_changed(&s, 0x123, a, 8));
	a[7] = 9;
	zassert_true(tap_seen_changed(&s, 0x123, a, 8));
	zassert_false(tap_seen_changed(&s, 0x123, a, 8));
	zassert_true(tap_seen_changed(&s, 0x200, fd, 64));
	fd[40] = 1;
	zassert_true(tap_seen_changed(&s, 0x200, fd, 64));
	zassert_false(tap_seen_changed(&s, 0x200, fd, 64));
}

ZTEST_SUITE(tapscan, NULL, NULL, NULL, NULL, NULL);
