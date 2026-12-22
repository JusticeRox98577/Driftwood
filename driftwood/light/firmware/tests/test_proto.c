#include "ol_batch.h"
#include "ol_cbor.h"
#include "ol_http.h"
#include "ol_proto.h"
#include "ol_test.h"

/* Protocol test vectors (protocol-v1.md section 3.9). */
static const char UP1_BODY[] = "a6011a6afd86c002190e10030704000589830100001a1a2b3c4d03385e151902000000010781861903e8"
			       "1a6afd4e8019012c021930c08420002101";
static const char UP1_MAC[] = "f9959d27179b3ec5ea7868f1f9d7e99a";
static const char UP1_FRAME[] = "850148a1b2c3d4e5f60718182a583ba6011a6afd86c002190e10030704000589830100001a1a2b3c4d"
				"03385e151902000000010781861903e81a6afd4e8019012c021930c0842000210150f9959d27179b3e"
				"c5ea7868f1f9d7e99a";
static const char DN1_FRAME[] = "850148a1b2c3d4e5f6071809583ea4011a6afd86c2021903ec05f506ad00040119012c02183c031938"
				"400419038405192fa806192e1807192d500819012c091954600a1932c80b000c190bb850babea923f1"
				"13f1b2043276ba0d754d7b";

static uint8_t KEY[32];
static const uint8_t DID[8] = {0xa1, 0xb2, 0xc3, 0xd4, 0xe5, 0xf6, 0x07, 0x18};

static ol_status_t vec_status(void)
{
	ol_status_t st;

	st.fw[0] = 1;
	st.fw[1] = 0;
	st.fw[2] = 0;
	st.fwb = 0x1a2b3c4du;
	st.sv = 3;
	st.rsrp = -95;
	st.tmp = 21;
	st.kb = 512;
	st.pend = 0;
	st.fails = 0;
	st.mode = 1;
	return st;
}

static void test_sha(void)
{
	t_sha256_t c;
	uint8_t d[32];
	char hex[65];

	t_sha256_init(&c);
	t_sha256_update(&c, (const uint8_t *)"abc", 3);
	t_sha256_final(&c, d);
	t_bin2hex(d, 32, hex);
	CHECK(strcmp(hex, "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad") == 0);
}

