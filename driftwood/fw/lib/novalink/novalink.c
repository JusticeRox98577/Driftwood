/* Nova link framing and messages. See include/novalink.h and docs/software.md. */
#include "novalink.h"

#include <string.h>

uint16_t nl_crc16(const uint8_t *data, size_t len, uint16_t crc)
{
	for (size_t i = 0; i < len; i++) {
		crc ^= (uint16_t)data[i] << 8;
		for (int b = 0; b < 8; b++) {
			crc = (crc & 0x8000u) ? (uint16_t)((crc << 1) ^ 0x1021u) : (uint16_t)(crc << 1);
		}
	}
	return crc;
}

int nl_cobs_encode(const uint8_t *in, size_t len, uint8_t *out, size_t cap)
{
	size_t code_at = 0, o = 1;
	uint8_t code = 1;

	if (cap < 1) {
		return -1;
	}
	for (size_t i = 0; i < len; i++) {
		if (in[i] == 0) {
			out[code_at] = code;
			code_at = o++;
			code = 1;
			if (o > cap) {
				return -1;
			}
		} else {
			if (o >= cap) {
				return -1;
			}
			out[o++] = in[i];
			if (++code == 0xFF) {
				out[code_at] = code;
				code_at = o++;
				code = 1;
				if (o > cap) {
					return -1;
				}
			}
		}
	}
	out[code_at] = code;
	return (int)o;
}

int nl_cobs_decode(const uint8_t *in, size_t len, uint8_t *out, size_t cap)
{
	size_t i = 0, o = 0;

	while (i < len) {
		uint8_t code = in[i++];

		if (code == 0) {
			return -1;
		}
		for (uint8_t k = 1; k < code; k++) {
			if (i >= len || in[i] == 0 || o >= cap) {
				return -1;
			}
			out[o++] = in[i++];
		}
		if (code != 0xFF && i < len) {
			if (o >= cap) {
				return -1;
			}
			out[o++] = 0;
		}
	}
	return (int)o;
}

int nl_frame_encode(uint8_t type, uint8_t seq, const uint8_t *payload, size_t len,
		    uint8_t *out, size_t cap)
{
	uint8_t raw[NL_HEADER_LEN + NL_MAX_PAYLOAD + NL_CRC_LEN];
	uint16_t crc;
	int n;

	if (len > NL_MAX_PAYLOAD) {
		return -1;
	}
	raw[0] = type;
	raw[1] = seq;
	raw[2] = (uint8_t)(len & 0xFF);
	raw[3] = (uint8_t)(len >> 8);
	if (len) {
		memcpy(&raw[NL_HEADER_LEN], payload, len);
	}
	crc = nl_crc16(raw, NL_HEADER_LEN + len, 0xFFFF);
	raw[NL_HEADER_LEN + len] = (uint8_t)(crc & 0xFF);
	raw[NL_HEADER_LEN + len + 1] = (uint8_t)(crc >> 8);
	n = nl_cobs_encode(raw, NL_HEADER_LEN + len + NL_CRC_LEN, out, cap);
	if (n < 0 || (size_t)n >= cap) {
		return -1;
	}
	out[n++] = 0;
	return n;
}

void nl_rx_init(struct nl_rx *rx, nl_frame_cb cb, void *ctx)
{
	memset(rx, 0, sizeof(*rx));
	rx->cb = cb;
	rx->ctx = ctx;
}

static void rx_frame(struct nl_rx *rx)
{
	uint8_t raw[NL_HEADER_LEN + NL_MAX_PAYLOAD + NL_CRC_LEN];
	int n = nl_cobs_decode(rx->buf, rx->n, raw, sizeof(raw));
	size_t len;
	uint16_t crc;

	if (n < (int)(NL_HEADER_LEN + NL_CRC_LEN)) {
		rx->bad++;
		return;
	}
	len = (size_t)raw[2] | ((size_t)raw[3] << 8);
	if (len > NL_MAX_PAYLOAD || (size_t)n != NL_HEADER_LEN + len + NL_CRC_LEN) {
		rx->bad++;
		return;
	}
	crc = nl_crc16(raw, NL_HEADER_LEN + len, 0xFFFF);
	if ((uint8_t)(crc & 0xFF) != raw[NL_HEADER_LEN + len] ||
	    (uint8_t)(crc >> 8) != raw[NL_HEADER_LEN + len + 1]) {
		rx->bad++;
		return;
	}
	rx->good++;
	if (rx->cb) {
		rx->cb(rx->ctx, raw[0], raw[1], &raw[NL_HEADER_LEN], len);
	}
}

