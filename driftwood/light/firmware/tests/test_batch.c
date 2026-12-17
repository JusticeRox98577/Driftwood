#include "ol_batch.h"
#include "ol_test.h"

#define NMAX 4000

static ol_rd_t rd[NMAX];
static ol_rd_t back[NMAX];
static ol_seg_t seg[OL_MAX_SEGMENTS];
static uint8_t body[OL_FRAME_MAX];

/* Decode key 7 of a body back into readings (rn, t, mv, fl). Returns the count or -1. */
static int decode_readings(const uint8_t *p, size_t n, ol_rd_t *out, size_t cap)
{
	ol_cbor_r_t r;
	size_t nk, k, cnt = 0;

	ol_cbor_r_init(&r, p, n);
	if (!ol_cbor_get_map(&r, &nk)) {
		return -1;
	}
	for (k = 0; k < nk; k++) {
		uint64_t key;

		if (!ol_cbor_get_uint(&r, &key)) {
			return -1;
		}
		if (key != 7u) {
			if (!ol_cbor_skip(&r)) {
				return -1;
			}
			continue;
		}
		{
			size_t ns, s;

			if (!ol_cbor_get_array(&r, &ns)) {
				return -1;
			}
			for (s = 0; s < ns; s++) {
				size_t six, nd, i;
				uint64_t rn0, t0, step, fl, mv0;
				int64_t mv;

				if (!ol_cbor_get_array(&r, &six) || six != 6u || !ol_cbor_get_uint(&r, &rn0) ||
				    !ol_cbor_get_uint(&r, &t0) || !ol_cbor_get_uint(&r, &step) ||
				    !ol_cbor_get_uint(&r, &fl) || !ol_cbor_get_uint(&r, &mv0) ||
				    !ol_cbor_get_array(&r, &nd)) {
					return -1;
				}
				mv = (int64_t)mv0;
				for (i = 0; i <= nd; i++) {
					int64_t d = 0;

					if (i > 0 && !ol_cbor_get_int(&r, &d)) {
						return -1;
					}
					mv += d;
					if (cnt >= cap) {
						return -1;
					}
					out[cnt].rn = (uint32_t)(rn0 + i);
					out[cnt].t = (uint32_t)(t0 + i * step);
					out[cnt].mv = (uint16_t)mv;
					out[cnt].fl = (uint8_t)fl;
					cnt++;
				}
			}
		}
	}
	return r.err ? -1 : (int)cnt;
}