static void test_cbor(void)
{
	uint8_t buf[64];
	ol_cbor_w_t w;
	ol_cbor_r_t r;
	int64_t v;
	uint64_t u;
	size_t n;
	const uint8_t *p;
	bool b;
	static const uint8_t indef[] = {0x9f, 0x01, 0xff};
	static const uint8_t flt[] = {0xf9, 0x3c, 0x00};
	static const uint8_t tag[] = {0xc1, 0x01};
	static const uint8_t trunc[] = {0x1a, 0x00, 0x01};
	static const uint8_t deep[] = {0x81, 0x81, 0x81, 0x81, 0x81, 0x81, 0x01};

	/* Shortest forms */
	ol_cbor_w_init(&w, buf, sizeof(buf));
	ol_cbor_put_uint(&w, 23);
	ol_cbor_put_uint(&w, 24);
	ol_cbor_put_uint(&w, 255);
	ol_cbor_put_uint(&w, 256);
	ol_cbor_put_uint(&w, 65536);
	ol_cbor_put_int(&w, -1);
	ol_cbor_put_int(&w, -95);
	ol_cbor_put_int(&w, -1000);
	CHECK(!w.err);
	CHECK_EQ(w.len, 1 + 2 + 2 + 3 + 5 + 1 + 2 + 3);
	CHECK_EQ(buf[0], 0x17);
	CHECK_EQ(buf[1], 0x18);
	CHECK_EQ(buf[13], 0x20);
	CHECK_EQ(buf[14], 0x38);
	CHECK_EQ(buf[15], 0x5e);
	CHECK_EQ(ol_cbor_int_size(-24), 1);
	CHECK_EQ(ol_cbor_int_size(-25), 2);
	CHECK_EQ(ol_cbor_head_size(0xffffffffu), 5);
	CHECK_EQ(ol_cbor_head_size(0x100000000ull), 9);
	/* Overflow is reported, never written past the end. */
	ol_cbor_w_init(&w, buf, 2);
	ol_cbor_put_uint(&w, 65536);
	CHECK(w.err);
	/* Size-only mode */
	ol_cbor_w_init(&w, NULL, 0);
	ol_cbor_put_tstr(&w, "hello", 5);
	CHECK_EQ(w.len, 6);
	CHECK(!w.err);

	/* Reader round trip */
	ol_cbor_r_init(&r, buf, 0);
	CHECK_EQ(ol_cbor_peek(&r), OL_CBOR_END);
	ol_cbor_w_init(&w, buf, sizeof(buf));
	ol_cbor_put_array(&w, 3);
	ol_cbor_put_int(&w, -95);
	ol_cbor_put_bstr(&w, (const uint8_t *)"ab", 2);
	ol_cbor_put_bool(&w, true);
	ol_cbor_r_init(&r, buf, w.len);
	CHECK(ol_cbor_get_array(&r, &n) && n == 3);
	CHECK(ol_cbor_get_int(&r, &v) && v == -95);
	CHECK(ol_cbor_get_bstr(&r, &p, &n) && n == 2 && p[0] == 'a');
	CHECK(ol_cbor_get_bool(&r, &b) && b);
	CHECK_EQ(ol_cbor_peek(&r), OL_CBOR_END);
	/* uint reader refuses negatives */
	ol_cbor_r_init(&r, buf + 1, 2);
	CHECK(!ol_cbor_get_uint(&r, &u));
	/* Strictness */
	ol_cbor_r_init(&r, indef, sizeof(indef));
	CHECK(!ol_cbor_skip(&r));
	ol_cbor_r_init(&r, flt, sizeof(flt));
	CHECK(!ol_cbor_skip(&r));
	ol_cbor_r_init(&r, tag, sizeof(tag));
	CHECK(!ol_cbor_skip(&r));
	ol_cbor_r_init(&r, trunc, sizeof(trunc));
	CHECK(!ol_cbor_get_uint(&r, &u));
	ol_cbor_r_init(&r, deep, sizeof(deep));
	CHECK(!ol_cbor_skip(&r)); /* deeper than 4 */
}

static void vec_readings(ol_rd_t rd[5])
{
	static const uint16_t mv[5] = {12480, 12479, 12479, 12477, 12478};
	uint32_t i;

	for (i = 0; i < 5; i++) {
		rd[i].rn = 1000 + i;
		rd[i].t = 1794985600u + 300u * i;
		rd[i].mv = mv[i];
		rd[i].fl = OL_FL_RESTING;
	}
}

