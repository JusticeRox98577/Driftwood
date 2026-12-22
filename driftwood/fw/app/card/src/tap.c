/* Tap discovery on cable #28: find out what the wire carries with only the card's own hardware, then
 * stream what it sees so a touch on the screen shows up as changing data.
 *
 * Hardware (hw/tools/card_design.py, mcu sheet): J4 pins TAP_A / TAP_B / TAP_C, each through a resistor (A 100k
 * with 1 nF at the pin, B and C 10k) with clamp diodes to 3.3 V, so any level from 0 to 12 V is safe and reads as
 * low / high. A's filter (0.1 ms) limits its edge timing to about 1 kHz: enough for a wake line.
 *   TAP_A: PA3 (ADC IN3) and PB3 (edge timing). Nothing else on the card loads this wire.
 *          TAP_A is cable #28, the display wake line: the card also puts 12 V on it while Nova has the
 *          screen (main.c, fw/lib/wake), so then it reads high whatever the ICC does
 *   TAP_B: PA2 (ADC IN2) and PB4 (edge timing); also CAN-H of the listen-only CA-IF1051
 *   TAP_C: PA0 (ADC IN0 and edge timing); also CAN-L. The receiver holds B and C near 2.5 V when open.
 *   CA-IF1051 RXD -> PD0 (FDCAN1 RX); its TXD is tied high on the board, so the card cannot transmit.
 *
 * Steps: 1 resting voltage of each line, 2 edge timing of each line (serial / LIN / PWM / fast),
 * 3 listen-only CAN sweep over the usual bit rates on the B/C pair, then 4 live view of the best answer.
 * The analysis itself is fw/lib/tapscan (unit tested); this file only runs the hardware. */
#include <zephyr/device.h>
#include <zephyr/drivers/adc.h>
#include <zephyr/drivers/can.h>
#include <zephyr/drivers/gpio.h>
#include <zephyr/kernel.h>
#include <zephyr/sys/atomic.h>
#include <string.h>

#include "card.h"
#include "novalink.h"
#include "tapscan.h"

#define IO DT_NODELABEL(card_io)
#define LINE_A 0
#define LINE_B 1
#define LINE_C 2
#define LINE_CAN 3

static const struct gpio_dt_spec tap_gpio[3] = {
	GPIO_DT_SPEC_GET(IO, tap_a_gpios),
	GPIO_DT_SPEC_GET(IO, tap_b_gpios),
	GPIO_DT_SPEC_GET(IO, tap_c_gpios),
};

#define ADC_SPEC(node, prop, idx) ADC_DT_SPEC_GET_BY_IDX(node, idx)
static const struct adc_dt_spec tap_adc[3] = {
	DT_FOREACH_PROP_ELEM_SEP(DT_PATH(zephyr_user), io_channels, ADC_SPEC, (,))
};

static const struct device *const can = DEVICE_DT_GET(DT_ALIAS(tap_can));

enum { ST_OFF, ST_LEVELS, ST_TIMING, ST_CAN, ST_LIVE, ST_NOTHING };

static struct nl_tap info;
static struct tap_line_result line_res[3];
static uint8_t led_code;

/* ---- edge capture ---------------------------------------------------------------------------- */

#define EDGE_MAX 2048
static uint32_t ebuf[EDGE_MAX];
static volatile uint32_t ecount;
static volatile uint8_t elast;
static uint32_t et0;
static const struct gpio_dt_spec *eline;
static struct gpio_callback ecb;

static void edge_isr(const struct device *port, struct gpio_callback *cb, gpio_port_pins_t pins)
{
	uint32_t now = k_cycle_get_32();
	uint8_t lvl = (uint8_t)(gpio_pin_get_raw(port, eline->pin) > 0);

	ARG_UNUSED(cb);
	ARG_UNUSED(pins);
	if (lvl == elast) {
		return; /* two edges arrived before the interrupt ran: the pair cancels out */
	}
	elast = lvl;
	if (ecount < EDGE_MAX) {
		ebuf[ecount++] = now - et0;
	}
	if (ecount >= EDGE_MAX) {
		/* a fast bus: stop before it eats the CPU */
		gpio_pin_interrupt_configure(port, eline->pin, GPIO_INT_DISABLE);
	}
}

