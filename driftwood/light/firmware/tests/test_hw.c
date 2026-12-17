/* MCP2518FD listen-only rules, 12V conversion and CAN summaries. */
#include "ol_adc.h"
#include "ol_can_summary.h"
#include "ol_mcp2518fd.h"
#include "ol_test.h"

static void put_le32(uint8_t *p, uint32_t v)
{
	p[0] = (uint8_t)v;
	p[1] = (uint8_t)(v >> 8);
	p[2] = (uint8_t)(v >> 16);
	p[3] = (uint8_t)(v >> 24);
}

static void test_mcp(void)
{
	uint8_t cmd[2], obj[76];
	ol_mcp_bt_t bt;
	ol_mcp_filter_t f;
	ol_can_frame_t fr;
	uint32_t fo = 0, mk = 0, m, safe = 0;
	uint16_t a;

	ol_mcp_cmd(OL_MCP_INS_READ, OL_MCP_C1CON, cmd);
	CHECK_EQ(cmd[0], 0x30);
	CHECK_EQ(cmd[1], 0x00);
	ol_mcp_cmd(OL_MCP_INS_WRITE, OL_MCP_IOCON, cmd);
	CHECK_EQ(cmd[0], 0x2E);
	CHECK_EQ(cmd[1], 0x04);

	/* The configuration value: Config request, SERR2LOM, no TXQ, no TEF. */
	CHECK_EQ(OL_MCP_C1CON_CFG, 0x04041760UL);
	CHECK(ol_mcp_write_allowed(OL_MCP_C1CON, OL_MCP_C1CON_CFG));

	/* Every REQOP value: only Config (4), Listen Only (3) and Sleep (1) may be requested. */
	for (m = 0; m < 8; m++) {
		uint32_t v = (OL_MCP_C1CON_CFG & ~OL_MCP_CON_REQOP_MASK) | (m << 24);
		bool ok = ol_mcp_write_allowed(OL_MCP_C1CON, v);
		bool ok8 = ol_mcp_write8_allowed(OL_MCP_C1CON + 3u, (uint8_t)m);
		bool want = (m == 1u || m == 3u || m == 4u);

		CHECK_EQ(ok, want);
		CHECK_EQ(ok8, want);
		CHECK_EQ(ol_mcp_reqop_byte((uint8_t)m) != 0xFFu, want);
		CHECK_EQ(ol_mcp_opmod_is_safe(m << 21), want);
		safe += want ? 1u : 0u;
	}
	CHECK_EQ(safe, 3);
	/* Normal CAN FD (0), Normal CAN 2.0 (6) and Restricted Operation (7, ACKs) are refused. */
	CHECK(!ol_mcp_write8_allowed(OL_MCP_C1CON + 3u, 0));
	CHECK(!ol_mcp_write8_allowed(OL_MCP_C1CON + 3u, 6));
	CHECK(!ol_mcp_write8_allowed(OL_MCP_C1CON + 3u, 7));
	CHECK(!ol_mcp_write8_allowed(OL_MCP_C1CON + 3u, 3u | 0x08u)); /* ABAT */
	CHECK(!ol_mcp_write8_allowed(OL_MCP_C1CON + 3u, 3u | 0x10u)); /* TXBWS */
	/* CiCON with TX features or without SERR2LOM is refused. */
	CHECK(!ol_mcp_write_allowed(OL_MCP_C1CON, OL_MCP_C1CON_CFG | OL_MCP_CON_TXQEN));
	CHECK(!ol_mcp_write_allowed(OL_MCP_C1CON, OL_MCP_C1CON_CFG | OL_MCP_CON_STEF));
	CHECK(!ol_mcp_write_allowed(OL_MCP_C1CON, OL_MCP_C1CON_CFG | OL_MCP_CON_RTXAT));
	CHECK(!ol_mcp_write_allowed(OL_MCP_C1CON, OL_MCP_C1CON_CFG & ~OL_MCP_CON_SERR2LOM));
	CHECK(!ol_mcp_write_allowed(OL_MCP_C1CON, 0x04980760UL)); /* the reset value: TXQEN, STEF, no SERR2LOM */
	/* FIFOs: RX only; the TXQ, TXREQ and message RAM are never written. */
	CHECK(ol_mcp_write_allowed(OL_MCP_FIFOCON(1u), OL_MCP_FIFO1_CFG));
	CHECK(!ol_mcp_write_allowed(OL_MCP_FIFOCON(1u), OL_MCP_FIFO1_CFG | OL_MCP_FIFO_TXEN));
	CHECK(!ol_mcp_write_allowed(OL_MCP_FIFOCON(1u), OL_MCP_FIFO1_CFG | OL_MCP_FIFO_TXREQ));
	CHECK(!ol_mcp_write_allowed(OL_MCP_FIFOCON(0u), 0));
	CHECK(!ol_mcp_write_allowed(OL_MCP_C1TXQCON, 0));
	CHECK(!ol_mcp_write_allowed(OL_MCP_C1TXREQ, 0));
	CHECK(!ol_mcp_write_allowed(OL_MCP_C1TXREQ, 1));
	CHECK(!ol_mcp_write_allowed(OL_MCP_C1TEFCON, 0));
	CHECK(ol_mcp_write_allowed(OL_MCP_FIFOSTA(1u), 0)); /* clearing RXOVIF */
	CHECK(!ol_mcp_write_allowed(OL_MCP_FIFOSTA(0u), 0)); /* TXQ status */
	CHECK(!ol_mcp_write_allowed(OL_MCP_FIFOUA(1u), 0));
	for (a = OL_MCP_RAM_START; a <= OL_MCP_RAM_END; a = (uint16_t)(a + 4u)) {
		if (ol_mcp_write_allowed(a, 0)) {
			CHECK(0);
			break;
		}
	}
	CHECK(!ol_mcp_write_allowed(OL_MCP_C1CON + 1u, 0)); /* unaligned */
	CHECK(ol_mcp_write8_allowed(OL_MCP_FIFOCON(1u) + 1u, 0x01)); /* UINC */
	CHECK(!ol_mcp_write8_allowed(OL_MCP_FIFOCON(1u) + 1u, 0x02)); /* TXREQ */
	CHECK(!ol_mcp_write8_allowed(OL_MCP_FIFOCON(0u) + 1u, 0x01)); /* TXQ */
	CHECK(!ol_mcp_write8_allowed(OL_MCP_FIFOCON(1u), 0x80)); /* TXEN byte */
	/* Filters, bit timing and oscillator are fine. IOCON only byte by byte (test_mcp.c). */
	CHECK(ol_mcp_write_allowed(OL_MCP_FLTCON(0u), 0x81));
	CHECK(ol_mcp_write_allowed(OL_MCP_FLTOBJ(31u), 0));
	CHECK(ol_mcp_write_allowed(OL_MCP_MASK(31u), 0));
	CHECK(ol_mcp_write_allowed(OL_MCP_OSC, 0));
	CHECK(!ol_mcp_write_allowed(OL_MCP_IOCON, OL_MCP_IOCON_SILENT));
	CHECK(ol_mcp_write_allowed(OL_MCP_C1NBTCFG, 0));
	CHECK(!ol_mcp_write_allowed(OL_MCP_DEVID, 0));

	/* Bit timing at 40 MHz */
	CHECK_EQ(ol_mcp_bittiming(40000000u, 500000u, 800, false, &bt), 0);
	CHECK_EQ(bt.brp, 1);
	CHECK_EQ(bt.tseg1, 63);
	CHECK_EQ(bt.tseg2, 16);
	CHECK_EQ(ol_mcp_btcfg_value(&bt), 0x003E0F0FUL);
	CHECK_EQ(ol_mcp_bittiming(40000000u, 250000u, 800, false, &bt), 0);
	CHECK_EQ(ol_mcp_btcfg_value(&bt), 0x007E1F1FUL);
	CHECK_EQ(ol_mcp_bittiming(40000000u, 1000000u, 800, false, &bt), 0);
	CHECK_EQ(ol_mcp_btcfg_value(&bt), 0x001E0707UL);
	CHECK_EQ(ol_mcp_bittiming(40000000u, 125000u, 800, false, &bt), 0);
	CHECK_EQ(1 + bt.tseg1 + bt.tseg2, 320u / bt.brp);
	CHECK_EQ(ol_mcp_bittiming(40000000u, 2000000u, 800, true, &bt), 0);
	CHECK_EQ(ol_mcp_btcfg_value(&bt), 0x000E0303UL);
	CHECK_EQ(ol_mcp_bittiming(40000000u, 5000000u, 750, true, &bt), 0);
	CHECK_EQ(1 + bt.tseg1 + bt.tseg2, 8);
	CHECK_EQ(ol_mcp_bittiming(40000000u, 0u, 800, true, &bt), -1);
	CHECK_EQ(ol_mcp_bittiming(40000000u, 333333u, 800, false, &bt), -1); /* no exact setting */

	/* Filters */
	f.id = 0x123;
	f.mask = 0x7FF;
	f.ext = false;
	f.any_type = false;
	ol_mcp_filter_encode(&f, &fo, &mk);
	CHECK_EQ(fo, 0x123);
	CHECK_EQ(mk, 0x7FFUL | (1UL << 30));
	f.id = 0x18DAF110u;
	f.mask = 0x1FFFFFFFu;
	f.ext = true;
	ol_mcp_filter_encode(&f, &fo, &mk);
	CHECK_EQ(fo & 0x7FFu, 0x18DAF110u >> 18);
	CHECK_EQ((fo >> 11) & 0x3FFFFu, 0x18DAF110u & 0x3FFFFu);
	CHECK(fo & (1UL << 30));
	f.id = 0;
	f.mask = 0;
	f.any_type = true; /* accept everything */
	ol_mcp_filter_encode(&f, &fo, &mk);
	CHECK_EQ(mk, 0);
	CHECK_EQ(ol_mcp_fltcon_byte(true), 0x81);

	/* DLC and RX objects */
	CHECK_EQ(ol_mcp_dlc_to_len(8, false), 8);
	CHECK_EQ(ol_mcp_dlc_to_len(15, false), 8);
	CHECK_EQ(ol_mcp_dlc_to_len(9, true), 12);
	CHECK_EQ(ol_mcp_dlc_to_len(15, true), 64);
	memset(obj, 0, sizeof(obj));
	put_le32(obj, 0x123);
	put_le32(obj + 4, 8u | (3u << 11));
	put_le32(obj + 8, 123456u);
	obj[12] = 0xAB;
	ol_mcp_parse_rx(obj, &fr);
	CHECK_EQ(fr.id, 0x123);
	CHECK(!fr.ext && !fr.fd);
	CHECK_EQ(fr.len, 8);
	CHECK_EQ(fr.filhit, 3);
	CHECK_EQ(fr.ts, 123456u);
	CHECK_EQ(fr.data[0], 0xAB);
	put_le32(obj, (0x18DAF110u >> 18) | ((0x18DAF110u & 0x3FFFFu) << 11));
	put_le32(obj + 4, 15u | (1u << 4) | (1u << 6) | (1u << 7));
	ol_mcp_parse_rx(obj, &fr);
	CHECK(fr.ext && fr.fd && fr.brs);
	CHECK_EQ(fr.id, 0x18DAF110u);
	CHECK_EQ(fr.len, 64);
}