static void test_vectors(void)
{
	uint8_t want[128], buf[256], mac[16];
	char hex[300];
	ol_rd_t rd[5];
	ol_seg_t seg[4];
	size_t nseg = 0, bytes = 0, n, used, flen;
	ol_status_t st = vec_status();
	ol_up_body_t b;
	ol_down_t d;
	uint32_t dseq = 0;
	ol_settings_t s;
	uint32_t mask = 1;
	int i;

	for (i = 0; i < 32; i++) {
		KEY[i] = (uint8_t)i;
	}
	memset(want, 0, sizeof(want));
	vec_readings(rd);
	used = ol_batch_plan_readings(rd, 5, 1000, 3000, seg, 4, &nseg, &bytes);
	CHECK_EQ(used, 5);
	CHECK_EQ(nseg, 1);
	CHECK_EQ(seg[0].step, 300);

	memset(&b, 0, sizeof(b));
	b.now = 1795000000u;
	b.up = 3600;
	b.boot = 7;
	b.why = OL_WHY_SCHEDULED;
	b.status = &st;
	b.rd = rd;
	b.seg = seg;
	b.nseg = nseg;
	n = ol_up_body_encode(&b, buf, sizeof(buf));
	CHECK_EQ(n, 59);
	t_bin2hex(buf, n, hex);
	CHECK(strcmp(hex, UP1_BODY) == 0);
	CHECK_EQ(ol_up_body_encode(&b, NULL, 0), 59);

	/* Planner byte count matches the encoder exactly. */
	b.nseg = 0;
	CHECK_EQ(ol_up_body_encode(&b, NULL, 0) + bytes, 59);
	b.nseg = nseg;

	/* MAC and frame */
	CHECK_EQ(t_mac(KEY, OL_LABEL_UP, DID, 42, buf, n, mac), 0);
	t_bin2hex(mac, 16, hex);
	CHECK(strcmp(hex, UP1_MAC) == 0);
	flen = ol_frame_build(buf, sizeof(buf), DID, 42, buf, n, t_mac, KEY); /* body moved in place */
	CHECK_EQ(flen, 91);
	t_bin2hex(buf, flen, hex);
	CHECK(strcmp(hex, UP1_FRAME) == 0);
	CHECK(buf[0] == 0x85 && buf[1] == 0x01 && buf[2] == 0x48);
	CHECK_EQ(ol_frame_build(buf, 50, DID, 42, want, 59, t_mac, KEY), 0); /* too small */

	/* Downlink vector */
	n = t_hex2bin(DN1_FRAME, want, sizeof(want));
	CHECK_EQ(n, 93);
	CHECK_EQ(ol_down_parse(want, n, DID, 8, t_mac, KEY, &dseq, &d), OL_DOWN_OK);
	CHECK_EQ(dseq, 9);
	CHECK(d.has_time && d.server_time == 1795000002u);
	CHECK(d.has_ack_rn && d.ack_rn == 1004);
	CHECK(d.has_claimed && d.claimed);
	CHECK(d.has_settings);
	CHECK(!d.wipe && !d.cmd_present && !d.has_seq_floor);
	CHECK_EQ(ol_settings_from_raw(&d.settings, &s, &mask), 0);
	CHECK_EQ(mask, 0);
	CHECK_EQ(s.version, 4);
	CHECK_EQ(s.budget_kb, 3000);
	/* Replay, wrong device, bad MAC */
	CHECK_EQ(ol_down_parse(want, n, DID, 9, t_mac, KEY, &dseq, &d), OL_DOWN_REPLAY);
	{
		uint8_t other[8];

		memcpy(other, DID, 8);
		other[7] ^= 1;
		CHECK_EQ(ol_down_parse(want, n, other, 0, t_mac, KEY, &dseq, &d), OL_DOWN_WRONG_DEVICE);
	}
	want[40] ^= 0x01;
	CHECK_EQ(ol_down_parse(want, n, DID, 0, t_mac, KEY, &dseq, &d), OL_DOWN_BAD_MAC);
	want[40] ^= 0x01;
	CHECK_EQ(ol_down_parse(want, n - 1, DID, 0, t_mac, KEY, &dseq, &d), OL_DOWN_MALFORMED);
	/* An uplink frame is never accepted as a downlink (different label). */
	n = t_hex2bin(UP1_FRAME, want, sizeof(want));
	CHECK_EQ(ol_down_parse(want, n, DID, 0, t_mac, KEY, &dseq, &d), OL_DOWN_BAD_MAC);
}