/* 400 / 413 handling (P4.1): one refused field can never stop every upload. */
static void test_badreq(void)
{
	ol_badreq_t r;

	/* 413: halve, down to the smallest size; mode unchanged. */
	ol_badreq_init(&r);
	CHECK_EQ(r.frame_max, OL_FRAME_MAX);
	CHECK_EQ(ol_badreq_answer(&r, 413, 8000, true, true), OL_BR_NONE);
	CHECK_EQ(r.frame_max, 4000);
	CHECK_EQ(ol_badreq_answer(&r, 413, 1500, true, true), OL_BR_NONE);
	CHECK_EQ(r.frame_max, OL_BATCH_FRAME_MIN);
	CHECK_EQ(r.mode, OL_FM_NORMAL);
	CHECK_EQ(ol_badreq_answer(&r, 200, 900, true, true), OL_BR_NONE);
	CHECK_EQ(r.frame_max, OL_FRAME_MAX);

	/* A refused hello (for example an ICCID with a filler letter) on a small boot frame:
	 * status-only probe, then records without hello, then the hello is dropped. */
	ol_badreq_init(&r);
	CHECK_EQ(ol_badreq_answer(&r, 400, 151, true, true), OL_BR_NONE);
	CHECK_EQ(r.mode, OL_FM_STATUS_ONLY);
	CHECK_EQ(r.frame_max, OL_BATCH_FRAME_MIN);
	CHECK_EQ(ol_badreq_answer(&r, 200, 70, false, false), OL_BR_NONE);
	CHECK_EQ(r.mode, OL_FM_NO_HELLO);
	CHECK_EQ(ol_badreq_answer(&r, 200, 300, false, true), OL_BR_DROP_HELLO);
	CHECK_EQ(r.mode, OL_FM_NORMAL);
	CHECK_EQ(r.frame_max, OL_FRAME_MAX);

	/* Refused records (for example a segment the server rejects) in a large frame:
	 * halve to the smallest size, probe, then skip the oldest batch. */
	ol_badreq_init(&r);
	CHECK_EQ(ol_badreq_answer(&r, 400, 8100, false, true), OL_BR_NONE);
	CHECK_EQ(r.frame_max, 4050);
	CHECK_EQ(ol_badreq_answer(&r, 400, 4000, false, true), OL_BR_NONE);
	CHECK_EQ(r.frame_max, 2000);
	CHECK_EQ(ol_badreq_answer(&r, 400, 1990, false, true), OL_BR_NONE);
	CHECK_EQ(r.frame_max, OL_BATCH_FRAME_MIN);
	CHECK_EQ(r.mode, OL_FM_NORMAL);
	CHECK_EQ(ol_badreq_answer(&r, 400, 1020, false, true), OL_BR_NONE);
	CHECK_EQ(r.mode, OL_FM_STATUS_ONLY);
	CHECK_EQ(ol_badreq_answer(&r, 200, 70, false, false), OL_BR_NONE);
	CHECK_EQ(ol_badreq_answer(&r, 400, 1000, false, true), OL_BR_SKIP_BATCH);
	CHECK_EQ(r.mode, OL_FM_NORMAL);
	CHECK_EQ(r.frame_max, OL_BATCH_FRAME_MIN); /* until a 200 */
	/* The next (good) batch goes through and frames grow again. */
	CHECK_EQ(ol_badreq_answer(&r, 200, 1000, false, true), OL_BR_NONE);
	CHECK_EQ(r.frame_max, OL_FRAME_MAX);
	/* Hello and the oldest records both refused: the batch is skipped first, and the
	 * hello is dropped on the next round. */
	ol_badreq_init(&r);
	CHECK_EQ(ol_badreq_answer(&r, 400, 600, true, true), OL_BR_NONE);
	CHECK_EQ(ol_badreq_answer(&r, 200, 70, false, false), OL_BR_NONE);
	CHECK_EQ(ol_badreq_answer(&r, 400, 1000, false, true), OL_BR_SKIP_BATCH);
	CHECK_EQ(ol_badreq_answer(&r, 400, 600, true, true), OL_BR_NONE);
	CHECK_EQ(r.mode, OL_FM_STATUS_ONLY);
	CHECK_EQ(ol_badreq_answer(&r, 200, 70, false, false), OL_BR_NONE);
	CHECK_EQ(ol_badreq_answer(&r, 200, 900, false, true), OL_BR_DROP_HELLO);

	/* A server that refuses everything (even the status): status-only frames, nothing dropped. */
	ol_badreq_init(&r);
	CHECK_EQ(ol_badreq_answer(&r, 400, 600, true, true), OL_BR_NONE);
	CHECK_EQ(ol_badreq_answer(&r, 400, 70, false, false), OL_BR_NONE);
	CHECK_EQ(r.mode, OL_FM_STATUS_ONLY);
	CHECK_EQ(ol_badreq_answer(&r, 400, 70, false, false), OL_BR_NONE);
	CHECK_EQ(r.mode, OL_FM_STATUS_ONLY);
	/* No records pending at the no-hello step and a 400: back to probing, nothing skipped. */
	ol_badreq_init(&r);
	CHECK_EQ(ol_badreq_answer(&r, 400, 151, false, false), OL_BR_NONE);
	CHECK_EQ(ol_badreq_answer(&r, 200, 70, false, false), OL_BR_NONE);
	CHECK_EQ(ol_badreq_answer(&r, 400, 70, false, false), OL_BR_NONE);
	CHECK_EQ(r.mode, OL_FM_STATUS_ONLY);
	/* Other answers change nothing. */
	ol_badreq_init(&r);
	CHECK_EQ(ol_badreq_answer(&r, 503, 8000, true, true), OL_BR_NONE);
	CHECK_EQ(ol_badreq_answer(&r, 401, 8000, true, true), OL_BR_NONE);
	CHECK_EQ(r.frame_max, OL_FRAME_MAX);
	CHECK_EQ(r.mode, OL_FM_NORMAL);
}