void nl_rx_push(struct nl_rx *rx, const uint8_t *data, size_t len)
{
	for (size_t i = 0; i < len; i++) {
		uint8_t b = data[i];

		if (b == 0) {
			if (rx->overflow) {
				rx->bad++;
			} else if (rx->n) {
				rx_frame(rx);
			}
			rx->n = 0;
			rx->overflow = false;
			continue;
		}
		if (rx->n >= sizeof(rx->buf)) {
			rx->overflow = true; /* drop until the next delimiter */
			continue;
		}
		rx->buf[rx->n++] = b;
	}
}

/* ---- messages ---------------------------------------------------------------------------- */

static void put_u16(uint8_t *p, uint16_t v)
{
	p[0] = (uint8_t)v;
	p[1] = (uint8_t)(v >> 8);
}

static void put_u32(uint8_t *p, uint32_t v)
{
	p[0] = (uint8_t)v;
	p[1] = (uint8_t)(v >> 8);
	p[2] = (uint8_t)(v >> 16);
	p[3] = (uint8_t)(v >> 24);
}

static uint16_t get_u16(const uint8_t *p)
{
	return (uint16_t)(p[0] | (p[1] << 8));
}

static uint32_t get_u32(const uint8_t *p)
{
	return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}

uint8_t nl_dlc_to_len(uint8_t dlc)
{
	static const uint8_t fd[16] = {0, 1, 2, 3, 4, 5, 6, 7, 8, 12, 16, 20, 24, 32, 48, 64};

	return fd[dlc & 0x0F];
}

bool nl_heartbeat_parse(const uint8_t *p, size_t len, struct nl_heartbeat *out)
{
	if (len < 6) {
		return false;
	}
	out->uptime_ms = get_u32(p);
	out->wants_nova = p[4] != 0;
	out->app_state = p[5];
	return true;
}

int nl_heartbeat_put(const struct nl_heartbeat *m, uint8_t *p, size_t cap)
{
	if (cap < 6) {
		return -1;
	}
	put_u32(p, m->uptime_ms);
	p[4] = m->wants_nova ? 1 : 0;
	p[5] = m->app_state;
	return 6;
}

int nl_status_put(const struct nl_status *m, uint8_t *p, size_t cap)
{
	if (cap < 7) {
		return -1;
	}
	p[0] = m->power_state;
	p[1] = m->vid_sel ? 1 : 0;
	p[2] = m->reason;
	put_u16(&p[3], m->v12_mv);
	p[5] = m->card_flags;
	p[6] = m->can_up;
	return 7;
}

bool nl_status_parse(const uint8_t *p, size_t len, struct nl_status *out)
{
	if (len < 6) {
		return false;
	}
	out->power_state = p[0];
	out->vid_sel = p[1] != 0;
	out->reason = p[2];
	out->v12_mv = get_u16(&p[3]);
	out->card_flags = p[5];
	out->can_up = len > 6 ? p[6] : 0; /* not sent by older supervisors */
	return true;
}

int nl_vehicle_put(const struct nl_vehicle *m, uint8_t *p, size_t cap)
{
	if (cap < 4) {
		return -1;
	}
	p[0] = m->gear;
	put_u16(&p[1], m->speed_centikmh);
	p[3] = m->ignition;
	return 4;
}

int nl_card_put(const struct nl_card *m, uint8_t *p, size_t cap)
{
	if (cap < 8) {
		return -1;
	}
	p[0] = m->flags;
	p[1] = m->dip;
	put_u32(&p[2], m->icc_pclk_khz);
	p[6] = m->icc_mode;
	p[7] = m->fault; /* not sent by older supervisors */
	return 8;
}

int nl_tap_put(const struct nl_tap *m, uint8_t *p, size_t cap)
{
	if (cap < NL_TAP_LEN) {
		return -1;
	}
	p[0] = m->state;
	p[1] = m->kind;
	p[2] = m->line;
	p[3] = m->flags;
	put_u32(&p[4], m->rate);
	for (int i = 0; i < 3; i++) {
		put_u16(&p[8 + 2 * i], m->mv[i]);
	}
	p[14] = m->confidence;
	memcpy(&p[15], m->line_kind, 3);
	put_u32(&p[18], m->data_rate);
	put_u32(&p[22], m->count);
	p[26] = m->duty_pct;
	return NL_TAP_LEN;
}