/* Reference sizes from the same encoder as protocol-v1.md section 3.10. */
static void test_sizes(void)
{
	static const int pat[6] = {-1, 0, 0, 1, -2, 0};
	static const int pat2[7] = {35, -40, 12, 120, -90, 8, 3};
	ol_status_t st = vec_status();
	ol_rd_t rd[48];
	ol_seg_t seg[4];
	ol_event_t ev;
	ol_up_body_t b;
	ol_hello_t h;
	size_t nseg, bytes, i;
	int32_t mv;
	uint8_t buf[512];
	size_t n;

	/* Typical 4 h asleep upload: 48 resting readings and one event -> 148-byte frame. */
	mv = 12479;
	for (i = 0; i < 48; i++) {
		if (i > 0) {
			mv += pat[(i - 1) % 6];
		}
		rd[i].rn = 1001 + (uint32_t)i;
		rd[i].t = 1794985900u + 300u * (uint32_t)i;
		rd[i].mv = (uint16_t)mv;
		rd[i].fl = OL_FL_RESTING;
	}
	CHECK_EQ(ol_batch_plan_readings(rd, 48, 8000, 3000, seg, 4, &nseg, &bytes), 48);
	ev.ern = 77;
	ev.t = 1795001000u;
	ev.type = 7;
	ev.nv = 2;
	ev.v1 = 4;
	ev.v2 = 0;
	memset(&b, 0, sizeof(b));
	b.now = 1795014400u;
	b.up = 18000;
	b.boot = 7;
	b.why = 0;
	b.status = &st;
	b.rd = rd;
	b.seg = seg;
	b.nseg = nseg;
	b.ev = &ev;
	b.nev = 1;
	n = ol_up_body_encode(&b, buf, sizeof(buf));
	CHECK_EQ(ol_frame_build(buf, sizeof(buf), DID, 43, buf, n, t_mac, KEY), 148);

	/* Awake 15 min upload, 15 readings at 1 min -> 108 bytes. */
	mv = 14210;
	for (i = 0; i < 15; i++) {
		if (i > 0) {
			mv += pat2[(i - 1) % 7];
		}
		rd[i].rn = 1049 + (uint32_t)i;
		rd[i].t = 1795014460u + 60u * (uint32_t)i;
		rd[i].mv = (uint16_t)mv;
		rd[i].fl = OL_FL_AWAKE;
	}
	CHECK_EQ(ol_batch_plan_readings(rd, 15, 8000, 3000, seg, 4, &nseg, &bytes), 15);
	memset(&b, 0, sizeof(b));
	b.now = 1795015300u;
	b.up = 18900;
	b.boot = 7;
	b.why = 3;
	b.status = &st;
	b.rd = rd;
	b.seg = seg;
	b.nseg = nseg;
	n = ol_up_body_encode(&b, buf, sizeof(buf));
	CHECK_EQ(ol_frame_build(buf, sizeof(buf), DID, 44, buf, n, t_mac, KEY), 108);

	/* Boot frame with hello and a boot event -> 151 bytes. */
	memset(&h, 0, sizeof(h));
	h.hw_rev = 1;
	h.variant = 2;
	memcpy(h.modem_fw, "mfw_nrf91x1_2.0.3", 18);
	memcpy(h.iccid, "8988280666000000000", 20);
	h.reset_reason = 1;
	h.has_cal = true;
	h.cal_gain_ppm = -1830;
	h.cal_offset_uv = 2150;
	h.cal_t = 1794900000u;
	h.ring_cap = 16384;
	h.features = 0x0f;
	h.epoch = 0x5eed1234u;
	ev.ern = 78;
	ev.t = 1794999960u;
	ev.type = 3;
	ev.nv = 1;
	ev.v1 = 1;
	memset(&b, 0, sizeof(b));
	b.now = 1795000000u;
	b.up = 40;
	b.boot = 8;
	b.why = 2;
	b.status = &st;
	b.hello = &h;
	b.ev = &ev;
	b.nev = 1;
	n = ol_up_body_encode(&b, buf, sizeof(buf));
	CHECK_EQ(ol_frame_build(buf, sizeof(buf), DID, 1, buf, n, t_mac, KEY), 151);

	/* Hello text fields are sent only in a form the server accepts: the ICCID as digits
	 * (AT%XICCID pads a 19-digit ICCID with 'F'), the modem firmware as printable ASCII. */
	{
		static uint8_t ref[512], got[512];
		char dig[OL_ICCID_MAX + 1], txt[OL_MAX_STR + 1];
		size_t nref, ngot;

		CHECK_EQ(ol_iccid_digits("8988280666000000000F", dig), 19);
		CHECK(strcmp(dig, "8988280666000000000") == 0);
		CHECK_EQ(ol_iccid_digits("89 88-28\"06", dig), 8);
		CHECK_EQ(ol_iccid_digits("12345678901234567890123456", dig), OL_ICCID_MAX);
		CHECK_EQ(ol_iccid_digits("", dig), 0);
		CHECK_EQ(ol_text_clean("mfw_nrf91x1_2.0.3\r\n", txt, OL_MAX_STR), 17);
		CHECK(strcmp(txt, "mfw_nrf91x1_2.0.3") == 0);
		CHECK_EQ(ol_text_clean("a\x01\xff" "b", txt, OL_MAX_STR), 2);
		nref = ol_up_body_encode(&b, ref, sizeof(ref));
		memcpy(h.iccid, "8988280666000000000F", 21);
		memcpy(h.modem_fw, "mfw_nrf91x1_2.0.3\r\n", 20);
		ngot = ol_up_body_encode(&b, got, sizeof(got));
		CHECK_EQ(ngot, nref);
		CHECK(ngot == nref && memcmp(got, ref, nref) == 0);
		CHECK_EQ(ol_up_body_encode(&b, NULL, 0), nref); /* size-only pass agrees */
		memcpy(h.iccid, "8988280666000000000", 20);
		memcpy(h.modem_fw, "mfw_nrf91x1_2.0.3", 18);
	}

	/* One CAN session summary -> 73 bytes. */
	{
		ol_session_t ss;
		static const uint8_t k[8] = {1, 2, 3, 4, 11, 12, 13, 14};
		static const int32_t v[8] = {812, 655, 1234567, 1235012, 3712, 3901, 13850, 14420};

		memset(&ss, 0, sizeof(ss));
		ss.sn = 12;
		ss.kind = 1;
		ss.t0 = 1795000000u;
		ss.t1 = 1795002400u;
		ss.nm = 8;
		for (i = 0; i < 8; i++) {
			ss.mkey[i] = k[i];
			ss.mval[i] = v[i];
		}
		ss.nbus = 2;
		ss.bus[0].ch = 1;
		ss.bus[0].frames = 120345;
		ss.bus[0].kbps = 500;
		ss.bus[1].ch = 2;
		ss.bus[1].frames = 50211;
		ss.bus[1].kbps = 500;
		CHECK_EQ(ol_session_size(&ss), 73);
	}
}