static int capture(int line, uint32_t ms, struct tap_capture *c)
{
	const struct gpio_dt_spec *g = &tap_gpio[line];
	int err;

	err = gpio_pin_configure_dt(g, GPIO_INPUT);
	if (err) {
		return err;
	}
	eline = g;
	ecount = 0;
	gpio_init_callback(&ecb, edge_isr, BIT(g->pin));
	gpio_add_callback(g->port, &ecb);

	unsigned int key = irq_lock();

	elast = (uint8_t)(gpio_pin_get_raw(g->port, g->pin) > 0);
	c->start_level = elast;
	et0 = k_cycle_get_32();
	irq_unlock(key);
	gpio_pin_interrupt_configure(g->port, g->pin, GPIO_INT_EDGE_BOTH);

	for (uint32_t t = 0; t < ms && ecount < EDGE_MAX; t += 10) {
		k_msleep(10);
	}
	gpio_pin_interrupt_configure(g->port, g->pin, GPIO_INT_DISABLE);
	/* stopped by a full buffer: the capture ends at the last edge (the line went on, unseen) */
	c->len = ecount >= EDGE_MAX ? ebuf[EDGE_MAX - 1] : k_cycle_get_32() - et0;
	gpio_remove_callback(g->port, &ecb);

	c->hz = sys_clock_hw_cycles_per_sec();
	c->t = ebuf;
	c->n = ecount;
	return 0;
}

/* ---- resting voltages ------------------------------------------------------------------------- */

static void measure_levels(void)
{
	int16_t sample;
	struct adc_sequence seq = {.buffer = &sample, .buffer_size = sizeof(sample)};

	/* TAP_C shares PA0 with edge timing: hand the pin back to the ADC (analog mode) */
	gpio_pin_configure_dt(&tap_gpio[LINE_C], GPIO_DISCONNECTED);
	for (int i = 0; i < 3; i++) {
		int32_t sum = 0, mv;
		int ok = 0;

		if (adc_sequence_init_dt(&tap_adc[i], &seq)) {
			continue;
		}
		for (int k = 0; k < 16; k++) {
			if (adc_read_dt(&tap_adc[i], &seq) == 0) {
				sum += sample;
				ok++;
			}
		}
		if (!ok) {
			continue;
		}
		mv = sum / ok;
		if (adc_raw_to_millivolts_dt(&tap_adc[i], &mv) == 0) {
			info.mv[i] = (uint16_t)CLAMP(mv, 0, 0xFFFF);
		}
	}
}

/* TAP_A (cable #28, the display wake line) right now, for the wake output's read-back. One conversion,
 * about 20 us; the ADC driver serialises this with the tap thread's own measurements. */
static bool adc_up;

int tap_a_mv(void)
{
	int16_t sample = 0;
	int32_t mv;
	struct adc_sequence seq = {.buffer = &sample, .buffer_size = sizeof(sample)};

	if (!adc_up || adc_sequence_init_dt(&tap_adc[LINE_A], &seq) || adc_read_dt(&tap_adc[LINE_A], &seq)) {
		return -1;
	}
	mv = sample;
	if (adc_raw_to_millivolts_dt(&tap_adc[LINE_A], &mv)) {
		return -1;
	}
	return (int)CLAMP(mv, 0, 0xFFFF);
}

/* ---- CAN sweep ---------------------------------------------------------------------------------- */

K_MSGQ_DEFINE(tap_rxq, sizeof(struct can_frame), 32, 4);
static atomic_t rx_frames, rx_fd_frames;
static bool can_ok;
static bool rate_err; /* a bit rate of the sweep could not be set (reported in the TAP flags) */

static void can_rx(const struct device *dev, struct can_frame *f, void *user)
{
	ARG_UNUSED(dev);
	ARG_UNUSED(user);
	atomic_inc(&rx_frames);
	if (f->flags & CAN_FRAME_FDF) {
		atomic_inc(&rx_fd_frames);
	}
	(void)k_msgq_put(&tap_rxq, f, K_NO_WAIT);
}

static int can_init(void)
{
	struct can_filter std = {.id = 0, .mask = 0, .flags = 0};
	struct can_filter ext = {.id = 0, .mask = 0, .flags = CAN_FILTER_IDE};

	if (!device_is_ready(can)) {
		return -ENODEV;
	}
	if (can_add_rx_filter(can, can_rx, NULL, &std) < 0 || can_add_rx_filter(can, can_rx, NULL, &ext) < 0) {
		return -EIO;
	}
	return 0;
}

