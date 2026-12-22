/* Nova Light research build (docs/light-research.md): mapping the car's CAN networks from the owner's
 * own car. Plain C, no Zephyr: unit tested in fw/tests/lightres.
 *
 *   ID map     every (channel, CAN ID) seen: count, length, flags, which of the first 8 bytes ever
 *              changed and their minimum and maximum. Uploaded as a "stats" block at check-ins.
 *   Filter     which frames go into the log flash: an ID's frame when its data changed (at most 20 a
 *              second per ID) and otherwise once a second, so a drive or a charge fits the 8 MB.
 *   Bit rate   each channel tries the usual CAN / CAN FD rates, listen-only, until frames arrive
 *              without errors (the spider port's 12 networks may differ).
 *
 * Nothing here transmits on a car bus. */
#ifndef LIGHTRES_H
#define LIGHTRES_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#define LR_SLOTS 1024u        /* hash table size (power of 2) */
#define LR_MAX_IDS 640u       /* IDs kept; later new IDs are counted as dropped */
#define LR_CHANGED_GAP_MS 50u /* a changed frame is logged at most every 50 ms per ID */
#define LR_REPEAT_MS 1000u    /* an unchanged frame is logged once a second per ID */

struct lr_entry {
	uint32_t id;       /* CAN ID; bit 31 = extended */
	uint8_t ch;        /* 1..4; 0 = free slot */
	uint8_t dlc;       /* last DLC */
	uint8_t flags;     /* bit 0 FD, bit 1 BRS seen */
	uint8_t changed;   /* bit n = byte n (of the first 8) has changed */
	uint32_t count;
	uint32_t last_log_ms;
	uint32_t crc;      /* of the last logged data */
	uint8_t prev[8], min[8], max[8];
	bool logged;
};

struct lr_map {
	struct lr_entry e[LR_SLOTS];
	uint32_t ids;      /* entries in use */
	uint32_t dropped;  /* frames of IDs that didn't fit */
	uint32_t frames[4], errors[4];
};

void lr_init(struct lr_map *m);

/* One received frame. Returns true if it should go into the log flash. */
bool lr_frame(struct lr_map *m, uint8_t ch, uint32_t id, bool ext, bool fd, bool brs, uint8_t dlc,
	      const uint8_t *data, uint8_t len, uint32_t now_ms);
void lr_errors(struct lr_map *m, uint8_t ch, uint32_t n);

/* The ID map as a compact block: "NLR1", ids u32, dropped u32, frames[4] u32, errors[4] u32, then per ID
 * 36 bytes: ch, flags, dlc, changed, id u32, count u32, prev[8], min[8], max[8] (little-endian).
 * Returns the bytes written, or 0 if cap is too small. */
size_t lr_stats(const struct lr_map *m, uint8_t *out, size_t cap);
#define LR_STATS_HDR 48u
#define LR_STATS_REC 36u

/* ---- bit rate detection, per channel ---- */

struct lr_rate {
	uint32_t nominal, data;
};
#define LR_RATES 6u
extern const struct lr_rate lr_rates[LR_RATES];

struct lr_baud {
	uint8_t idx;     /* into lr_rates */
	bool locked;     /* frames arrive at this rate */
	bool fixed;      /* set by the owner: never changed here */
	uint8_t tries;   /* rates tried without frames */
	uint8_t bad;     /* locked: bad windows in a row */
};
#define LR_BAUD_BAD 3u   /* a locked rate is given up after this many bad windows in a row */

enum lr_baud_action { LR_BAUD_KEEP = 0, LR_BAUD_NEXT = 1 };

/* After a window of a few seconds at the current rate: frames and errors counted on this channel.
 * NEXT: restart the channel at lr_rates[b->idx] (already advanced). An idle bus (no frames, no
 * errors) keeps the rate: nothing to learn from it. */
enum lr_baud_action lr_baud_step(struct lr_baud *b, uint32_t frames, uint32_t errors);

#endif