static size_t enc_down(uint8_t *out, size_t cap, int variant)
{
	ol_cbor_w_t w;

	ol_cbor_w_init(&w, out, cap);
	if (variant == 0) {
		/* {1: t, 2: ack, 5: false, 7: true, 20: [1, h'..', {1: 2}], 30: {1: [1, 2]}} */
		ol_cbor_put_map(&w, 6);
		ol_cbor_put_uint(&w, 1);
		ol_cbor_put_uint(&w, 1795000002u);
		ol_cbor_put_uint(&w, 2);
		ol_cbor_put_uint(&w, 77);
		ol_cbor_put_uint(&w, 5);
		ol_cbor_put_bool(&w, false);
		ol_cbor_put_uint(&w, 7);
		ol_cbor_put_bool(&w, true);
		ol_cbor_put_uint(&w, 20);
		ol_cbor_put_array(&w, 3);
		ol_cbor_put_uint(&w, 1);
		ol_cbor_put_bstr(&w, (const uint8_t *)"0123456789abcdef", 16);
		ol_cbor_put_map(&w, 1);
		ol_cbor_put_uint(&w, 1);
		ol_cbor_put_int(&w, 2);
		ol_cbor_put_uint(&w, 30);
		ol_cbor_put_map(&w, 1);
		ol_cbor_put_uint(&w, 1);
		ol_cbor_put_array(&w, 2);
		ol_cbor_put_uint(&w, 1);
		ol_cbor_put_uint(&w, 2);
	} else {
		/* 409 reply: {1: t, 8: floor} ; settings with a bad trim shape */
		ol_cbor_put_map(&w, 3);
		ol_cbor_put_uint(&w, 1);
		ol_cbor_put_uint(&w, 1795000002u);
		ol_cbor_put_uint(&w, 6);
		ol_cbor_put_map(&w, 2);
		ol_cbor_put_uint(&w, 0);
		ol_cbor_put_uint(&w, 5);
		ol_cbor_put_uint(&w, 13);
		ol_cbor_put_tstr(&w, "no", 2);
		ol_cbor_put_uint(&w, 8);
		ol_cbor_put_uint(&w, 4000000000u);
	}
	return w.err ? 0 : w.len;
}

