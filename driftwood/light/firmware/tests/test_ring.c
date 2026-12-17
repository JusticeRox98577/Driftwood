#include "ol_disclog.h"
#include "ol_ring.h"
#include "ol_test.h"

static uint8_t mem[8 * 4096];

static ol_rec_t mk(uint32_t i)
{
	ol_rec_t r;

	r.t = 1795000000u + 300u * i;
	r.mv = (uint16_t)(12000u + i % 1000u);
	r.fl = (uint8_t)((i % 0x80u) & 0x5Fu); /* never OL_FL_NOCLOCK */
	r.boot8 = (uint8_t)i;
	return r;
}

static void test_ring_basic(void)
{
	t_flash_t f;
	ol_flash_t ops;
	ol_ring_t r;
	ol_rec_t rec, out[600];
	uint32_t rns[600], rn = 0, dropped = 0, i, last = 0;
	size_t n;
	uint8_t raw[8];

	/* Pack: word 2 can never be all ones (flag bit 7 forced to 0). */
	rec.t = 0xffffffffu;
	rec.mv = 0xffffu;
	rec.fl = 0xffu;
	rec.boot8 = 0xffu;
	ol_rec_pack(&rec, raw);
	CHECK(!(raw[4] == 0xff && raw[5] == 0xff && raw[6] == 0xff && raw[7] == 0xff));

	t_flash_init(&f, &ops, mem, 4 * 4096, 4096);
	CHECK_EQ(ol_ring_mount(&r, &ops, 0, 0), 0);
	CHECK_EQ(r.head_rn, 1); /* numbers start at 1 */
	CHECK_EQ(ol_ring_capacity(&r), 4 * 510);
	CHECK_EQ(ol_ring_pending(&r), 0);
	for (i = 0; i < 1000; i++) {
		rec = mk(i);
		CHECK_EQ(ol_ring_append(&r, &rec, &rn, &dropped), 0);
		CHECK_EQ(rn, i + 1);
		CHECK_EQ(dropped, 0);
	}
	CHECK_EQ(ol_ring_pending(&r), 1000);
	n = ol_ring_read(&r, 1, out, rns, 600);
	CHECK_EQ(n, 600);
	CHECK_EQ(rns[0], 1);
	CHECK_EQ(rns[599], 600);
	CHECK_EQ(out[599].mv, mk(599).mv);
	CHECK_EQ(out[599].fl, mk(599).fl);
	CHECK_EQ(out[599].t, mk(599).t);
	CHECK(ol_ring_ack(&r, 400));
	CHECK(!ol_ring_ack(&r, 300)); /* never moves back */
	CHECK_EQ(ol_ring_pending(&r), 600);
	CHECK(ol_ring_ack(&r, 99999)); /* acks beyond head clamp to head */
	CHECK_EQ(ol_ring_pending(&r), 0);
	r.tail_rn = 401; /* back to the state "acked up to 400" */

	/* Reboot: mount again with the persisted tail. */
	CHECK_EQ(ol_ring_mount(&r, &ops, 1, 401), 0);
	CHECK_EQ(r.head_rn, 1001);
	CHECK_EQ(r.tail_rn, 401);
	CHECK_EQ(r.oldest_rn, 1);
	rec = mk(1000);
	CHECK_EQ(ol_ring_append(&r, &rec, &rn, &dropped), 0);
	CHECK_EQ(rn, 1001);

	/* Torn write: only the first word lands; the slot is skipped and its number used up. */
	f.torn_next = 1;
	rec = mk(1001);
	CHECK(ol_ring_append(&r, &rec, &rn, &dropped) != 0);
	rec = mk(1002);
	CHECK_EQ(ol_ring_append(&r, &rec, &rn, &dropped), 0);
	CHECK_EQ(rn, 1003);
	CHECK_EQ(ol_ring_mount(&r, &ops, 1, 401), 0);
	CHECK_EQ(r.head_rn, 1004);
	n = ol_ring_read(&r, 1000, out, rns, 10);
	CHECK_EQ(n, 3);
	CHECK_EQ(rns[0], 1000);
	CHECK_EQ(rns[1], 1001);
	CHECK_EQ(rns[2], 1003);

	/* Nearest resting reading to a time (trim reference). */
	CHECK(ol_ring_find_nearest(&r, mk(500).t + 100u, 600, 0, 0, &rec));
	CHECK_EQ(rec.t, mk(500).t);
	CHECK(!ol_ring_find_nearest(&r, mk(2000).t, 600, 0, 0, &rec));

	/* Wipe: everything gone, numbers continue. */
	CHECK_EQ(ol_ring_wipe(&r, &last), 0);
	CHECK_EQ(last, 1003);
	CHECK_EQ(ol_ring_pending(&r), 0);
	CHECK_EQ(ol_ring_read(&r, 0, out, rns, 10), 0);
	CHECK_EQ(ol_ring_mount(&r, &ops, last + 1u, last + 1u), 0); /* floor persisted by the caller */
	CHECK_EQ(r.head_rn, 1004);
	rec = mk(7);
	CHECK_EQ(ol_ring_append(&r, &rec, &rn, &dropped), 0);
	CHECK_EQ(rn, 1004);
	/* A floor above the scanned head starts a new page; numbers are never reused. */
	CHECK_EQ(ol_ring_mount(&r, &ops, 5000, 0), 0);
	CHECK_EQ(r.head_rn, 5000);
	CHECK_EQ(ol_ring_append(&r, &rec, &rn, &dropped), 0);
	CHECK_EQ(rn, 5000);
	CHECK_EQ(ol_ring_mount(&r, &ops, 1, 0), 0);
	CHECK_EQ(r.head_rn, 5001);
}

