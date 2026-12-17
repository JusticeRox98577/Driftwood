/*
 * Shared vector: an uplink body built the way the firmware builds one
 * (ol_batch_fill + ol_up_body_encode), with the cases a hand-made vector
 * misses: hello with a modem ICCID padded with 'F' and a modem firmware
 * string with CR LF, readings without a clock (flag 5) from earlier in a
 * boot, a clock correction of two days between two readings with the same
 * flags, a skipped reading (flag 4), control events with an unknown time,
 * and a CAN session with bus rows.
 *
 * The same bytes (FW_VEC_BODY) are parsed by the server's parseUpBody in
 * ask-proxy/test/devices.test.ts ("parses a body built by the firmware").
 * Change both together.
 */
#include "ol_batch.h"
#include "ol_test.h"

static const char FW_VEC_BODY[] =
	"a9011a6afd86c002191388030c04020589830100001a1a2b3c4d003864181818250002184106a90101020203716d6677"
	"5f6e7266393178315f322e302e33047338393838323238303636363030303030303031050106f607193000080b091a5e"
	"ed12340786861901f4181e00182819314280861901f519014a19012c182019313f8122861901f71a6afa798019012c02"
	"193135822020861901fa1a6afd200419012c021931328120861901fc1a6afd225c00110080861901fd1a6afd2298183c"
	"011937c8821414088384185a00101901f385185b1a6afa7aac070419100485185c1a6afa7bd80d38c70209818603031a"
	"6afd22981a6afd232ea20d1937aa0e19382c8485011903e800001901f485021907d001001901f48503190bb802001901"
	"f48504190fa00318fa1901f4";

static size_t fw_vector(uint8_t *out, size_t cap)
{
	static ol_rd_t rd[12];
	static ol_seg_t seg[OL_MAX_SEGMENTS];
	static ol_event_t ev[3];
	static ol_session_t ss;
	ol_status_t st;
	ol_hello_t h;
	ol_up_body_t b;
	ol_batch_limits_t lim;
	size_t i, nused = 0;

	memset(&st, 0, sizeof(st));
	st.fw[0] = 1;
	st.fwb = 0x1a2b3c4du;
	st.rsrp = -101;
	st.tmp = 24;
	st.kb = 37;
	st.pend = 0;
	st.fails = 2;
	st.mode = OL_MODE_UNCLAIMED | OL_MODE_PSM;

	memset(&h, 0, sizeof(h));
	h.hw_rev = 1;
	h.variant = OL_VARIANT_CAN4;
	memcpy(h.modem_fw, "mfw_nrf91x1_2.0.3\r\n", 20);
	memcpy(h.iccid, "8988228066600000001F", 21);
	h.reset_reason = 1;
	h.has_cal = false;
	h.ring_cap = 12288;
	h.features = OL_FEAT_12V | OL_FEAT_CAN_LISTEN | OL_FEAT_GOVERNOR;
	h.epoch = 0x5eed1234u;

	/* Three readings before the clock was set (uptime stamps), the first after a reset. */
	for (i = 0; i < 3; i++) {
		rd[i].rn = 500u + (uint32_t)i;
		rd[i].t = 30u + 300u * (uint32_t)i;
		rd[i].mv = (uint16_t)(12610 - 3 * (int)i);
		rd[i].fl = (uint8_t)(OL_FL_NOCLOCK | (i == 0 ? OL_FL_RESET : 0u));
	}
	/* Resting readings with a clock, then a correction of +173100 s with the same flags. */
	for (i = 3; i < 8; i++) {
		rd[i].rn = 500u + (uint32_t)i;
		rd[i].t = 1794800000u + 300u * (uint32_t)(i - 3);
		rd[i].mv = (uint16_t)(12600 - (int)i);
		rd[i].fl = OL_FL_RESTING;
	}
	rd[6].t = rd[5].t + 173100u;
	rd[7].t = rd[6].t + 300u;
	/* A skipped reading (overvoltage guard), then awake readings at 60 s. */
	rd[8].rn = 508;
	rd[8].t = rd[7].t + 300u;
	rd[8].mv = 0;
	rd[8].fl = OL_FL_SKIPPED | OL_FL_AWAKE;
	for (i = 9; i < 12; i++) {
		rd[i].rn = 500u + (uint32_t)i;
		rd[i].t = rd[8].t + 60u * (uint32_t)(i - 8);
		rd[i].mv = (uint16_t)(14100 + 20 * (int)i);
		rd[i].fl = OL_FL_AWAKE;
	}

	/* Control events, one logged before the clock was ever set (t = 0). */
	ev[0].ern = 90;
	ev[0].t = 0;
	ev[0].type = OL_EV_WIPED;
	ev[0].nv = 1;
	ev[0].v1 = 499;
	ev[1].ern = 91;
	ev[1].t = 1794800300u;
	ev[1].type = OL_EV_SETTINGS_APPLIED;
	ev[1].nv = 2;
	ev[1].v1 = 4;
	ev[1].v2 = (1 << 12) | (1 << 2);
	ev[2].ern = 92;
	ev[2].t = 1794800600u;
	ev[2].type = OL_EV_TRIM_APPLIED;
	ev[2].nv = 2;
	ev[2].v1 = -200;
	ev[2].v2 = OL_TRIM_CLAMPED;

	memset(&ss, 0, sizeof(ss));
	ss.sn = 3;
	ss.kind = 3;
	ss.t0 = rd[9].t;
	ss.t1 = rd[11].t + 30u;
	ss.nm = 2;
	ss.mkey[0] = 13;
	ss.mval[0] = 14250;
	ss.mkey[1] = 14;
	ss.mval[1] = 14380;
	ss.nbus = 4;
	for (i = 0; i < 4; i++) {
		ss.bus[i].ch = (uint8_t)(i + 1);
		ss.bus[i].frames = 1000u * (uint32_t)(i + 1);
		ss.bus[i].err = (uint32_t)i;
		ss.bus[i].fd = i == 3 ? 250u : 0u;
		ss.bus[i].kbps = 500;
	}

	memset(&b, 0, sizeof(b));
	b.now = 1795000000u;
	b.up = 5000;
	b.boot = 12;
	b.why = OL_WHY_BOOT;
	b.status = &st;
	b.hello = &h;
	lim.max_body = ol_batch_body_budget(OL_FRAME_MAX);
	lim.max_readings = OL_MAX_READINGS;
	lim.max_events = OL_MAX_EVENTS;
	lim.max_sessions = OL_MAX_SESSIONS;
	if (ol_batch_fill(&b, &lim, ev, 3, &ss, 1, rd, 12, seg, OL_MAX_SEGMENTS, &nused) == 0u || nused != 12u) {
		return 0;
	}
	return ol_up_body_encode(&b, out, cap);
}

void test_fwvector(void)
{
	static uint8_t body[1024];
	static char hex[2049];
	size_t n = fw_vector(body, sizeof(body));

	CHECK(n > 0u);
	t_bin2hex(body, n, hex);
	CHECK(strcmp(hex, FW_VEC_BODY) == 0);
	if (strcmp(hex, FW_VEC_BODY) != 0) {
		printf("\nfirmware vector body (%u bytes):\n%s\n", (unsigned)n, hex);
	}
}