/* can_set_bitrate() only takes rates that divide the 64 MHz clock exactly; 83.3 and 33.3 kbit/s (GMLAN and
 * others) don't, but are set here within 0.1 %: 16 time quanta, sample point 87.5 %. */
static int set_nominal(uint32_t rate)
{
	struct can_timing t = {.sjw = 2, .prop_seg = 0, .phase_seg1 = 13, .phase_seg2 = 2};
	uint32_t clk, got;

	if (can_set_bitrate(can, rate) == 0) {
		return 0;
	}
	if (rate == 0 || can_get_core_clock(can, &clk)) {
		return -EINVAL;
	}
	t.prescaler = (uint16_t)DIV_ROUND_CLOSEST(clk, 16u * rate);
	if (t.prescaler == 0) {
		return -ERANGE;
	}
	got = clk / (16u * t.prescaler);
	if ((got > rate ? got - rate : rate - got) > rate / 1000u) {
		return -ERANGE;
	}
	return can_set_timing(can, &t);
}

static int can_listen(uint32_t rate, uint32_t data_rate)
{
	int err;

	(void)can_stop(can);
	err = can_set_mode(can, CAN_MODE_LISTENONLY | CAN_MODE_FD);
	err = err ? err : set_nominal(rate);
	if (!err && data_rate) {
		err = can_set_bitrate_data(can, data_rate);
	}
	k_msgq_purge(&tap_rxq);
	atomic_set(&rx_frames, 0);
	atomic_set(&rx_fd_frames, 0);
	return err ? err : can_start(can);
}

static void can_try(struct tap_can_try *t, uint32_t ms)
{
	struct can_bus_err_cnt cnt = {0};
	enum can_state state = CAN_STATE_ERROR_ACTIVE;

	t->frames = 0;
	t->errors = 0;
	t->fd_frames = 0;
	if (can_listen(t->bitrate, t->data_bitrate)) {
		rate_err = true;
		return;
	}
	k_msleep(ms);
	t->frames = (uint32_t)atomic_get(&rx_frames);
	t->fd_frames = (uint32_t)atomic_get(&rx_fd_frames);
	(void)can_get_state(can, &state, &cnt);
	t->errors = cnt.rx_err_cnt + (state != CAN_STATE_ERROR_ACTIVE ? 128u : 0u);
}

/* returns true if CAN traffic was found; leaves the controller listening at the best setting */
static bool can_sweep(void)
{
	struct tap_can_try tries[8];
	size_t n = MIN(tap_can_rates_n, ARRAY_SIZE(tries));
	int best;

	if (!can_ok) {
		return false;
	}
	for (size_t i = 0; i < n; i++) {
		tries[i] = (struct tap_can_try){.bitrate = tap_can_rates[i], .data_bitrate = 2000000};
		can_try(&tries[i], 300);
	}
	best = tap_can_best(tries, n);
	if (best < 0) {
		(void)can_stop(can);
		return false;
	}

	/* CAN FD with bit rate switching: the data phase rate matters too */
	struct tap_can_try fd[3] = {tries[best], tries[best], tries[best]};
	static const uint32_t data_rates[3] = {2000000, 1000000, 4000000};

	if (tries[best].errors > tries[best].frames / 4) {
		for (int i = 0; i < 3; i++) {
			fd[i].data_bitrate = data_rates[i];
			can_try(&fd[i], 300);
		}
		int b = tap_can_best(fd, 3);

		if (b >= 0) {
			tries[best] = fd[b];
		}
	}

	info.rate = tries[best].bitrate;
	info.data_rate = tries[best].fd_frames ? tries[best].data_bitrate : 0; /* 0: a classic CAN bus */
	info.confidence = (uint8_t)MIN(100u, tries[best].frames * 100u / (tries[best].frames + tries[best].errors));
	if (can_listen(info.rate, tries[best].data_bitrate)) {
		rate_err = true;
	}
	return true;
}

/* ---- pages for the supervisor ------------------------------------------------------------------- */

static uint8_t page[TAP_PAGE_MAX];
static struct nl_can_batch batch;
static uint32_t page_started;
static uint32_t dropped;

static void page_reset(void)
{
	nl_can_batch_begin(&batch, page, sizeof(page));
	page_started = k_uptime_get_32();
}