static void test_down_bodies(void)
{
	uint8_t buf[128];
	size_t n;
	ol_down_t d;

	n = enc_down(buf, sizeof(buf), 0);
	CHECK(n > 0);
	CHECK_EQ(ol_down_body_parse(buf, n, &d), OL_DOWN_OK);
	CHECK(d.cmd_present); /* skipped, not interpreted */
	CHECK(d.wipe);
	CHECK(d.has_claimed && !d.claimed);
	CHECK_EQ(d.ack_rn, 77);
	CHECK_EQ(ol_down_body_parse(buf, n - 1, &d), OL_DOWN_BAD_BODY);

	n = enc_down(buf, sizeof(buf), 1);
	CHECK_EQ(ol_down_body_parse(buf, n, &d), OL_DOWN_OK);
	CHECK(d.has_seq_floor && d.seq_floor == 4000000000u);
	CHECK(d.has_settings);
	CHECK(d.settings.present & (1u << 13));
	CHECK(!d.settings.trim_shape_ok);
	CHECK(!d.has_ack_rn);
}

static void test_http(void)
{
	char head[256];
	uint8_t buf[512];
	size_t n;
	ol_http_resp_t r;
	static const char *exp = "POST /device/v1/ingest HTTP/1.1\r\nHost: api.oceanlive.org\r\nUser-Agent: OLD/0.1.0\r\n"
				 "Content-Type: application/cbor\r\nContent-Length: 91\r\nConnection: close\r\n\r\n";
	static const char *r200 = "HTTP/1.1 200 OK\r\nDate: x\r\ncontent-type: application/cbor\r\nCONTENT-LENGTH: 3\r\n"
				  "cf-ray: abc\r\n\r\nxyz";
	static const char *r429 = "HTTP/1.1 429 Too Many Requests\r\nRetry-After: 120\r\nContent-Length: 0\r\n\r\n";
	static const char *rch = "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n3\r\nabc\r\n2;x=y\r\nde\r\n0\r\n\r\n";
	static const char *rclose = "HTTP/1.1 200 OK\r\nConnection: close\r\n\r\nbody";

	n = ol_http_request_head(head, sizeof(head), "api.oceanlive.org", OL_HTTP_PATH_INGEST, "0.1.0", 91, true);
	CHECK_EQ(n, strlen(exp));
	CHECK(memcmp(head, exp, n) == 0);
	n = ol_http_request_head(head, sizeof(head), "api.oceanlive.org", OL_HTTP_PATH_INGEST, "0.1.0", 91, false);
	CHECK(strstr(head, "Connection") == NULL || (size_t)(strstr(head, "Connection") - head) > n);
	CHECK_EQ(ol_http_request_head(head, 20, "api.oceanlive.org", OL_HTTP_PATH_INGEST, "0.1.0", 91, true), 0);

	n = strlen(r200);
	memcpy(buf, r200, n);
	CHECK_EQ(ol_http_parse(buf, n, sizeof(buf), false, &r), OL_HTTP_DONE);
	CHECK_EQ(r.status, 200);
	CHECK_EQ(r.body_len, 3);
	CHECK(r.body != NULL && memcmp(r.body, "xyz", 3) == 0);
	CHECK_EQ(ol_http_parse(buf, n - 1, sizeof(buf), false, &r), OL_HTTP_MORE);
	CHECK_EQ(ol_http_parse(buf, n - 1, sizeof(buf), true, &r), OL_HTTP_ERROR);
	CHECK_EQ(ol_http_parse(buf, 10, sizeof(buf), false, &r), OL_HTTP_MORE);

	n = strlen(r429);
	memcpy(buf, r429, n);
	CHECK_EQ(ol_http_parse(buf, n, sizeof(buf), false, &r), OL_HTTP_DONE);
	CHECK_EQ(r.status, 429);
	CHECK(r.has_retry_after && r.retry_after == 120);

	n = strlen(rch);
	memcpy(buf, rch, n);
	CHECK_EQ(ol_http_parse(buf, n - 2, sizeof(buf), false, &r), OL_HTTP_MORE);
	CHECK_EQ(ol_http_parse(buf, n, sizeof(buf), false, &r), OL_HTTP_DONE);
	CHECK_EQ(r.body_len, 5);
	CHECK(r.body != NULL && memcmp(r.body, "abcde", 5) == 0);

	n = strlen(rclose);
	memcpy(buf, rclose, n);
	CHECK_EQ(ol_http_parse(buf, n, sizeof(buf), false, &r), OL_HTTP_MORE);
	CHECK_EQ(ol_http_parse(buf, n, sizeof(buf), true, &r), OL_HTTP_DONE);
	CHECK(r.conn_close);
	CHECK_EQ(r.body_len, 4);

	memcpy(buf, "HTTX/1.1 200 OK\r\n\r\n", 19);
	CHECK_EQ(ol_http_parse(buf, 19, sizeof(buf), false, &r), OL_HTTP_ERROR);
}

