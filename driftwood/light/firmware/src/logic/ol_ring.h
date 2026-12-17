/*
 * 12V reading ring buffer on a flash partition (D2.1: keep at least 30 days;
 * D10: a record is freed only when a verified reply acks it).
 *
 * Layout: the partition is split into erase pages. Each page starts with a
 * 16-byte header {magic, base_rn, ~base_rn, 0} followed by 8-byte record
 * slots. A slot's record number is base_rn + slot index. An all-0xFF slot is
 * empty; a slot whose second word is still 0xFFFFFFFF but whose first word is
 * not is a torn write (power lost mid-write): its record number is used up
 * and it is skipped when reading.
 *
 * When the ring is full the oldest page is erased (oldest readings dropped
 * first, event 12 ring_overflow with the number of unacked records lost).
 *
 * Flash access goes through ol_flash_t, so the same code runs on the device
 * (Zephyr flash_area) and in the host tests (RAM).
 */
#ifndef OL_RING_H
#define OL_RING_H

#include "ol_common.h"

typedef struct {
	int (*read)(void *ctx, uint32_t off, void *dst, size_t len);
	int (*write)(void *ctx, uint32_t off, const void *src, size_t len);
	int (*erase)(void *ctx, uint32_t off, size_t len);
	void *ctx;
	uint32_t size;      /* partition size, bytes */
	uint32_t page_size; /* erase unit, bytes */
} ol_flash_t;

/* One stored reading (8 bytes on flash, little-endian words). */
typedef struct {
	uint32_t t;     /* Unix s, or uptime s when fl has OL_FL_NOCLOCK */
	uint16_t mv;
	uint8_t fl;     /* bit 7 is always 0, so word 2 can never read 0xFFFFFFFF */
	uint8_t boot8;  /* low 8 bits of the boot counter (to convert uptime times later) */
} ol_rec_t;

#define OL_RING_MAGIC 0x31524C4FUL /* "OLR1" */
#define OL_RING_HDR 16u
#define OL_RING_REC 8u

#define OL_RING_MAX_PAGES 64u

typedef struct {
	const ol_flash_t *fl;
	uint32_t npages;
	uint32_t slots;      /* records per page */
	uint32_t head_rn;    /* record number of the next record to write */
	uint32_t oldest_rn;  /* oldest record number physically present */
	uint32_t tail_rn;    /* oldest record not yet acked */
	uint32_t cur_page;   /* page that holds head_rn - 1 (or will hold head_rn) */
	uint32_t cur_base;   /* base_rn of cur_page */
	bool cur_valid;      /* cur_page has a header */
	bool force_new;      /* next append opens a new page (record numbers jumped) */
	bool page_ok[OL_RING_MAX_PAGES];
	uint32_t page_base[OL_RING_MAX_PAGES];
} ol_ring_t;

/*
 * Mount: scan page headers, find the newest page and its first empty slot.
 * rn_floor: the persisted lowest record number allowed for new records (so
 * numbers are never reused, even after the ring was erased).
 * acked_tail: the persisted tail (oldest unacked record).
 * Record numbers start at 1 (the server's high-water mark starts at 0).
 * Returns 0 or a negative error.
 */
int ol_ring_mount(ol_ring_t *r, const ol_flash_t *fl, uint32_t rn_floor, uint32_t acked_tail);

/* Capacity in records (whole partition). */
uint32_t ol_ring_capacity(const ol_ring_t *r);

/*
 * Append one record. *rn gets its record number; *dropped the number of
 * unacked records lost to make room (0 normally). Returns 0 or an error.
 */
int ol_ring_append(ol_ring_t *r, const ol_rec_t *rec, uint32_t *rn, uint32_t *dropped);

/* Number of records waiting to be acked. */
uint32_t ol_ring_pending(const ol_ring_t *r);

/*
 * Read up to max valid records with rn >= from_rn (oldest first), skipping
 * torn slots. Returns the count; rns[i] gets each record number.
 */
size_t ol_ring_read(const ol_ring_t *r, uint32_t from_rn, ol_rec_t *out, uint32_t *rns, size_t max);

/* Free every record with rn <= acked_rn. Returns true if the tail moved. */
bool ol_ring_ack(ol_ring_t *r, uint32_t acked_rn);

/*
 * Erase every page (release / wipe, P2.4). Record numbers continue.
 * *last_erased = head_rn - 1 (event 16 v1). Returns 0 or an error.
 */
int ol_ring_wipe(ol_ring_t *r, uint32_t *last_erased);

/*
 * Find the record nearest to time t (Unix s) among records still on flash
 * (acked or not) with (fl & need) == need and (fl & forbid) == 0, within
 * max_dt seconds. Returns true and *rec if found.
 */
bool ol_ring_find_nearest(const ol_ring_t *r, uint32_t t, uint32_t max_dt, uint8_t need, uint8_t forbid,
			  ol_rec_t *rec);

/* Record (de)serialisation, exposed for tests. */
void ol_rec_pack(const ol_rec_t *rec, uint8_t out[OL_RING_REC]);
void ol_rec_unpack(const uint8_t in[OL_RING_REC], ol_rec_t *rec);

#endif /* OL_RING_H */
