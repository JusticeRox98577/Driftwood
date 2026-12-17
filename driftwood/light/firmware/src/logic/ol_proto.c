#include "ol_proto.h"

#include <string.h>

const uint8_t OL_LABEL_UP[6] = {'O', 'L', 'v', '1', 'u', 'p'};
const uint8_t OL_LABEL_DOWN[6] = {'O', 'L', 'v', '1', 'd', 'n'};

bool ol_ct_equal(const uint8_t *a, const uint8_t *b, size_t n)
{
	uint8_t acc = 0;
	size_t i;

	for (i = 0; i < n; i++) {
		acc |= (uint8_t)(a[i] ^ b[i]);
	}
	return acc == 0;
}

/* ---------------- Uplink body ---------------- */

static void put_status(ol_cbor_w_t *w, const ol_status_t *s)
{
	ol_cbor_put_array(w, 9);
	ol_cbor_put_array(w, 3);
	ol_cbor_put_uint(w, s->fw[0]);
	ol_cbor_put_uint(w, s->fw[1]);
	ol_cbor_put_uint(w, s->fw[2]);
	ol_cbor_put_uint(w, s->fwb);
	ol_cbor_put_uint(w, s->sv);
	ol_cbor_put_int(w, s->rsrp);
	ol_cbor_put_int(w, s->tmp);
	ol_cbor_put_uint(w, s->kb);
	ol_cbor_put_uint(w, s->pend);
	ol_cbor_put_uint(w, s->fails);
	ol_cbor_put_uint(w, s->mode);
}

size_t ol_iccid_digits(const char *in, char out[OL_ICCID_MAX + 1])
{
	size_t i, n = 0;

	for (i = 0; i < OL_MAX_STR && in[i] != '\0' && n < OL_ICCID_MAX; i++) {
		if (in[i] >= '0' && in[i] <= '9') {
			out[n++] = in[i];
		}
	}
	out[n] = '\0';
	return n;
}

size_t ol_text_clean(const char *in, char *out, size_t max)
{
	size_t i, n = 0;

	for (i = 0; i < OL_MAX_STR && in[i] != '\0' && n < max; i++) {
		if (in[i] >= 0x20 && in[i] <= 0x7E) {
			out[n++] = in[i];
		}
	}
	out[n] = '\0';
	return n;
}

static void put_hello(ol_cbor_w_t *w, const ol_hello_t *h)
{
	/* Only what the server accepts, whatever the modem returned (a field the
	 * server refuses would turn every hello frame into a 400). */
	char fw[OL_MAX_STR + 1];
	char iccid[OL_ICCID_MAX + 1];
	const size_t nfw = ol_text_clean(h->modem_fw, fw, OL_MAX_STR);
	const size_t nic = ol_iccid_digits(h->iccid, iccid);

	ol_cbor_put_map(w, 9);
	ol_cbor_put_uint(w, 1);
	ol_cbor_put_uint(w, h->hw_rev);
	ol_cbor_put_uint(w, 2);
	ol_cbor_put_uint(w, h->variant);
	ol_cbor_put_uint(w, 3);
	ol_cbor_put_tstr(w, fw, nfw);
	ol_cbor_put_uint(w, 4);
	ol_cbor_put_tstr(w, iccid, nic);
	ol_cbor_put_uint(w, 5);
	ol_cbor_put_uint(w, h->reset_reason);
	ol_cbor_put_uint(w, 6);
	if (h->has_cal) {
		ol_cbor_put_array(w, 3);
		ol_cbor_put_int(w, h->cal_gain_ppm);
		ol_cbor_put_int(w, h->cal_offset_uv);
		ol_cbor_put_uint(w, h->cal_t);
	} else {
		ol_cbor_put_null(w);
	}
	ol_cbor_put_uint(w, 7);
	ol_cbor_put_uint(w, h->ring_cap);
	ol_cbor_put_uint(w, 8);
	ol_cbor_put_uint(w, h->features);
	ol_cbor_put_uint(w, 9);
	ol_cbor_put_uint(w, h->epoch);
}

