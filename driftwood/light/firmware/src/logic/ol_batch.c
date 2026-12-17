#include "ol_batch.h"

size_t ol_batch_body_budget(size_t frame_max)
{
	if (frame_max > OL_FRAME_MAX) {
		frame_max = OL_FRAME_MAX;
	}
	return frame_max > OL_FRAME_ENV_MAX ? frame_max - OL_FRAME_ENV_MAX : 0u;
}

static size_t hs(uint64_t v)
{
	return ol_cbor_head_size(v);
}

size_t ol_batch_plan_readings(const ol_rd_t *rd, size_t n, size_t budget, size_t max_readings, ol_seg_t *seg,
			      size_t seg_cap, size_t *nseg, size_t *bytes)
{
	size_t used = 0, ns = 0, total = 0, i;

	if (max_readings > OL_MAX_READINGS) {
		max_readings = OL_MAX_READINGS;
	}
	if (seg_cap > OL_MAX_SEGMENTS) {
		seg_cap = OL_MAX_SEGMENTS;
	}
	for (i = 0; i < n && used < max_readings; i++) {
		const ol_rd_t *r = &rd[i];
		bool join = false;
		uint32_t dt = 0;
		size_t delta;

		if (ns > 0u) {
			const ol_seg_t *s = &seg[ns - 1u];
			const ol_rd_t *p = &rd[i - 1u];

			/* A gap above OL_SEG_STEP_MAX (for example readings on either side of a
			 * clock correction) starts a new segment: the server refuses such a step. */
			if (r->fl == p->fl && r->rn == p->rn + 1u && r->t >= p->t && r->t - p->t <= OL_SEG_STEP_MAX) {
				dt = r->t - p->t;
				join = (s->count == 1u) || (dt == s->step);
			}
		}
		if (join) {
			ol_seg_t *s = &seg[ns - 1u];
			int64_t d = (int64_t)r->mv - (int64_t)rd[i - 1u].mv;

			delta = ol_cbor_int_size(d) + hs(s->count) - hs(s->count - 1u);
			if (s->count == 1u) {
				delta += hs(dt) - hs(0);
			}
			if (total + delta > budget) {
				break;
			}
			if (s->count == 1u) {
				s->step = dt;
			}
			s->count++;
		} else {
			size_t fixed;

			if (ns >= seg_cap) {
				break;
			}
			fixed = 1u + hs(r->rn) + hs(r->t) + hs(0) + hs(r->fl) + hs(r->mv) + hs(0);
			if (ns == 0u) {
				delta = 1u + hs(1) + fixed; /* key 7 + array head */
			} else {
				delta = fixed + hs(ns + 1u) - hs(ns);
			}
			if (total + delta > budget) {
				break;
			}
			seg[ns].start = (uint32_t)i;
			seg[ns].count = 1u;
			seg[ns].step = 0u;
			ns++;
		}
		total += delta;
		used++;
	}
	*nseg = ns;
	*bytes = total;
	return used;
}

size_t ol_batch_fill(ol_up_body_t *b, const ol_batch_limits_t *lim, const ol_event_t *ev, size_t nev,
		     const ol_session_t *ss, size_t nss, const ol_rd_t *rd, size_t nrd, ol_seg_t *seg, size_t seg_cap,
		     size_t *nrd_used)
{
	size_t base, remaining, ne = 0, evb = 0, nsx = 0, ssb = 0, nseg = 0, rb = 0, nr, size;
	size_t max_ev = lim->max_events > OL_MAX_EVENTS ? OL_MAX_EVENTS : lim->max_events;
	size_t max_ss = lim->max_sessions > OL_MAX_SESSIONS ? OL_MAX_SESSIONS : lim->max_sessions;

	*nrd_used = 0;
	b->rd = rd;
	b->seg = seg;
	b->nseg = 0;
	b->ev = ev;
	b->nev = 0;
	b->ss = ss;
	b->nss = 0;

	base = ol_up_body_encode(b, NULL, 0);
	if (base == 0u || base > lim->max_body) {
		return 0;
	}
	remaining = lim->max_body - base;

	while (ne < nev && ne < max_ev) {
		size_t sz = ol_event_size(&ev[ne]);

		if (1u + hs(ne + 1u) + evb + sz > remaining) {
			break;
		}
		evb += sz;
		ne++;
	}
	if (ne > 0u) {
		remaining -= 1u + hs(ne) + evb;
	}
	while (nsx < nss && nsx < max_ss) {
		size_t sz = ol_session_size(&ss[nsx]);

		if (1u + hs(nsx + 1u) + ssb + sz > remaining) {
			break;
		}
		ssb += sz;
		nsx++;
	}
	if (nsx > 0u) {
		remaining -= 1u + hs(nsx) + ssb;
	}
	nr = ol_batch_plan_readings(rd, nrd, remaining, lim->max_readings, seg, seg_cap, &nseg, &rb);

	b->nev = ne;
	b->nss = nsx;
	b->nseg = nseg;
	size = ol_up_body_encode(b, NULL, 0);
	if (size == 0u || size > lim->max_body) {
		return 0; /* cannot happen if the size arithmetic is right; tests check it */
	}
	*nrd_used = nr;
	return size;
}

/* ---------------- 400 / 413 handling (P4.1) ---------------- */

void ol_badreq_init(ol_badreq_t *r)
{
	r->frame_max = OL_FRAME_MAX;
	r->mode = OL_FM_NORMAL;
	r->suspect_hello = false;
}

static size_t halve(size_t frame_max, size_t frame_len)
{
	size_t base = frame_len < frame_max ? frame_len : frame_max;

	base /= 2u;
	return base < OL_BATCH_FRAME_MIN ? OL_BATCH_FRAME_MIN : base;
}

ol_badreq_act_t ol_badreq_answer(ol_badreq_t *r, int http_status, size_t frame_len, bool had_hello,
				 bool had_content)
{
	ol_badreq_act_t act = OL_BR_NONE;

	switch (http_status) {
	case 200:
		if (r->mode == OL_FM_STATUS_ONLY) {
			r->mode = OL_FM_NO_HELLO; /* the status is fine: now the oldest records, no hello */
			break;
		}
		if (r->mode == OL_FM_NO_HELLO && r->suspect_hello) {
			act = OL_BR_DROP_HELLO; /* the same records went through without hello */
		}
		r->mode = OL_FM_NORMAL;
		r->suspect_hello = false;
		r->frame_max = OL_FRAME_MAX;
		break;
	case 400:
		if (r->mode == OL_FM_NORMAL) {
			if (frame_len > OL_BATCH_FRAME_MIN && r->frame_max > OL_BATCH_FRAME_MIN) {
				r->frame_max = halve(r->frame_max, frame_len); /* maybe a content cap */
			} else {
				r->frame_max = OL_BATCH_FRAME_MIN;
				r->mode = OL_FM_STATUS_ONLY;
				r->suspect_hello = had_hello;
			}
		} else if (r->mode == OL_FM_NO_HELLO) {
			if (had_content) {
				act = OL_BR_SKIP_BATCH; /* the oldest records themselves are refused */
				r->mode = OL_FM_NORMAL; /* stays at the smallest size until a 200 */
			} else {
				r->mode = OL_FM_STATUS_ONLY; /* nothing left to blame: probe again */
			}
		}
		/* OL_FM_STATUS_ONLY: the status is refused; stay (nothing to drop). */
		break;
	case 413:
		r->frame_max = halve(r->frame_max, frame_len);
		break;
	default:
		break;
	}
	return act;
}