static void test_adc(void)
{
	ol_cal_t cal;
	int32_t mv;
	int64_t uv;

	/* Full scale = 21.6 V at pin 16. */
	uv = ol_adc_code_to_vin_uv(4096);
	CHECK_EQ(uv, 21600000);
	CHECK_EQ(ol_adc_code_to_vin_uv(-5), 0);
	/* 12.6 V -> 1.4 V at AIN6 -> code 2389.33 */
	mv = ol_adc_to_mv(2389, NULL, 0);
	CHECK(mv >= 12590 && mv <= 12600);
	CHECK_EQ(ol_adc_to_mv(2389, NULL, 50), mv + 50);
	CHECK_EQ(ol_adc_to_mv(0, NULL, -200), 0);
	/* Two-point calibration at 11.000 / 14.000 V: a board reading 0.5 % low with a 20 mV offset. */
	CHECK_EQ(ol_cal_from_points(10965000, 13950000, 11000000, 14000000, &cal), 0);
	CHECK(cal.valid);
	{
		/* Apply the calibration to the two raw readings: within 1 mV of the references. */
		int64_t m1 = 10965000, m2 = 13950000;
		int64_t c1 = m1 + m1 * cal.gain_ppm / 1000000 + cal.offset_uv;
		int64_t c2 = m2 + m2 * cal.gain_ppm / 1000000 + cal.offset_uv;

		CHECK(c1 > 10999000 && c1 < 11001000);
		CHECK(c2 > 13999000 && c2 < 14001000);
	}
	CHECK_EQ(ol_cal_from_points(14000000, 11000000, 11000000, 14000000, &cal), -1);
	CHECK_EQ(ol_cal_from_points(5000000, 6000000, 11000000, 14000000, &cal), -1); /* nonsense board */
}