static void put_segment(ol_cbor_w_t *w, const ol_rd_t *rd, const ol_seg_t *sg)
{
	const ol_rd_t *r0 = &rd[sg->start];
	uint32_t i;

	ol_cbor_put_array(w, 6);
	ol_cbor_put_uint(w, r0->rn);
	ol_cbor_put_uint(w, r0->t);
	ol_cbor_put_uint(w, sg->step);
	ol_cbor_put_uint(w, r0->fl);
	ol_cbor_put_uint(w, r0->mv);
	ol_cbor_put_array(w, sg->count - 1u);
	for (i = 1; i < sg->count; i++) {
		ol_cbor_put_int(w, (int64_t)rd[sg->start + i].mv - (int64_t)rd[sg->start + i - 1u].mv);
	}
}

static void put_event(ol_cbor_w_t *w, const ol_event_t *e)
{
	uint8_t nv = e->nv > 2u ? 2u : e->nv;

	ol_cbor_put_array(w, 3u + nv);
	ol_cbor_put_uint(w, e->ern);
	ol_cbor_put_uint(w, e->t);
	ol_cbor_put_uint(w, e->type);
	if (nv >= 1u) {
		ol_cbor_put_int(w, e->v1);
	}
	if (nv >= 2u) {
		ol_cbor_put_int(w, e->v2);
	}
}

static void put_session(ol_cbor_w_t *w, const ol_session_t *s)
{
	uint8_t i, nm = s->nm > OL_SESS_METRICS_MAX ? (uint8_t)OL_SESS_METRICS_MAX : s->nm;
	uint8_t nb = s->nbus > OL_SESS_BUS_MAX ? (uint8_t)OL_SESS_BUS_MAX : s->nbus;

	ol_cbor_put_array(w, nb > 0u ? 6u : 5u);
	ol_cbor_put_uint(w, s->sn);
	ol_cbor_put_uint(w, s->kind);
	ol_cbor_put_uint(w, s->t0);
	ol_cbor_put_uint(w, s->t1);
	ol_cbor_put_map(w, nm);
	for (i = 0; i < nm; i++) {
		ol_cbor_put_uint(w, s->mkey[i]);
		ol_cbor_put_int(w, s->mval[i]);
	}
	if (nb > 0u) {
		ol_cbor_put_array(w, nb);
		for (i = 0; i < nb; i++) {
			ol_cbor_put_array(w, 5);
			ol_cbor_put_uint(w, s->bus[i].ch);
			ol_cbor_put_uint(w, s->bus[i].frames);
			ol_cbor_put_uint(w, s->bus[i].err);
			ol_cbor_put_uint(w, s->bus[i].fd);
			ol_cbor_put_uint(w, s->bus[i].kbps);
		}
	}
}

size_t ol_event_size(const ol_event_t *e)
{
	ol_cbor_w_t w;

	ol_cbor_w_init(&w, NULL, 0);
	put_event(&w, e);
	return w.len;
}

size_t ol_session_size(const ol_session_t *s)
{
	ol_cbor_w_t w;

	ol_cbor_w_init(&w, NULL, 0);
	put_session(&w, s);
	return w.len;
}

size_t ol_up_body_encode(const ol_up_body_t *b, uint8_t *out, size_t cap)
{
	ol_cbor_w_t w;
	size_t keys = 5, i;

	keys += b->hello ? 1u : 0u;
	keys += b->nseg > 0u ? 1u : 0u;
	keys += b->nev > 0u ? 1u : 0u;
	keys += b->nss > 0u ? 1u : 0u;

	ol_cbor_w_init(&w, out, cap);
	ol_cbor_put_map(&w, keys);
	ol_cbor_put_uint(&w, 1);
	ol_cbor_put_uint(&w, b->now);
	ol_cbor_put_uint(&w, 2);
	ol_cbor_put_uint(&w, b->up);
	ol_cbor_put_uint(&w, 3);
	ol_cbor_put_uint(&w, b->boot);
	ol_cbor_put_uint(&w, 4);
	ol_cbor_put_uint(&w, b->why);
	ol_cbor_put_uint(&w, 5);
	put_status(&w, b->status);
	if (b->hello) {
		ol_cbor_put_uint(&w, 6);
		put_hello(&w, b->hello);
	}
	if (b->nseg > 0u) {
		ol_cbor_put_uint(&w, 7);
		ol_cbor_put_array(&w, b->nseg);
		for (i = 0; i < b->nseg; i++) {
			put_segment(&w, b->rd, &b->seg[i]);
		}
	}
	if (b->nev > 0u) {
		ol_cbor_put_uint(&w, 8);
		ol_cbor_put_array(&w, b->nev);
		for (i = 0; i < b->nev; i++) {
			put_event(&w, &b->ev[i]);
		}
	}
	if (b->nss > 0u) {
		ol_cbor_put_uint(&w, 9);
		ol_cbor_put_array(&w, b->nss);
		for (i = 0; i < b->nss; i++) {
			put_session(&w, &b->ss[i]);
		}
	}
	if (w.err) {
		return 0;
	}
	return w.len;
}