/* hand the page over when the last one was taken and this one is full or 50 ms old */
static void page_flush(bool force)
{
	if (page[0] == 0 || card_regs[REG_TAP_PAGE_LEN] != 0) {
		return;
	}
	if (!force && batch.len < sizeof(page) - 20 && (uint32_t)(k_uptime_get_32() - page_started) < 50) {
		return;
	}
	for (size_t i = 0; i < batch.len; i++) {
		card_regs[REG_TAP_PAGE + i] = page[i];
	}
	card_regs[REG_TAP_PAGE_LEN] = (uint8_t)batch.len; /* last: the supervisor reads after this */
	page_reset();
}

/* wait_ms: how long to wait for the supervisor to take the last page (it looks every 20 ms) */
static void page_add(const struct nl_can_frame *f, uint32_t wait_ms)
{
	uint32_t t0 = k_uptime_get_32();

	if (nl_can_batch_add(&batch, f)) {
		return;
	}
	for (;;) {
		page_flush(true);
		if (nl_can_batch_add(&batch, f)) {
			return;
		}
		if ((uint32_t)(k_uptime_get_32() - t0) >= wait_ms) {
			break;
		}
		k_msleep(5);
	}
	dropped++; /* previous page not taken yet: reported in the TAP flags */
}

/* ---- result ------------------------------------------------------------------------------------- */

static void publish(void)
{
	uint8_t p[NL_TAP_LEN];

	info.flags = (uint8_t)((info.flags & ~0x38u) | ((card_regs[REG_TAP_CONTROL] & NL_TAPC_ALL) ? 0x08u : 0u) |
			       (dropped ? 0x10u : 0u) | (rate_err ? 0x20u : 0u));
	nl_tap_put(&info, p, sizeof(p));
	for (size_t i = 0; i < sizeof(p); i++) {
		card_regs[REG_TAP + i] = p[i];
	}
}

static int rank(uint8_t kind)
{
	switch (kind) {
	case TAP_K_LIN: return 6;
	case TAP_K_UART: return 5;
	case TAP_K_PWM: return 4;
	case TAP_K_FAST: return 3;
	case TAP_K_UNKNOWN: return 2;
	case TAP_K_STATIC_HIGH:
	case TAP_K_STATIC_LOW: return 1;
	default: return 0;
	}
}

static const uint8_t led_for_kind[] = {
	[TAP_K_CAN] = 1, [TAP_K_LIN] = 2, [TAP_K_UART] = 3, [TAP_K_PWM] = 4,
	[TAP_K_FAST] = 5, [TAP_K_UNKNOWN] = 6, [TAP_K_STATIC_LOW] = 7, [TAP_K_STATIC_HIGH] = 7,
};

uint8_t tap_led_code(void)
{
	return led_code;
}

static void scan(void)
{
	struct tap_capture c;
	int best = -1;

	memset(&info, 0, sizeof(info));
	dropped = 0;
	rate_err = false;
	led_code = 0;
	info.state = ST_LEVELS;
	publish();
	measure_levels();

	info.state = ST_TIMING;
	publish();
	for (int i = 0; i < 3; i++) {
		if (capture(i, 500, &c) == 0) {
			tap_analyze(&c, &line_res[i]);
			info.line_kind[i] = line_res[i].kind;
		}
		if (best < 0 || rank(line_res[i].kind) > rank(line_res[best].kind) ||
		    (rank(line_res[i].kind) == rank(line_res[best].kind) &&
		     line_res[i].confidence > line_res[best].confidence)) {
			best = i;
		}
	}

	info.state = ST_CAN;
	publish();
	if (can_sweep()) {
		info.kind = TAP_K_CAN;
		info.line = LINE_CAN;
		info.flags = info.data_rate ? 0x02 : 0;
	} else {
		const struct tap_line_result *r = &line_res[best];

		info.kind = r->kind;
		info.line = (uint8_t)best;
		info.rate = r->rate;
		info.confidence = r->confidence;
		info.duty_pct = r->duty_pct;
		info.flags = (uint8_t)((r->idle_high ? 0x01 : 0) | (r->lin_break ? 0x04 : 0));
	}
	info.state = (info.kind == TAP_K_STATIC_LOW || info.kind == TAP_K_STATIC_HIGH) ? ST_NOTHING : ST_LIVE;
	led_code = info.kind < ARRAY_SIZE(led_for_kind) ? led_for_kind[info.kind] : 6;
	publish();
}

/* ---- live view -------------------------------------------------------------------------------- */

static struct tap_seen seen;

