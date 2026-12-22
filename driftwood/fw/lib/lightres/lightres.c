/* Nova Light research build: ID map, log filter, bit rate detection (include/lightres.h). */
#include "lightres.h"

#include <string.h>

const struct lr_rate lr_rates[LR_RATES] = {
	{500000, 2000000}, {500000, 5000000}, {250000, 2000000}, {1000000, 2000000}, {125000, 1000000},
	{500000, 1000000},
};

static uint32_t crc32(const uint8_t *p, size_t n)
{
	uint32_t c = 0xFFFFFFFFu;

	for (size_t i = 0; i < n; i++) {
		c ^= p[i];
		for (int k = 0; k < 8; k++) {
			c = (c >> 1) ^ (0xEDB88320u & (0u - (c & 1u)));
		}
	}
	return ~c;
}

void lr_init(struct lr_map *m)
{
	memset(m, 0, sizeof(*m));
}

static struct lr_entry *find(struct lr_map *m, uint8_t ch, uint32_t key, bool add)
{
	uint32_t h = (key * 2654435761u) ^ ((uint32_t)ch * 40503u);

	for (uint32_t probe = 0; probe < LR_SLOTS; probe++) {
		struct lr_entry *e = &m->e[(h + probe) & (LR_SLOTS - 1u)];

		if (e->ch == 0u) {
			if (!add || m->ids >= LR_MAX_IDS) {
				return NULL;
			}
			memset(e, 0, sizeof(*e));
			e->ch = ch;
			e->id = key;
			memset(e->min, 0xFF, sizeof(e->min));
			m->ids++;
			return e;
		}
		if (e->ch == ch && e->id == key) {
			return e;
		}
	}
	return NULL;
}

bool lr_frame(struct lr_map *m, uint8_t ch, uint32_t id, bool ext, bool fd, bool brs, uint8_t dlc,
	      const uint8_t *data, uint8_t len, uint32_t now_ms)
{
	const uint32_t key = (id & 0x1FFFFFFFu) | (ext ? 0x80000000u : 0u);
	struct lr_entry *e;
	uint32_t c;
	bool changed, log;
	uint8_t n8 = len < 8u ? len : 8u;

	if (ch < 1u || ch > 4u) {
		return false;
	}
	m->frames[ch - 1u]++;
	e = find(m, ch, key, true);
	if (e == NULL) {
		m->dropped++;
		return false;
	}
	c = crc32(data, len);
	/* compared with the last logged frame: a change that came too soon after it is logged when its 50 ms are over */
	changed = !e->logged || c != e->crc;
	if (e->count > 0u) {
		for (uint8_t i = 0; i < n8; i++) {
			if (data[i] != e->prev[i]) {
				e->changed |= (uint8_t)(1u << i);
			}
		}
	}
	for (uint8_t i = 0; i < n8; i++) {
		e->prev[i] = data[i];
		if (data[i] < e->min[i]) {
			e->min[i] = data[i];
		}
		if (data[i] > e->max[i]) {
			e->max[i] = data[i];
		}
	}
	e->count++;
	e->dlc = dlc;
	e->flags |= (uint8_t)((fd ? 1u : 0u) | (brs ? 2u : 0u));
	if (!e->logged) {
		log = true;
	} else if (changed) {
		log = (uint32_t)(now_ms - e->last_log_ms) >= LR_CHANGED_GAP_MS;
	} else {
		log = (uint32_t)(now_ms - e->last_log_ms) >= LR_REPEAT_MS;
	}
	if (log) {
		e->logged = true;
		e->crc = c;
		e->last_log_ms = now_ms;
	}
	return log;
}

void lr_errors(struct lr_map *m, uint8_t ch, uint32_t n)
{
	if (ch >= 1u && ch <= 4u) {
		m->errors[ch - 1u] += n;
	}
}

static void put32(uint8_t *p, uint32_t v)
{
	p[0] = (uint8_t)v;
	p[1] = (uint8_t)(v >> 8);
	p[2] = (uint8_t)(v >> 16);
	p[3] = (uint8_t)(v >> 24);
}

size_t lr_stats(const struct lr_map *m, uint8_t *out, size_t cap)
{
	size_t need = LR_STATS_HDR + (size_t)m->ids * LR_STATS_REC, o = LR_STATS_HDR;

	if (cap < need) {
		return 0;
	}
	memcpy(out, "NLR1", 4);
	put32(out + 4, m->ids);
	put32(out + 8, m->dropped);
	for (int i = 0; i < 4; i++) {
		put32(out + 12 + 4 * i, m->frames[i]);
		put32(out + 28 + 4 * i, m->errors[i]);
	}
	put32(out + 44, 0);
	for (uint32_t s = 0; s < LR_SLOTS; s++) {
		const struct lr_entry *e = &m->e[s];

		if (e->ch == 0u) {
			continue;
		}
		out[o] = e->ch;
		out[o + 1] = e->flags;
		out[o + 2] = e->dlc;
		out[o + 3] = e->changed;
		put32(out + o + 4, e->id);
		put32(out + o + 8, e->count);
		memcpy(out + o + 12, e->prev, 8);
		memcpy(out + o + 20, e->min, 8);
		memcpy(out + o + 28, e->max, 8);
		o += LR_STATS_REC;
	}
	return o;
}

enum lr_baud_action lr_baud_step(struct lr_baud *b, uint32_t frames, uint32_t errors)
{
	if (b->fixed) {
		return LR_BAUD_KEEP;
	}
	if (frames > 0u && errors * 4u < frames) {
		b->locked = true;
		b->tries = 0;
		b->bad = 0;
		return LR_BAUD_KEEP;
	}
	if (errors == 0u && frames == 0u) {
		return LR_BAUD_KEEP; /* idle bus: nothing to learn */
	}
	if (b->locked && ++b->bad < LR_BAUD_BAD) {
		return LR_BAUD_KEEP; /* the rate worked before: a noisy moment (the car waking or sleeping), not a new rate */
	}
	/* errors (alone, or more than a quarter of the frames): the wrong rate */
	b->locked = false;
	b->bad = 0;
	b->idx = (uint8_t)((b->idx + 1u) % LR_RATES);
	b->tries++;
	return LR_BAUD_NEXT;
}