/* ---------------- Frames ---------------- */

size_t ol_frame_build(uint8_t *out, size_t cap, const uint8_t did[OL_DID_LEN], uint32_t seq, const uint8_t *body,
		      size_t body_len, ol_mac_fn mac, void *ctx)
{
	uint8_t hdr[3u + OL_DID_LEN + 5u + 3u];
	uint8_t tag[OL_MAC_LEN];
	ol_cbor_w_t w;
	size_t hlen, total;

	if (body_len > OL_FRAME_MAX) {
		return 0;
	}
	if (mac(ctx, OL_LABEL_UP, did, seq, body, body_len, tag) != 0) {
		return 0;
	}
	ol_cbor_w_init(&w, hdr, sizeof(hdr));
	ol_cbor_put_array(&w, 5);
	ol_cbor_put_uint(&w, OL_PROTO_VERSION);
	ol_cbor_put_bstr(&w, did, OL_DID_LEN);
	ol_cbor_put_uint(&w, seq);
	ol_cbor_put_bstr_head(&w, body_len); /* the body bytes follow */
	hlen = w.len;
	if (w.err) {
		return 0;
	}
	total = hlen + body_len + 1u + OL_MAC_LEN;
	if (total > cap) {
		return 0;
	}
	memmove(out + hlen, body, body_len);
	memcpy(out, hdr, hlen);
	out[hlen + body_len] = (uint8_t)(0x40u | OL_MAC_LEN);
	memcpy(out + hlen + body_len + 1u, tag, OL_MAC_LEN);
	return total;
}

/* ---------------- Downlink ---------------- */

static bool get_u32(ol_cbor_r_t *r, uint32_t *v)
{
	uint64_t x;

	if (!ol_cbor_get_uint(r, &x) || x > UINT32_MAX) {
		r->err = true;
		return false;
	}
	*v = (uint32_t)x;
	return true;
}

static bool parse_settings(ol_cbor_r_t *r, ol_settings_raw_t *s)
{
	size_t n, i;

	s->present = 0;
	s->trim_shape_ok = false;
	s->trim_t = 0;
	s->trim_mv = 0;
	for (i = 0; i < OL_SK_TRIM_REF; i++) {
		s->v[i] = 0;
	}
	if (!ol_cbor_get_map(r, &n)) {
		return false;
	}
	for (i = 0; i < n; i++) {
		uint64_t key;

		if (!ol_cbor_get_uint(r, &key)) {
			return false;
		}
		if (key < OL_SK_TRIM_REF) {
			if (!ol_cbor_get_int(r, &s->v[key])) {
				return false;
			}
			s->present |= 1u << key;
		} else if (key == OL_SK_TRIM_REF) {
			size_t an;
			size_t save = r->pos;

			s->present |= 1u << OL_SK_TRIM_REF;
			if (ol_cbor_peek(r) == OL_CBOR_ARRAY && ol_cbor_get_array(r, &an) && an == 2u &&
			    ol_cbor_get_int(r, &s->trim_t) && ol_cbor_get_int(r, &s->trim_mv)) {
				s->trim_shape_ok = true;
			} else {
				/* Wrong shape: skip it whole and report it as clamped. */
				r->err = false;
				r->pos = save;
				s->trim_shape_ok = false;
				if (!ol_cbor_skip(r)) {
					return false;
				}
			}
		} else if (!ol_cbor_skip(r)) {
			return false; /* unknown keys are ignored */
		}
	}
	return !r->err;
}