static void live_can(void)
{
	struct can_frame f;
	uint32_t t0 = k_uptime_get_32();

	/* a busy bus never empties the queue: go back to the main loop (pages, a new scan) every 64 frames or 50 ms */
	for (int n = 0; n < 64 && !tap_rescan_req && (uint32_t)(k_uptime_get_32() - t0) < 50; n++) {
		if (k_msgq_get(&tap_rxq, &f, n ? K_NO_WAIT : K_MSEC(20)) != 0) {
			break;
		}
		uint8_t len = can_dlc_to_bytes(f.dlc);
		bool all = card_regs[REG_TAP_CONTROL] & NL_TAPC_ALL;

		info.count++;
		if (!all && !tap_seen_changed(&seen, f.id | ((f.flags & CAN_FRAME_IDE) ? 0x80000000u : 0), f.data,
					      len)) {
			continue;
		}
		struct nl_can_frame r = {
			.bus = NL_BUS_TAP_CAN,
			.flags = (uint8_t)(((f.flags & CAN_FRAME_IDE) ? NL_CANF_EXT : 0) |
					   ((f.flags & CAN_FRAME_FDF) ? NL_CANF_FD : 0) |
					   ((f.flags & CAN_FRAME_BRS) ? NL_CANF_BRS : 0)),
			.id = f.id,
			.ts_ms = k_uptime_get_32(),
			.dlc = f.dlc,
		};

		memcpy(r.data, f.data, len);
		page_add(&r, 0);
	}
}

static void live_serial(void)
{
	struct tap_capture c;
	static uint8_t bytes[256];
	uint32_t framing;
	int n;

	if (capture(info.line, 200, &c)) {
		return;
	}
	n = tap_uart_decode(&c, info.rate, info.flags & 0x01, bytes, sizeof(bytes), &framing);
	info.count += (uint32_t)n;
	for (int i = 0; i < n; i += 8) {
		struct nl_can_frame r = {
			.bus = NL_BUS_TAP_SERIAL,
			.flags = NL_CANF_SERIAL,
			.id = info.line,
			.ts_ms = k_uptime_get_32(),
			.dlc = (uint8_t)MIN(8, n - i),
		};

		memcpy(r.data, &bytes[i], r.dlc);
		page_add(&r, 100);
	}
}

static void live_other(void)
{
	struct tap_capture c;
	struct tap_line_result r;

	/* re-time the line: PWM duty or edge count changing on a touch is the answer too */
	if (info.line > LINE_C || capture(info.line, 100, &c)) {
		k_msleep(100);
		return;
	}
	tap_analyze(&c, &r);
	info.count += r.edges;
	if ((info.kind == TAP_K_STATIC_LOW || info.kind == TAP_K_STATIC_HIGH) && r.edges > 4) {
		tap_rescan_req = true; /* a quiet line came alive (a touch?): look again */
	}
	if (r.kind == info.kind) {
		info.rate = r.rate;
		info.duty_pct = r.duty_pct;
	}
	k_msleep(150);
}

static void tap_thread(void *a, void *b, void *c)
{
	uint32_t last_levels = 0;

	ARG_UNUSED(a);
	ARG_UNUSED(b);
	ARG_UNUSED(c);
	can_ok = can_init() == 0;
	for (int i = 0; i < 3; i++) {
		(void)adc_channel_setup_dt(&tap_adc[i]);
	}
	adc_up = true;
	page_reset();
	k_msleep(2000); /* let the car's bus settle after the card powers up */

	for (;;) {
		tap_rescan_req = false;
		tap_seen_init(&seen);
		page_reset();
		scan();

		while (!tap_rescan_req) {
			switch (info.kind) {
			case TAP_K_CAN:
				live_can();
				break;
			case TAP_K_UART:
			case TAP_K_LIN:
				live_serial();
				break;
			default:
				live_other();
				break;
			}
			page_flush(false);
			if ((uint32_t)(k_uptime_get_32() - last_levels) > 2000) {
				last_levels = k_uptime_get_32();
				if (info.kind != TAP_K_CAN) {
					measure_levels();
				}
			}
			publish();
		}
		(void)can_stop(can);
	}
}

K_THREAD_STACK_DEFINE(tap_stack, 2048);
static struct k_thread tap_t;

int tap_start(void)
{
	k_thread_create(&tap_t, tap_stack, K_THREAD_STACK_SIZEOF(tap_stack), tap_thread, NULL, NULL, NULL,
			K_PRIO_PREEMPT(10), 0, K_NO_WAIT);
	k_thread_name_set(&tap_t, "tap");
	return 0;
}