/* One 8 KB piece of an update (the Nova Light build), as a 206 with a length and chunked: the limit is
 * the caller's buffer, not a fixed size. */
static void test_http_big(void)
{
	static uint8_t buf[8192 + 1024], big[8192];
	ol_http_resp_t r;
	size_t h, n, i;

	for (i = 0; i < sizeof(big); i++) {
		big[i] = (uint8_t)(i * 7u + (i >> 8));
	}
	h = (size_t)snprintf((char *)buf, sizeof(buf),
			     "HTTP/1.1 206 Partial Content\r\nContent-Range: bytes 0-8191/90000\r\n"
			     "Content-Length: 8192\r\n\r\n");
	memcpy(buf + h, big, sizeof(big));
	n = h + sizeof(big);
	for (i = 1; i < n; i += 700) {
		CHECK_EQ(ol_http_parse(buf, i, sizeof(buf), false, &r), OL_HTTP_MORE);
	}
	CHECK_EQ(ol_http_parse(buf, n, sizeof(buf), false, &r), OL_HTTP_DONE);
	CHECK_EQ(r.status, 206);
	CHECK_EQ(r.body_len, 8192);
	CHECK(memcmp(r.body, big, sizeof(big)) == 0);
	/* a body that can't fit in the buffer is refused at once */
	CHECK_EQ(ol_http_parse(buf, h, 8192, false, &r), OL_HTTP_ERROR);

	h = (size_t)snprintf((char *)buf, sizeof(buf),
			     "HTTP/1.1 206 Partial Content\r\nTransfer-Encoding: chunked\r\n\r\n1800\r\n");
	memcpy(buf + h, big, 0x1800);
	n = h + 0x1800u;
	n += (size_t)snprintf((char *)buf + n, sizeof(buf) - n, "\r\n800\r\n");
	memcpy(buf + n, big + 0x1800, 0x800);
	n += 0x800u;
	n += (size_t)snprintf((char *)buf + n, sizeof(buf) - n, "\r\n0\r\n\r\n");
	CHECK_EQ(ol_http_parse(buf, n - 1u, sizeof(buf), false, &r), OL_HTTP_MORE);
	CHECK_EQ(ol_http_parse(buf, n, sizeof(buf), false, &r), OL_HTTP_DONE);
	CHECK_EQ(r.body_len, 8192);
	CHECK(memcmp(r.body, big, sizeof(big)) == 0);
	/* a chunk size beyond the buffer */
	n = (size_t)snprintf((char *)buf, sizeof(buf), "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\nFFFFFF\r\n");
	CHECK_EQ(ol_http_parse(buf, n, sizeof(buf), false, &r), OL_HTTP_ERROR);
}

void test_proto(void)
{
	test_sha();
	test_cbor();
	test_vectors();
	test_sizes();
	test_down_bodies();
	test_http();
	test_http_big();
}
