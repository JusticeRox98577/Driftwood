#include <zephyr/ztest.h>
#include <string.h>
#include "novalink.h"

ZTEST(novalink, test_crc_check_value)
{
	/* CRC-16/CCITT-FALSE check value */
	zassert_equal(nl_crc16((const uint8_t *)"123456789", 9, 0xFFFF), 0x29B1);
}

ZTEST(novalink, test_card)
{
	/* the fault byte is the last one: receivers that only know the first seven still read those */
	static const uint8_t want[8] = {0x4F, 0x02, 0x04, 0x03, 0x02, 0x01, 0x02, 0x03};
	const struct nl_card c = {.flags = 0x4F, .dip = 2, .icc_pclk_khz = 0x01020304, .icc_mode = 2, .fault = 3};
	uint8_t p[8];

	zassert_equal(nl_card_put(&c, p, 7), -1);
	zassert_equal(nl_card_put(&c, p, sizeof(p)), 8);
	zassert_mem_equal(p, want, sizeof(want));
}

static void cobs_roundtrip(const uint8_t *in, size_t len)
{
	uint8_t enc[700], dec[700];
	int n = nl_cobs_encode(in, len, enc, sizeof(enc));

	zassert_true(n > 0);
	for (int i = 0; i < n; i++) {
		zassert_not_equal(enc[i], 0, "COBS output contains 0 at %d", i);
	}
	int m = nl_cobs_decode(enc, n, dec, sizeof(dec));

	zassert_equal(m, (int)len);
	zassert_mem_equal(dec, in, len);
}

ZTEST(novalink, test_cobs)
{
	uint8_t a[] = {0x00};
	uint8_t b[] = {0x11, 0x22, 0x00, 0x33};
	uint8_t c[600];

	cobs_roundtrip(a, sizeof(a));
	cobs_roundtrip(b, sizeof(b));
	for (size_t i = 0; i < sizeof(c); i++) {
		c[i] = (uint8_t)(i % 7 ? i : 0);
	}
	cobs_roundtrip(c, sizeof(c));
	memset(c, 0x55, sizeof(c)); /* long runs without zero: 0xFF blocks */
	cobs_roundtrip(c, 254);
	cobs_roundtrip(c, 255);
	cobs_roundtrip(c, sizeof(c));
}

struct got {
	int n;
	uint8_t type, seq;
	uint8_t payload[NL_MAX_PAYLOAD];
	size_t len;
};

static void on_frame(void *ctx, uint8_t type, uint8_t seq, const uint8_t *p, size_t len)
{
	struct got *g = ctx;

	g->n++;
	g->type = type;
	g->seq = seq;
	g->len = len;
	memcpy(g->payload, p, len);
}

ZTEST(novalink, test_frame_roundtrip_and_garbage)
{
	struct nl_rx rx;
	struct got g = {0};
	uint8_t frame[NL_MAX_FRAME];
	struct nl_heartbeat hb = {.uptime_ms = 123456, .wants_nova = true, .app_state = 2}, hb2;
	uint8_t pl[16];
	int plen = nl_heartbeat_put(&hb, pl, sizeof(pl));
	int n = nl_frame_encode(NL_HEARTBEAT, 7, pl, plen, frame, sizeof(frame));
	const uint8_t junk[] = {0x12, 0x34, 0x00, 0x05, 0x00};

	zassert_true(n > 0);
	zassert_equal(frame[n - 1], 0);
	nl_rx_init(&rx, on_frame, &g);
	nl_rx_push(&rx, junk, sizeof(junk));          /* noise before the frame */
	nl_rx_push(&rx, frame, 3);                   /* split delivery */
	nl_rx_push(&rx, frame + 3, n - 3);
	zassert_equal(g.n, 1);
	zassert_equal(g.type, NL_HEARTBEAT);
	zassert_equal(g.seq, 7);
	zassert_true(nl_heartbeat_parse(g.payload, g.len, &hb2));
	zassert_equal(hb2.uptime_ms, 123456);
	zassert_true(hb2.wants_nova);
	zassert_true(rx.bad >= 1);

	/* a corrupted byte is rejected */
	frame[2] ^= 0x01;
	nl_rx_push(&rx, frame, n);
	zassert_equal(g.n, 1);
}

