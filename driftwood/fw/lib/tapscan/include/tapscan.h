/* Tap discovery: work out what an unknown car wire carries from its edge timing, and pick the CAN bit
 * rate from a listen-only sweep. Pure C, no Zephyr calls, so it is unit tested on the PC.
 * Used by the video card on the cable #28 tap (docs/software.md, "Tap discovery"). */
#ifndef TAPSCAN_H
#define TAPSCAN_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

/* One capture window on one line. t[i] are the times of level changes, in ticks of hz, measured from
 * the start of the window (0 <= t[i] <= len). Each entry toggles the level, starting from start_level. */
struct tap_capture {
	uint32_t hz;
	uint32_t len;
	uint8_t start_level;
	const uint32_t *t;
	size_t n;
};

enum tap_kind {
	TAP_K_NONE = 0,     /* not measured */
	TAP_K_STATIC_LOW,   /* no edges, sits low */
	TAP_K_STATIC_HIGH,  /* no edges, sits high */
	TAP_K_CAN,          /* CAN frames received at a bit rate (from the sweep, not from edges) */
	TAP_K_LIN,          /* serial with LIN break + 0x55 sync */
	TAP_K_UART,         /* asynchronous serial, 8N1 */
	TAP_K_PWM,          /* regular square wave */
	TAP_K_FAST,         /* edges too fast to time in software: a high-speed bus (try CAN) */
	TAP_K_UNKNOWN,      /* edges, but no pattern */
};

struct tap_line_result {
	uint8_t kind;       /* enum tap_kind */
	uint8_t idle_high;  /* the level the line rests at */
	uint8_t confidence; /* 0..100: share of pulses that fit the pattern */
	uint8_t lin_break;  /* a LIN break + sync was seen */
	uint8_t duty_pct;   /* PWM: time high */
	uint32_t rate;      /* serial: bit/s (snapped to a standard rate when close); PWM: Hz */
	uint32_t edges;
	uint32_t unit_ns;   /* shortest repeated pulse */
};

void tap_analyze(const struct tap_capture *c, struct tap_line_result *r);

/* standard bit rate within 5 % of bps, or bps itself */
uint32_t tap_snap_rate(uint32_t bps);

/* level of the line at time t (ticks) */
uint8_t tap_level_at(const struct tap_capture *c, uint32_t t);

/* decode 8N1 bytes from the edges. Returns the byte count; *framing counts bytes with a bad stop bit
 * (dropped). idle_high = normal UART/LIN polarity. */
int tap_uart_decode(const struct tap_capture *c, uint32_t baud, bool idle_high, uint8_t *out, size_t cap,
		    uint32_t *framing);

/* one step of the CAN sweep */
struct tap_can_try {
	uint32_t bitrate;
	uint32_t data_bitrate; /* 0 = classic only */
	uint32_t frames;       /* frames received without error */
	uint32_t errors;       /* receive error counter rise / error frames seen */
	uint32_t fd_frames;    /* of the frames, those in CAN FD format */
};

/* index of the setting that best receives the bus, or -1 if none received anything */
int tap_can_best(const struct tap_can_try *t, size_t n);

/* CAN bit rates tried by the sweep, most likely first */
extern const uint32_t tap_can_rates[];
extern const size_t tap_can_rates_n;

/* "only changes" filter for the live view: remembers the last data per (bus, id) and says whether this
 * frame differs. Fixed table; when full, unseen ids always count as changed. */
#define TAP_SEEN_MAX 64
struct tap_seen {
	uint32_t id[TAP_SEEN_MAX];
	uint8_t len[TAP_SEEN_MAX];
	uint8_t data[TAP_SEEN_MAX][8]; /* first 8 bytes compared (all of a classic frame) */
	uint32_t crc[TAP_SEEN_MAX];    /* rest of an FD frame */
	size_t n;
};
void tap_seen_init(struct tap_seen *s);
bool tap_seen_changed(struct tap_seen *s, uint32_t id, const uint8_t *data, uint8_t len);

#endif
