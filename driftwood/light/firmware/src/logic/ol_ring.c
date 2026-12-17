#include "ol_ring.h"

static void put32(uint8_t *p, uint32_t v)
{
	p[0] = (uint8_t)v;
	p[1] = (uint8_t)(v >> 8);
	p[2] = (uint8_t)(v >> 16);
	p[3] = (uint8_t)(v >> 24);
}

static uint32_t get32(const uint8_t *p)
{
	return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}

void ol_rec_pack(const ol_rec_t *rec, uint8_t out[OL_RING_REC])
{
	put32(out, rec->t);
	put32(out + 4, (uint32_t)rec->mv | ((uint32_t)(rec->fl & 0x7fu) << 16) | ((uint32_t)rec->boot8 << 24));
}

void ol_rec_unpack(const uint8_t in[OL_RING_REC], ol_rec_t *rec)
{
	uint32_t w1 = get32(in + 4);

	rec->t = get32(in);
	rec->mv = (uint16_t)(w1 & 0xffffu);
	rec->fl = (uint8_t)((w1 >> 16) & 0xffu);
	rec->boot8 = (uint8_t)(w1 >> 24);
}

/* Slot state from its raw bytes. */
enum { SLOT_EMPTY, SLOT_TORN, SLOT_OK };

static int slot_state(const uint8_t raw[OL_RING_REC])
{
	uint32_t w0 = get32(raw), w1 = get32(raw + 4);

	if (w1 == 0xffffffffu) {
		return w0 == 0xffffffffu ? SLOT_EMPTY : SLOT_TORN;
	}
	return SLOT_OK;
}

static uint32_t page_off(const ol_ring_t *r, uint32_t page)
{
	return page * r->fl->page_size;
}

static uint32_t slot_off(const ol_ring_t *r, uint32_t page, uint32_t slot)
{
	return page_off(r, page) + OL_RING_HDR + slot * OL_RING_REC;
}

static void recompute_oldest(ol_ring_t *r)
{
	bool any = false;
	uint32_t i, best = 0;

	for (i = 0; i < r->npages; i++) {
		if (r->page_ok[i] && (!any || r->page_base[i] < best)) {
			best = r->page_base[i];
			any = true;
		}
	}
	r->oldest_rn = any ? best : r->head_rn;
	if (r->oldest_rn > r->head_rn) {
		r->oldest_rn = r->head_rn;
	}
	if (r->tail_rn < r->oldest_rn) {
		r->tail_rn = r->oldest_rn;
	}
}

int ol_ring_mount(ol_ring_t *r, const ol_flash_t *fl, uint32_t rn_floor, uint32_t acked_tail)
{
	uint32_t i, newest = 0;
	bool any = false;
	int rc;

	r->fl = fl;
	if (fl->page_size <= OL_RING_HDR + OL_RING_REC || fl->size / fl->page_size < 2u) {
		return -22;
	}
	r->npages = fl->size / fl->page_size;
	if (r->npages > OL_RING_MAX_PAGES) {
		r->npages = OL_RING_MAX_PAGES;
	}
	r->slots = (fl->page_size - OL_RING_HDR) / OL_RING_REC;
	r->cur_valid = false;
	r->force_new = false;
	r->cur_page = 0;
	r->cur_base = 0;
	if (rn_floor == 0u) {
		rn_floor = 1u;
	}

	for (i = 0; i < r->npages; i++) {
		uint8_t h[OL_RING_HDR];
		uint32_t base;

		r->page_ok[i] = false;
		r->page_base[i] = 0;
		rc = fl->read(fl->ctx, page_off(r, i), h, sizeof(h));
		if (rc != 0) {
			return rc;
		}
		base = get32(h + 4);
		if (get32(h) == OL_RING_MAGIC && get32(h + 8) == (uint32_t)~base && base != 0u) {
			r->page_ok[i] = true;
			r->page_base[i] = base;
			if (!any || base > r->page_base[newest]) {
				newest = i;
			}
			any = true;
		}
	}

	if (!any) {
		r->head_rn = rn_floor;
	} else {
		uint32_t s;

		r->cur_valid = true;
		r->cur_page = newest;
		r->cur_base = r->page_base[newest];
		r->head_rn = r->cur_base + r->slots; /* full unless an empty slot is found */
		for (s = 0; s < r->slots; s++) {
			uint8_t raw[OL_RING_REC];

			rc = fl->read(fl->ctx, slot_off(r, newest, s), raw, sizeof(raw));
			if (rc != 0) {
				return rc;
			}
			if (slot_state(raw) == SLOT_EMPTY) {
				r->head_rn = r->cur_base + s;
				break;
			}
		}
		if (rn_floor > r->head_rn) {
			/* Numbers below the floor may have been used before: never reuse them. */
			r->head_rn = rn_floor;
			r->force_new = true;
		}
	}
	r->tail_rn = acked_tail;
	recompute_oldest(r);
	if (r->tail_rn > r->head_rn) {
		r->tail_rn = r->head_rn;
	}
	return 0;
}

uint32_t ol_ring_capacity(const ol_ring_t *r)
{
	return r->npages * r->slots;
}

uint32_t ol_ring_pending(const ol_ring_t *r)
{
	return r->head_rn - r->tail_rn;
}