ZTEST(novalink, test_can_batch)
{
	uint8_t buf[NL_MAX_PAYLOAD];
	struct nl_can_batch b;
	struct nl_can_frame f = {.bus = 2, .flags = 0x03, .id = 0x18FF1234, .ts_ms = 99, .dlc = 15};
	struct nl_can_frame out[4];
	int added = 0;

	for (int i = 0; i < 64; i++) {
		f.data[i] = (uint8_t)i;
	}
	nl_can_batch_begin(&b, buf, sizeof(buf));
	while (nl_can_batch_add(&b, &f)) {
		added++;
	}
	zassert_equal(added, (NL_MAX_PAYLOAD - 1) / (11 + 64));
	int n = nl_can_batch_parse(buf, b.len, out, 4);

	zassert_equal(n, 4);
	zassert_equal(out[3].id, 0x18FF1234);
	zassert_equal(out[3].dlc, 15);
	zassert_mem_equal(out[3].data, f.data, 64);
	zassert_equal(nl_can_batch_parse(buf, b.len - 1, out, 4), -1);
	zassert_equal(nl_dlc_to_len(9), 12);
}

ZTEST(novalink, test_tap_roundtrip)
{
	struct nl_tap a = {.state = 4, .kind = 3, .line = 3, .flags = 0x03, .rate = 500000,
			   .mv = {2500, 2500, 12}, .confidence = 97, .line_kind = {7, 7, 1},
			   .data_rate = 2000000, .count = 123456, .duty_pct = 0};
	struct nl_tap b;
	uint8_t p[NL_TAP_LEN];

	zassert_equal(nl_tap_put(&a, p, sizeof(p) - 1), -1);
	zassert_equal(nl_tap_put(&a, p, sizeof(p)), NL_TAP_LEN);
	zassert_false(nl_tap_parse(p, NL_TAP_LEN - 1, &b));
	zassert_true(nl_tap_parse(p, NL_TAP_LEN, &b));
	zassert_equal(b.rate, 500000);
	zassert_equal(b.mv[1], 2500);
	zassert_equal(b.line_kind[2], 1);
	zassert_equal(b.data_rate, 2000000);
	zassert_equal(b.count, 123456);
	zassert_equal(b.flags, 0x03);
}

ZTEST(novalink, test_status_roundtrip)
{
	struct nl_status a = {.power_state = 2, .vid_sel = true, .reason = 0, .v12_mv = 12640, .card_flags = 0x2F,
			      .can_up = 0x0B};
	struct nl_status b;
	uint8_t p[7];

	zassert_equal(nl_status_put(&a, p, sizeof(p)), 7);
	zassert_equal(nl_status_put(&a, p, 6), -1);
	zassert_true(nl_status_parse(p, sizeof(p), &b));
	zassert_equal(b.power_state, 2);
	zassert_true(b.vid_sel);
	zassert_equal(b.v12_mv, 12640);
	zassert_equal(b.card_flags, 0x2F);
	zassert_equal(b.can_up, 0x0B);
	/* a supervisor from before can_up */
	zassert_true(nl_status_parse(p, 6, &b));
	zassert_equal(b.can_up, 0);
	zassert_false(nl_status_parse(p, 5, &b));
}

ZTEST(novalink, test_nrf_status_roundtrip)
{
	struct nl_nrf_status a = {.fw_version = 0x00010002, .lte = 2, .rsrp_dbm = -97, .gnss_fix = 1,
				  .lat_e7 = 512345678, .lon_e7 = -1141234567, .time = 1795000000,
				  .last_checkin_age_s = 0xFFFFFFFF, .cmd_counter = 41, .phones = 2,
				  .last_cmd_action = 1, .last_cmd_result = 0};
	struct nl_nrf_status b;
	uint8_t p[NL_NRF_STATUS_LEN];

	zassert_equal(nl_nrf_status_put(&a, p, sizeof(p)), NL_NRF_STATUS_LEN);
	zassert_true(nl_nrf_status_parse(p, sizeof(p), &b));
	zassert_equal(b.rsrp_dbm, -97);
	zassert_equal(b.lon_e7, -1141234567);
	zassert_equal(b.last_checkin_age_s, 0xFFFFFFFF);
	zassert_equal(b.phones, 2);
}

ZTEST_SUITE(novalink, NULL, NULL, NULL, NULL, NULL);