static void test_summary(void)
{
	ol_sess_acc_t a;
	ol_session_t s;
	uint32_t i;

	memset(&a, 0, sizeof(a));
	CHECK(!ol_sess_end(&a, 0, 0, &s)); /* no session active */
	ol_sess_begin(&a, 5, 1000, 0);
	ol_sess_mv(&a, 14200);
	ol_sess_mv(&a, 13900);
	ol_sess_mv(&a, 14500);
	for (i = 0; i < 1000; i++) {
		ol_sess_frame(&a, 1, 8, false, false); /* 111 bits each */
	}
	ol_sess_frame(&a, 4, 64, true, true);
	ol_sess_frame(&a, 9, 8, false, false); /* no channel 9: ignored */
	ol_sess_errors(&a, 2, 3);
	ol_sess_frames_counted(&a, 3, 10);
	ol_sess_metric_max(&a, 64, 1); /* out of registry: ignored */
	ol_sess_metric_min(&a, 1, 812);
	CHECK(ol_sess_end(&a, 1060, 1795000000u, &s));
	CHECK(!a.active);
	CHECK_EQ(s.sn, 5);
	CHECK_EQ(s.kind, OL_SESS_KIND_AWAKE);
	CHECK_EQ(s.t0, 1795000000u - 60u); /* clock set during the session */
	CHECK_EQ(s.t1, 1795000000u);
	CHECK_EQ(s.nm, 3);
	CHECK_EQ(s.mkey[0], 1);
	CHECK_EQ(s.mkey[1], 13);
	CHECK_EQ(s.mval[1], 13900);
	CHECK_EQ(s.mkey[2], 14);
	CHECK_EQ(s.mval[2], 14500);
	CHECK_EQ(s.nbus, 4);
	CHECK_EQ(s.bus[0].ch, 1);
	CHECK_EQ(s.bus[0].frames, 1000);
	CHECK_EQ(s.bus[0].kbps, 1); /* 111000 bits / 60 s */
	CHECK_EQ(s.bus[1].err, 3);
	CHECK_EQ(s.bus[2].frames, 10);
	CHECK_EQ(s.bus[3].fd, 1);
	CHECK_EQ(ol_can_frame_bits(8, false, false), 111);
	CHECK_EQ(ol_can_frame_bits(0, false, true), 67);
	CHECK(!ol_sess_end(&a, 2000, 0, &s));
	/* No clock at all */
	ol_sess_begin(&a, 6, 0, 0);
	CHECK(ol_sess_end(&a, 100, 0, &s));
	CHECK_EQ(s.t0, 0);
	CHECK_EQ(s.t1, 0);
	CHECK_EQ(s.nm, 0);
}

void test_hw(void)
{
	test_mcp();
	test_adc();
	test_summary();
}