static int open_page(ol_ring_t *r, uint32_t *dropped)
{
	const ol_flash_t *fl = r->fl;
	uint32_t next = r->cur_valid ? (r->cur_page + 1u) % r->npages : 0u;
	uint8_t h[OL_RING_HDR];
	int rc;

	if (!r->cur_valid) {
		/* Prefer an erased-looking page with no header; any page works. */
		uint32_t i;

		for (i = 0; i < r->npages; i++) {
			if (!r->page_ok[i]) {
				next = i;
				break;
			}
		}
	}
	if (r->page_ok[next]) {
		uint32_t lo = r->page_base[next];
		uint32_t hi = lo + r->slots;

		lo = ol_max_u32(lo, r->tail_rn);
		hi = ol_min_u32(hi, r->head_rn);
		*dropped += (hi > lo) ? hi - lo : 0u;
		r->page_ok[next] = false;
	}
	rc = fl->erase(fl->ctx, page_off(r, next), fl->page_size);
	if (rc != 0) {
		return rc;
	}
	put32(h, (uint32_t)OL_RING_MAGIC);
	put32(h + 4, r->head_rn);
	put32(h + 8, ~r->head_rn);
	put32(h + 12, 0);
	rc = fl->write(fl->ctx, page_off(r, next), h, sizeof(h));
	if (rc != 0) {
		return rc;
	}
	r->page_ok[next] = true;
	r->page_base[next] = r->head_rn;
	r->cur_page = next;
	r->cur_base = r->head_rn;
	r->cur_valid = true;
	r->force_new = false;
	recompute_oldest(r);
	return 0;
}

int ol_ring_append(ol_ring_t *r, const ol_rec_t *rec, uint32_t *rn, uint32_t *dropped)
{
	uint8_t raw[OL_RING_REC];
	int rc;

	*dropped = 0;
	if (!r->cur_valid || r->force_new || r->head_rn - r->cur_base >= r->slots) {
		rc = open_page(r, dropped);
		if (rc != 0) {
			return rc;
		}
	}
	ol_rec_pack(rec, raw);
	rc = r->fl->write(r->fl->ctx, slot_off(r, r->cur_page, r->head_rn - r->cur_base), raw, sizeof(raw));
	if (rc != 0) {
		/* The slot may be torn now: its number is used up either way. */
		r->head_rn++;
		return rc;
	}
	*rn = r->head_rn;
	r->head_rn++;
	return 0;
}

/* Page index holding rn, or -1. */
static int find_page(const ol_ring_t *r, uint32_t rn)
{
	uint32_t i;

	for (i = 0; i < r->npages; i++) {
		if (r->page_ok[i] && rn >= r->page_base[i] && rn - r->page_base[i] < r->slots) {
			return (int)i;
		}
	}
	return -1;
}

static bool read_rn(const ol_ring_t *r, uint32_t rn, ol_rec_t *rec)
{
	uint8_t raw[OL_RING_REC];
	int p = find_page(r, rn);

	if (p < 0) {
		return false;
	}
	if (r->fl->read(r->fl->ctx, slot_off(r, (uint32_t)p, rn - r->page_base[p]), raw, sizeof(raw)) != 0) {
		return false;
	}
	if (slot_state(raw) != SLOT_OK) {
		return false;
	}
	ol_rec_unpack(raw, rec);
	return true;
}

size_t ol_ring_read(const ol_ring_t *r, uint32_t from_rn, ol_rec_t *out, uint32_t *rns, size_t max)
{
	size_t n = 0;
	uint32_t rn = ol_max_u32(from_rn, r->oldest_rn);

	for (; rn < r->head_rn && n < max; rn++) {
		if (read_rn(r, rn, &out[n])) {
			rns[n] = rn;
			n++;
		}
	}
	return n;
}

bool ol_ring_ack(ol_ring_t *r, uint32_t acked_rn)
{
	uint32_t nt;

	if (acked_rn >= r->head_rn) {
		nt = r->head_rn;
	} else {
		nt = acked_rn + 1u;
	}
	if (nt > r->tail_rn) {
		r->tail_rn = nt;
		return true;
	}
	return false;
}

int ol_ring_wipe(ol_ring_t *r, uint32_t *last_erased)
{
	uint32_t i;
	int rc;

	for (i = 0; i < r->npages; i++) {
		rc = r->fl->erase(r->fl->ctx, page_off(r, i), r->fl->page_size);
		if (rc != 0) {
			return rc;
		}
		r->page_ok[i] = false;
		r->page_base[i] = 0;
	}
	r->cur_valid = false;
	r->force_new = false;
	r->oldest_rn = r->head_rn;
	r->tail_rn = r->head_rn;
	*last_erased = r->head_rn - 1u;
	return 0;
}

bool ol_ring_find_nearest(const ol_ring_t *r, uint32_t t, uint32_t max_dt, uint8_t need, uint8_t forbid,
			  ol_rec_t *rec)
{
	bool found = false;
	uint32_t best = 0, rn;
	ol_rec_t x;

	for (rn = r->oldest_rn; rn < r->head_rn; rn++) {
		uint32_t dt;

		if (!read_rn(r, rn, &x) || (x.fl & need) != need || (x.fl & forbid) != 0u ||
		    (x.fl & OL_FL_NOCLOCK) != 0u) {
			continue;
		}
		dt = x.t >= t ? x.t - t : t - x.t;
		if (dt <= max_dt && (!found || dt < best)) {
			best = dt;
			*rec = x;
			found = true;
		}
	}
	return found;
}
