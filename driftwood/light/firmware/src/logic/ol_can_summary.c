#include "ol_can_summary.h"

void ol_sess_begin(ol_sess_acc_t *a, uint32_t sn, uint32_t up, uint32_t unix_now)
{
	uint32_t i;

	a->active = true;
	a->sn = sn;
	a->t0_up = up;
	a->t0_unix = unix_now;
	for (i = 0; i < OL_CAN_CHANNELS; i++) {
		a->ch[i].frames = 0;
		a->ch[i].errors = 0;
		a->ch[i].fd_frames = 0;
		a->ch[i].bits = 0;
	}
	a->m_present = 0;
	for (i = 0; i <= OL_METRIC_KEY_MAX; i++) {
		a->m[i] = 0;
	}
}

uint32_t ol_can_frame_bits(uint8_t dlc_bytes, bool fd, bool ext_id)
{
	/* Classic data frame: 47 bits + data (11-bit ID), 67 + data (29-bit ID).
	 * CAN FD adds a longer CRC (17 or 21 bits) and a few control bits. */
	uint32_t bits = (ext_id ? 67u : 47u) + 8u * (uint32_t)dlc_bytes;

	if (fd) {
		bits += dlc_bytes > 16u ? 12u : 8u;
	}
	return bits;
}

static ol_bus_acc_t *chan(ol_sess_acc_t *a, uint8_t ch)
{
	if (!a->active || ch < 1u || ch > OL_CAN_CHANNELS) {
		return NULL;
	}
	return &a->ch[ch - 1u];
}

static uint32_t sat_add(uint32_t a, uint32_t b)
{
	return a > UINT32_MAX - b ? UINT32_MAX : a + b;
}

void ol_sess_frame(ol_sess_acc_t *a, uint8_t ch, uint8_t dlc_bytes, bool fd, bool ext_id)
{
	ol_bus_acc_t *b = chan(a, ch);

	if (b == NULL) {
		return;
	}
	if (dlc_bytes > 64u) {
		dlc_bytes = 64u;
	}
	b->frames = sat_add(b->frames, 1u);
	if (fd) {
		b->fd_frames = sat_add(b->fd_frames, 1u);
	}
	b->bits += ol_can_frame_bits(dlc_bytes, fd, ext_id);
}

void ol_sess_frames_counted(ol_sess_acc_t *a, uint8_t ch, uint32_t n)
{
	ol_bus_acc_t *b = chan(a, ch);

	if (b != NULL) {
		b->frames = sat_add(b->frames, n);
	}
}

void ol_sess_errors(ol_sess_acc_t *a, uint8_t ch, uint32_t n)
{
	ol_bus_acc_t *b = chan(a, ch);

	if (b != NULL) {
		b->errors = sat_add(b->errors, n);
	}
}

static bool key_ok(const ol_sess_acc_t *a, uint8_t key)
{
	return a->active && key >= 1u && key <= OL_METRIC_KEY_MAX;
}

void ol_sess_metric_min(ol_sess_acc_t *a, uint8_t key, int32_t v)
{
	uint64_t bit;

	if (!key_ok(a, key)) {
		return;
	}
	bit = (uint64_t)1u << key;
	if (!(a->m_present & bit) || v < a->m[key]) {
		a->m[key] = v;
	}
	a->m_present |= bit;
}

void ol_sess_metric_max(ol_sess_acc_t *a, uint8_t key, int32_t v)
{
	uint64_t bit;

	if (!key_ok(a, key)) {
		return;
	}
	bit = (uint64_t)1u << key;
	if (!(a->m_present & bit) || v > a->m[key]) {
		a->m[key] = v;
	}
	a->m_present |= bit;
}

void ol_sess_metric_set(ol_sess_acc_t *a, uint8_t key, int32_t v)
{
	if (!key_ok(a, key)) {
		return;
	}
	a->m[key] = v;
	a->m_present |= (uint64_t)1u << key;
}

void ol_sess_mv(ol_sess_acc_t *a, int32_t mv)
{
	ol_sess_metric_min(a, OL_METRIC_12V_MIN, mv);
	ol_sess_metric_max(a, OL_METRIC_12V_MAX, mv);
}

bool ol_sess_end(ol_sess_acc_t *a, uint32_t up, uint32_t unix_now, ol_session_t *out)
{
	uint32_t dur = ol_elapsed(up, a->t0_up);
	uint32_t i;
	uint8_t k;

	if (!a->active) {
		return false;
	}
	a->active = false;
	out->sn = a->sn;
	out->kind = OL_SESS_KIND_AWAKE; /* drive / charge need decoded signals (not in v1) */
	if (a->t0_unix != 0u) {
		out->t0 = a->t0_unix;
	} else if (unix_now != 0u && unix_now > dur) {
		out->t0 = unix_now - dur;
	} else {
		out->t0 = 0;
	}
	out->t1 = unix_now != 0u ? unix_now : (out->t0 != 0u ? out->t0 + dur : 0u);
	out->nm = 0;
	for (k = 1; k <= OL_METRIC_KEY_MAX && out->nm < OL_SESS_METRICS_MAX; k++) {
		if (a->m_present & ((uint64_t)1u << k)) {
			out->mkey[out->nm] = k;
			out->mval[out->nm] = a->m[k];
			out->nm++;
		}
	}
	out->nbus = (uint8_t)OL_CAN_CHANNELS;
	for (i = 0; i < OL_CAN_CHANNELS; i++) {
		const ol_bus_acc_t *b = &a->ch[i];

		out->bus[i].ch = (uint8_t)(i + 1u);
		out->bus[i].frames = b->frames;
		out->bus[i].err = b->errors;
		out->bus[i].fd = b->fd_frames;
		out->bus[i].kbps = dur > 0u ? (uint32_t)(b->bits / ((uint64_t)dur * 1000u)) : 0u;
	}
	return true;
}