int ol_down_body_parse(const uint8_t *body, size_t len, ol_down_t *d)
{
	ol_cbor_r_t r;
	size_t n, i;

	memset(d, 0, sizeof(*d));
	ol_cbor_r_init(&r, body, len);
	if (!ol_cbor_get_map(&r, &n)) {
		return OL_DOWN_BAD_BODY;
	}
	for (i = 0; i < n; i++) {
		uint64_t key;
		bool ok = true;

		if (!ol_cbor_get_uint(&r, &key)) {
			return OL_DOWN_BAD_BODY;
		}
		switch (key) {
		case 1:
			ok = get_u32(&r, &d->server_time);
			d->has_time = ok;
			break;
		case 2:
			ok = get_u32(&r, &d->ack_rn);
			d->has_ack_rn = ok;
			break;
		case 3:
			ok = get_u32(&r, &d->ack_ern);
			d->has_ack_ern = ok;
			break;
		case 4:
			ok = get_u32(&r, &d->ack_sn);
			d->has_ack_sn = ok;
			break;
		case 5:
			ok = ol_cbor_get_bool(&r, &d->claimed);
			d->has_claimed = ok;
			break;
		case 6:
			ok = parse_settings(&r, &d->settings);
			d->has_settings = ok;
			break;
		case 7: {
			bool b = false;

			ok = ol_cbor_get_bool(&r, &b);
			d->wipe = ok && b;
			break;
		}
		case 8:
			ok = get_u32(&r, &d->seq_floor);
			d->has_seq_floor = ok;
			break;
		case 9:
			ok = get_u32(&r, &d->retry_after);
			d->has_retry_after = ok;
			break;
		case 20:
			/* Remote-command envelope: reserved, never sent in v1. v1 firmware
			 * has no command parser; the item is skipped, not interpreted. */
			d->cmd_present = true;
			ok = ol_cbor_skip(&r);
			break;
		default:
			ok = ol_cbor_skip(&r); /* includes 10 (firmware offer, reserved) */
			break;
		}
		if (!ok) {
			return OL_DOWN_BAD_BODY;
		}
	}
	if (r.err || r.pos != r.len) {
		return OL_DOWN_BAD_BODY;
	}
	return OL_DOWN_OK;
}

int ol_down_parse(const uint8_t *f, size_t n, const uint8_t did[OL_DID_LEN], uint32_t last_dseq, ol_mac_fn mac,
		  void *ctx, uint32_t *dseq, ol_down_t *down)
{
	ol_cbor_r_t r;
	size_t an, dl, bl, ml;
	uint64_t v;
	uint32_t seq;
	const uint8_t *d, *body, *tag;
	uint8_t want[OL_MAC_LEN];

	ol_cbor_r_init(&r, f, n);
	if (!ol_cbor_get_array(&r, &an) || an != 5u || !ol_cbor_get_uint(&r, &v) || v != OL_PROTO_VERSION ||
	    !ol_cbor_get_bstr(&r, &d, &dl) || dl != OL_DID_LEN || !get_u32(&r, &seq) ||
	    !ol_cbor_get_bstr(&r, &body, &bl) || !ol_cbor_get_bstr(&r, &tag, &ml) || ml != OL_MAC_LEN ||
	    r.pos != r.len) {
		return OL_DOWN_MALFORMED;
	}
	if (memcmp(d, did, OL_DID_LEN) != 0) {
		return OL_DOWN_WRONG_DEVICE;
	}
	if (mac(ctx, OL_LABEL_DOWN, did, seq, body, bl, want) != 0 || !ol_ct_equal(want, tag, OL_MAC_LEN)) {
		return OL_DOWN_BAD_MAC;
	}
	if (seq <= last_dseq) {
		return OL_DOWN_REPLAY;
	}
	if (ol_down_body_parse(body, bl, down) != OL_DOWN_OK) {
		return OL_DOWN_BAD_BODY;
	}
	*dseq = seq;
	return OL_DOWN_OK;
}