static void test_ring_overflow(void)
{
	t_flash_t f;
	ol_flash_t ops;
	ol_ring_t r;
	ol_rec_t rec, out[64];
	uint32_t rns[64], rn = 0, dropped = 0, total_dropped = 0, i;
	size_t n;

	/* 3 small pages of 14 slots each. */
	t_flash_init(&f, &ops, mem, 3 * 128, 128);
	CHECK_EQ(ol_ring_mount(&r, &ops, 1, 0), 0);
	CHECK_EQ(r.slots, 14);
	for (i = 0; i < 100; i++) {
		rec = mk(i);
		CHECK_EQ(ol_ring_append(&r, &rec, &rn, &dropped), 0);
		total_dropped += dropped;
	}
	CHECK_EQ(r.head_rn, 101);
	/* The newest page is partly filled; the two older pages are full. */
	n = ol_ring_read(&r, 0, out, rns, 64);
	CHECK(n >= 28 && n <= 42);
	CHECK_EQ(rns[n - 1], 100);
	CHECK_EQ(rns[0], r.oldest_rn);
	CHECK_EQ(r.tail_rn, r.oldest_rn);
	CHECK_EQ(total_dropped, r.oldest_rn - 1u); /* every lost record was counted once */
	/* Acked records are not counted as dropped. */
	CHECK(ol_ring_ack(&r, 100));
	total_dropped = 0;
	for (i = 0; i < 30; i++) {
		rec = mk(i);
		CHECK_EQ(ol_ring_append(&r, &rec, &rn, &dropped), 0);
		total_dropped += dropped;
	}
	CHECK_EQ(total_dropped, 0);
	/* Write failure on page open is reported, nothing written. */
	f.fail_writes = 1;
	for (i = 0; i < 20; i++) {
		int rc;

		rec = mk(i);
		rc = ol_ring_append(&r, &rec, &rn, &dropped);
		if (rc != 0) {
			break;
		}
	}
	CHECK(i < 20);
}

static void test_disclog(void)
{
	t_flash_t f;
	ol_flash_t ops;
	ol_dlog_t d;
	uint8_t data[64];
	uint32_t i, off;

	for (i = 0; i < 64; i++) {
		data[i] = (uint8_t)i;
	}
	t_flash_init(&f, &ops, mem, 4 * 4096, 4096);
	CHECK_EQ(ol_dlog_mount(&d, &ops), 0);
	CHECK_EQ(d.cur, 0);
	CHECK_EQ(d.off, OL_DLOG_HDR);
	CHECK_EQ(ol_dlog_append(&d, 1, OL_DLOG_F_FD, 15, 123, 456, 0x18DAF110u, data, 64), 0);
	CHECK_EQ(ol_dlog_append(&d, 4, 0, 8, 124, 456, 0x123u, data, 8), 0);
	CHECK_EQ(d.off, OL_DLOG_HDR + 80 + 24);
	off = d.off;
	/* Remount finds the end of the newest sector. */
	CHECK_EQ(ol_dlog_mount(&d, &ops), 0);
	CHECK_EQ(d.off, off);
	CHECK_EQ(mem[OL_DLOG_HDR], 80);
	CHECK_EQ(mem[OL_DLOG_HDR + 1], 1);
	CHECK_EQ(mem[OL_DLOG_HDR + 80 + 16 + 7], 7);
	/* Wrap around all sectors. */
	for (i = 0; i < 4u * 4096u / 80u + 60u; i++) {
		CHECK_EQ(ol_dlog_append(&d, 2, 0, 15, i, i, i, data, 64), 0);
	}
	CHECK(d.wraps >= 1);
	CHECK_EQ(ol_dlog_mount(&d, &ops), 0);
	CHECK(d.seq >= 5);
}

void test_ring(void)
{
	test_ring_basic();
	test_ring_overflow();
	test_disclog();
}