bool nl_tap_parse(const uint8_t *p, size_t len, struct nl_tap *out)
{
	if (len < NL_TAP_LEN) {
		return false;
	}
	out->state = p[0];
	out->kind = p[1];
	out->line = p[2];
	out->flags = p[3];
	out->rate = get_u32(&p[4]);
	for (int i = 0; i < 3; i++) {
		out->mv[i] = get_u16(&p[8 + 2 * i]);
	}
	out->confidence = p[14];
	memcpy(out->line_kind, &p[15], 3);
	out->data_rate = get_u32(&p[18]);
	out->count = get_u32(&p[22]);
	out->duty_pct = p[26];
	return true;
}

int nl_nrf_status_put(const struct nl_nrf_status *m, uint8_t *p, size_t cap)
{
	if (cap < NL_NRF_STATUS_LEN) {
		return -1;
	}
	put_u32(&p[0], m->fw_version);
	p[4] = m->lte;
	put_u16(&p[5], (uint16_t)m->rsrp_dbm);
	p[7] = m->gnss_fix;
	put_u32(&p[8], (uint32_t)m->lat_e7);
	put_u32(&p[12], (uint32_t)m->lon_e7);
	put_u32(&p[16], m->time);
	put_u32(&p[20], m->last_checkin_age_s);
	put_u32(&p[24], m->cmd_counter);
	p[28] = m->phones;
	p[29] = m->last_cmd_action;
	p[30] = m->last_cmd_result;
	return NL_NRF_STATUS_LEN;
}

bool nl_nrf_status_parse(const uint8_t *p, size_t len, struct nl_nrf_status *out)
{
	if (len < NL_NRF_STATUS_LEN) {
		return false;
	}
	out->fw_version = get_u32(&p[0]);
	out->lte = p[4];
	out->rsrp_dbm = (int16_t)get_u16(&p[5]);
	out->gnss_fix = p[7];
	out->lat_e7 = (int32_t)get_u32(&p[8]);
	out->lon_e7 = (int32_t)get_u32(&p[12]);
	out->time = get_u32(&p[16]);
	out->last_checkin_age_s = get_u32(&p[20]);
	out->cmd_counter = get_u32(&p[24]);
	out->phones = p[28];
	out->last_cmd_action = p[29];
	out->last_cmd_result = p[30];
	return true;
}

void nl_can_batch_begin(struct nl_can_batch *b, uint8_t *p, size_t cap)
{
	b->p = p;
	b->cap = cap;
	b->len = 0;
	if (cap) {
		p[0] = 0; /* frame count */
		b->len = 1;
	}
}

bool nl_can_batch_add(struct nl_can_batch *b, const struct nl_can_frame *f)
{
	uint8_t dlen = nl_dlc_to_len(f->dlc);
	size_t need = 1 + 1 + 4 + 4 + 1 + dlen;

	if (!b->cap || b->len + need > b->cap || b->p[0] == 0xFF) {
		return false;
	}
	uint8_t *q = &b->p[b->len];

	q[0] = f->bus;
	q[1] = f->flags;
	put_u32(&q[2], f->id);
	put_u32(&q[6], f->ts_ms);
	q[10] = f->dlc & 0x0F;
	memcpy(&q[11], f->data, dlen);
	b->len += need;
	b->p[0]++;
	return true;
}

int nl_can_batch_parse(const uint8_t *p, size_t len, struct nl_can_frame *out, size_t max)
{
	size_t off = 1;
	int n = 0;

	if (len < 1) {
		return -1;
	}
	for (uint8_t k = 0; k < p[0]; k++) {
		if (off + 11 > len) {
			return -1;
		}
		uint8_t dlen = nl_dlc_to_len(p[off + 10]);

		if (off + 11 + dlen > len) {
			return -1;
		}
		if ((size_t)n < max) {
			out[n].bus = p[off];
			out[n].flags = p[off + 1];
			out[n].id = get_u32(&p[off + 2]);
			out[n].ts_ms = get_u32(&p[off + 6]);
			out[n].dlc = p[off + 10];
			memcpy(out[n].data, &p[off + 11], dlen);
			n++;
		}
		off += 11 + dlen;
	}
	return n;
}