void test_batch(void)
{
	ol_status_t st;
	ol_up_body_t b;
	ol_batch_limits_t lim;
	ol_event_t ev[300];
	size_t nseg = 0, bytes = 0, used, size, i, round;
	uint32_t seed = 777u;

	memset(&st, 0, sizeof(st));
	st.fw[0] = 1;
	st.mode = 1;

	/* Segment boundaries: flag change, step change, off schedule, missing record number. */
	for (i = 0; i < 12; i++) {
		rd[i].rn = 100 + (uint32_t)i;
		rd[i].t = 1000 + 300 * (uint32_t)i;
		rd[i].mv = 12500;
		rd[i].fl = 2;
	}
	rd[3].fl = 3;             /* flags change at 3, back at 4 */
	rd[6].t = rd[5].t + 60;   /* step change */
	for (i = 7; i < 12; i++) {
		rd[i].t = rd[i - 1].t + 60;
	}
	rd[9].rn = 200;           /* gap: torn record skipped */
	rd[10].rn = 201;
	rd[11].rn = 202;
	used = ol_batch_plan_readings(rd, 12, 4000, 3000, seg, OL_MAX_SEGMENTS, &nseg, &bytes);
	CHECK_EQ(used, 12);
	/* [0-2] [3] [4-5] [6-8] [9-11] */
	CHECK_EQ(nseg, 5);
	CHECK_EQ(seg[0].count, 3);
	CHECK_EQ(seg[1].count, 1);
	CHECK_EQ(seg[2].count, 2);
	CHECK_EQ(seg[2].step, 300);
	CHECK_EQ(seg[3].start, 6);
	CHECK_EQ(seg[3].step, 60);
	CHECK_EQ(seg[4].start, 9);
	/* Off schedule inside a run */
	for (i = 0; i < 5; i++) {
		rd[i].rn = (uint32_t)i + 1;
		rd[i].t = 1000 + 300 * (uint32_t)i;
		rd[i].fl = 0;
	}
	rd[3].t += 7;
	rd[4].t += 7;
	used = ol_batch_plan_readings(rd, 5, 4000, 3000, seg, OL_MAX_SEGMENTS, &nseg, &bytes);
	CHECK_EQ(nseg, 2);
	CHECK_EQ(seg[1].start, 3);
	/* Time going backwards (clock corrected) starts a segment. */
	rd[4].t = rd[3].t - 100;
	used = ol_batch_plan_readings(rd, 5, 4000, 3000, seg, OL_MAX_SEGMENTS, &nseg, &bytes);
	CHECK_EQ(nseg, 3);
	/* A clock correction of more than a day between two readings with the same flags:
	 * two segments, never a step the server refuses (> 86400). */
	rd[0].rn = 50;
	rd[0].t = 1794000000u;
	rd[0].fl = 2;
	rd[1].rn = 51;
	rd[1].t = 1794000000u + 173100u;
	rd[1].fl = 2;
	rd[2].rn = 52;
	rd[2].t = rd[1].t + 300u;
	rd[2].fl = 2;
	used = ol_batch_plan_readings(rd, 3, 4000, 3000, seg, OL_MAX_SEGMENTS, &nseg, &bytes);
	CHECK_EQ(used, 3);
	CHECK_EQ(nseg, 2);
	CHECK_EQ(seg[1].start, 1);
	CHECK_EQ(seg[1].step, 300);
	/* Exactly one day still joins. */
	rd[1].t = rd[0].t + OL_SEG_STEP_MAX;
	rd[2].t = rd[1].t + OL_SEG_STEP_MAX;
	used = ol_batch_plan_readings(rd, 3, 4000, 3000, seg, OL_MAX_SEGMENTS, &nseg, &bytes);
	CHECK_EQ(nseg, 1);
	CHECK_EQ(seg[0].step, OL_SEG_STEP_MAX);
	/* Segment cap */
	for (i = 0; i < 200; i++) {
		rd[i].rn = (uint32_t)i + 1;
		rd[i].t = 1000 + 300 * (uint32_t)i;
		rd[i].fl = (uint8_t)(i & 1u);
	}
	used = ol_batch_plan_readings(rd, 200, 8000, 3000, seg, OL_MAX_SEGMENTS, &nseg, &bytes);
	CHECK_EQ(nseg, OL_MAX_SEGMENTS);
	CHECK_EQ(used, OL_MAX_SEGMENTS);
	/* Reading cap */
	for (i = 0; i < NMAX; i++) {
		rd[i].rn = (uint32_t)i + 1;
		rd[i].t = 1000 + 60 * (uint32_t)i;
		rd[i].mv = 12500;
		rd[i].fl = 0;
	}
	used = ol_batch_plan_readings(rd, NMAX, 100000, 5000, seg, OL_MAX_SEGMENTS, &nseg, &bytes);
	CHECK_EQ(used, OL_MAX_READINGS);
	/* Nothing fits */
	used = ol_batch_plan_readings(rd, 10, 5, 3000, seg, OL_MAX_SEGMENTS, &nseg, &bytes);
	CHECK_EQ(used, 0);
	CHECK_EQ(bytes, 0);

	/* Random batches: size exact, within budget, lossless round trip. */
	for (round = 0; round < 3000u; round++) {
		size_t n = 1 + t_rand(&seed) % 3500u, nev = t_rand(&seed) % 40u, nused = 0;
		size_t frame_max = 200 + t_rand(&seed) % (OL_FRAME_MAX - 200);
		uint32_t t = 1794000000u + t_rand(&seed) % 1000000u, rn = 1 + t_rand(&seed) % 100000u;
		int32_t mv = 11000 + (int32_t)(t_rand(&seed) % 4000u);
		uint8_t fl = 2;
		int got;

		for (i = 0; i < n; i++) {
			uint32_t r = t_rand(&seed);

			if (r % 50u == 0u) {
				fl = (uint8_t)(t_rand(&seed) & 0x5fu);
			}
			if (r % 97u == 0u) {
				rn += 1 + t_rand(&seed) % 3u;
			} else {
				rn++;
			}
			t += (r % 31u == 0u) ? 60u + t_rand(&seed) % 900u : 300u;
			if (r % 389u == 0u) {
				t += 80000u + t_rand(&seed) % 200000u; /* clock corrected, or a long gap */
			}
			mv += (int32_t)(t_rand(&seed) % 41u) - 20;
			if (r % 211u == 0u) {
				mv += (int32_t)(t_rand(&seed) % 3000u) - 1500;
			}
			if (mv < 0) {
				mv = 0;
			}
			if (mv > 30000) {
				mv = 30000;
			}
			rd[i].rn = rn;
			rd[i].t = t;
			rd[i].mv = (uint16_t)mv;
			rd[i].fl = fl;
		}
		for (i = 0; i < nev; i++) {
			ev[i].ern = 1000 + (uint32_t)i;
			ev[i].t = t;
			ev[i].type = (uint8_t)(1 + i % 16);
			ev[i].nv = (uint8_t)(i % 3);
			ev[i].v1 = (int32_t)(t_rand(&seed) % 100000u) - 50000;
			ev[i].v2 = (int32_t)(t_rand(&seed) % 1000u);
		}
		memset(&b, 0, sizeof(b));
		b.now = t;
		b.up = 123456;
		b.boot = 9;
		b.why = OL_WHY_BACKLOG;
		b.status = &st;
		lim.max_body = ol_batch_body_budget(frame_max);
		lim.max_readings = 1 + t_rand(&seed) % 3000u;
		lim.max_events = OL_MAX_EVENTS;
		lim.max_sessions = OL_MAX_SESSIONS;
		size = ol_batch_fill(&b, &lim, ev, nev, NULL, 0, rd, n, seg, OL_MAX_SEGMENTS, &nused);
		if (size == 0u) {
			CHECK(lim.max_body < 60u);
			continue;
		}
		CHECK(size <= lim.max_body);
		CHECK(nused <= lim.max_readings);
		for (i = 0; i < b.nseg; i++) {
			if (seg[i].step > OL_SEG_STEP_MAX) {
				CHECK(0);
				break;
			}
		}
		CHECK_EQ(ol_up_body_encode(&b, body, sizeof(body)), size);
		got = decode_readings(body, size, back, NMAX);
		CHECK_EQ(got, (int)nused);
		if (got == (int)nused) {
			for (i = 0; i < nused; i++) {
				if (back[i].rn != rd[i].rn || back[i].t != rd[i].t || back[i].mv != rd[i].mv ||
				    back[i].fl != rd[i].fl) {
					CHECK(0);
					break;
				}
			}
		}
		/* The frame around it stays within the frame limit. */
		{
			static uint8_t frame[OL_FRAME_MAX + 64];
			static const uint8_t key[32] = {1};
			static const uint8_t did[8] = {1, 2, 3, 4, 5, 6, 7, 8};
			size_t fl2 = ol_frame_build(frame, sizeof(frame), did, 0xffffffffu, body, size, t_mac, (void *)key);

			CHECK(fl2 > 0u && fl2 <= frame_max);
		}
	}

	test_badreq();
}
