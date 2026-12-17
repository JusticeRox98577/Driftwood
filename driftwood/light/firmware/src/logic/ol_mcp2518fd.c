#include "ol_mcp2518fd.h"

void ol_mcp_cmd(uint8_t ins, uint16_t addr, uint8_t out[2])
{
	out[0] = (uint8_t)((uint8_t)(ins << 4) | (uint8_t)((addr >> 8) & 0x0Fu));
	out[1] = (uint8_t)(addr & 0xFFu);
}

static bool mode_allowed(uint32_t mode)
{
	return mode == OL_MCP_MODE_CONFIG || mode == OL_MCP_MODE_LISTEN_ONLY || mode == OL_MCP_MODE_SLEEP;
}

uint8_t ol_mcp_opmod(uint32_t c1con)
{
	return (uint8_t)((c1con & OL_MCP_CON_OPMOD_MASK) >> OL_MCP_CON_OPMOD_SHIFT);
}

bool ol_mcp_opmod_is_safe(uint32_t c1con)
{
	return mode_allowed(ol_mcp_opmod(c1con));
}

uint8_t ol_mcp_reqop_byte(uint8_t mode)
{
	return mode_allowed(mode) ? mode : 0xFFu;
}

static bool is_rx_fifocon(uint16_t addr)
{
	/* FIFO 1..31 control registers. FIFO 0 is the TXQ and is never written. */
	return addr >= OL_MCP_FIFOCON(1u) && addr <= OL_MCP_FIFOCON(31u) && (addr - OL_MCP_FIFOCON(0u)) % 12u == 0u;
}

bool ol_mcp_write_allowed(uint16_t addr, uint32_t v)
{
	if ((addr & 3u) != 0u) {
		return false;
	}
	switch (addr) {
	case OL_MCP_C1CON:
		return mode_allowed((v & OL_MCP_CON_REQOP_MASK) >> OL_MCP_CON_REQOP_SHIFT) &&
		       (v & (OL_MCP_CON_TXQEN | OL_MCP_CON_STEF | OL_MCP_CON_RTXAT | OL_MCP_CON_ABAT |
			     OL_MCP_CON_TXBWS_MASK)) == 0u &&
		       (v & OL_MCP_CON_SERR2LOM) != 0u;
	case OL_MCP_C1NBTCFG:
	case OL_MCP_C1DBTCFG:
	case OL_MCP_C1TDC:
	case OL_MCP_C1TBC:
	case OL_MCP_C1TSCON:
	case OL_MCP_C1INT:
	case OL_MCP_C1BDIAG0:
	case OL_MCP_C1BDIAG1:
	case OL_MCP_OSC:
	case OL_MCP_ECCCON:
	case OL_MCP_ECCSTAT:
		return true;
	default:
		break;
	}
	if (is_rx_fifocon(addr)) {
		return (v & (OL_MCP_FIFO_TXEN | OL_MCP_FIFO_TXREQ)) == 0u;
	}
	if (addr >= 4u && is_rx_fifocon((uint16_t)(addr - 4u))) {
		return true; /* CiFIFOSTAm (m >= 1): writing can only clear status flags */
	}
	if (addr >= OL_MCP_FLTCON(0u) && addr <= OL_MCP_FLTCON(7u)) {
		return true;
	}
	if (addr >= OL_MCP_FLTOBJ(0u) && addr <= OL_MCP_MASK(31u)) {
		return true;
	}
	/* CiTXREQ, CiTXQCON, CiTEFCON, message RAM, IOCON (bytes only, see below) and anything else: refused. */
	return false;
}

bool ol_mcp_write8_allowed(uint16_t addr, uint8_t v)
{
	if (addr == OL_MCP_C1CON + 3u) {
		/* REQOP<2:0> in bits 0-2, ABAT bit 3, TXBWS bits 4-7. */
		return (v & 0xF8u) == 0u && mode_allowed(v & 0x07u);
	}
	if (addr >= 1u && is_rx_fifocon((uint16_t)(addr - 1u))) {
		/* Byte 1 of an RX FIFO control register: UINC (bit 0) and FRESET (bit 2) only. */
		return (v & 0xFAu) == 0u;
	}
	switch (addr) {
	case OL_MCP_IOCON:
		/* TRIS0 (bit 0), TRIS1 (bit 1), XSTBYEN (bit 6): never XSTBY. TRIS0 = 0 is only
		 * written after IOCON read back ol_mcp_iocon_ready_to_drive (ol_mcp_drv.c). */
		return (v & 0xFCu) == 0u;
	case OL_MCP_IOCON + 1u:
		/* LAT0 (bit 0), LAT1 (bit 1): the GPIO0 latch is never written low (S stays high). */
		return (v & 0xFCu) == 0u && (v & 0x01u) != 0u;
	case OL_MCP_IOCON + 3u:
		/* PM0 (bit 0), PM1 (bit 1), TXCANOD (bit 4), SOF (bit 5), INTOD (bit 6): GPIO0 stays a GPIO. */
		return (v & 0x8Cu) == 0u && (v & 0x01u) != 0u;
	default:
		/* IOCON + 2 (GPIO status) included: writing it clears LAT0/LAT1 (errata DS80000789 item 5). */
		return false;
	}
}

bool ol_mcp_iocon_ready_to_drive(uint32_t io)
{
	const uint32_t m = OL_MCP_IOCON_PM0 | OL_MCP_IOCON_XSTBYEN | OL_MCP_IOCON_LAT0 | OL_MCP_IOCON_TRIS0;

	return (io & m) == (OL_MCP_IOCON_PM0 | OL_MCP_IOCON_LAT0 | OL_MCP_IOCON_TRIS0);
}

bool ol_mcp_iocon_drives_silent(uint32_t io)
{
	const uint32_t m = OL_MCP_IOCON_PM0 | OL_MCP_IOCON_XSTBYEN | OL_MCP_IOCON_LAT0 | OL_MCP_IOCON_TRIS0;

	/* Only the bits that decide the S level are compared (SOF, PM1, TRIS1 do not). */
	return (io & m) == (OL_MCP_IOCON_PM0 | OL_MCP_IOCON_LAT0) && (io & OL_MCP_IOCON_GPIO0) != 0u;
}

int ol_mcp_bittiming(uint32_t sysclk_hz, uint32_t bitrate, uint32_t sp_permille, bool data_phase, ol_mcp_bt_t *bt)
{
	const uint32_t tseg1_max = data_phase ? 32u : 256u;
	const uint32_t tseg2_max = data_phase ? 16u : 128u;
	const uint32_t sjw_max = data_phase ? 16u : 128u;
	uint32_t brp;

	if (bitrate == 0u || sp_permille == 0u || sp_permille >= 1000u) {
		return -1;
	}
	for (brp = 1; brp <= 256u; brp++) {
		uint64_t div = (uint64_t)brp * bitrate;
		uint32_t n, tseg2, tseg1;

		if (sysclk_hz % div != 0u) {
			continue;
		}
		n = (uint32_t)(sysclk_hz / div);
		if (n < 4u || n > 1u + tseg1_max + tseg2_max) {
			continue;
		}
		tseg2 = (n * (1000u - sp_permille) + 500u) / 1000u;
		if (tseg2 < 1u) {
			tseg2 = 1u;
		}
		if (tseg2 > tseg2_max) {
			tseg2 = tseg2_max;
		}
		tseg1 = n - 1u - tseg2;
		if (tseg1 < 1u || tseg1 > tseg1_max) {
			continue;
		}
		bt->brp = brp;
		bt->tseg1 = tseg1;
		bt->tseg2 = tseg2;
		bt->sjw = tseg2 < sjw_max ? tseg2 : sjw_max;
		return 0;
	}
	return -1;
}

uint32_t ol_mcp_btcfg_value(const ol_mcp_bt_t *bt)
{
	return ((bt->brp - 1u) << 24) | ((bt->tseg1 - 1u) << 16) | ((bt->tseg2 - 1u) << 8) | (bt->sjw - 1u);
}

uint32_t ol_mcp_tdc_value(const ol_mcp_bt_t *dbt)
{
	/* Automatic TDC (only matters when transmitting, which never happens here). */
	uint32_t tdco = dbt->brp * dbt->tseg1;

	if (tdco > 63u) {
		tdco = 63u;
	}
	return (2UL << 16) | (tdco << 8);
}

void ol_mcp_filter_encode(const ol_mcp_filter_t *f, uint32_t *fltobj, uint32_t *mask)
{
	if (f->ext) {
		*fltobj = ((f->id >> 18) & 0x7FFu) | ((f->id & 0x3FFFFu) << 11) | (1UL << 30);
		*mask = ((f->mask >> 18) & 0x7FFu) | ((f->mask & 0x3FFFFu) << 11);
	} else {
		*fltobj = f->id & 0x7FFu;
		*mask = f->mask & 0x7FFu;
	}
	if (!f->any_type) {
		*mask |= 1UL << 30; /* MIDE: only frames whose IDE matches EXIDE */
	}
}

uint8_t ol_mcp_fltcon_byte(bool enable)
{
	return (uint8_t)((enable ? 0x80u : 0x00u) | (OL_MCP_RX_FIFO & 0x1Fu));
}

uint8_t ol_mcp_dlc_to_len(uint8_t dlc, bool fd)
{
	static const uint8_t fd_len[16] = {0, 1, 2, 3, 4, 5, 6, 7, 8, 12, 16, 20, 24, 32, 48, 64};

	dlc &= 0x0Fu;
	if (!fd) {
		return dlc > 8u ? 8u : dlc;
	}
	return fd_len[dlc];
}

static uint32_t le32(const uint8_t *p)
{
	return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}

void ol_mcp_parse_rx(const uint8_t *obj, ol_can_frame_t *f)
{
	uint32_t r0 = le32(obj), r1 = le32(obj + 4);
	uint32_t sid = r0 & 0x7FFu, eid = (r0 >> 11) & 0x3FFFFu;

	f->ext = (r1 >> 4) & 1u;
	f->id = f->ext ? ((sid << 18) | eid) : sid;
	f->dlc = (uint8_t)(r1 & 0x0Fu);
	f->rtr = (r1 >> 5) & 1u;
	f->brs = (r1 >> 6) & 1u;
	f->fd = (r1 >> 7) & 1u;
	f->esi = (r1 >> 8) & 1u;
	f->filhit = (uint8_t)((r1 >> 11) & 0x1Fu);
	f->len = f->rtr ? 0u : ol_mcp_dlc_to_len(f->dlc, f->fd);
	f->ts = le32(obj + 8);
	f->data = obj + 12;
}

#if defined(CONFIG_OL_LIGHT_TX)
/* ---- Owner-only dev TX build (see ol_mcp2518fd.h). Absent from every other build. ---- */

static bool tx_channel(uint8_t ch)
{
	return ch >= 1u && ch <= 3u; /* CH4 cannot transmit on the board, and is refused here too */
}

bool ol_mcp_tx_mode_allowed(uint8_t ch, uint8_t mode)
{
	return tx_channel(ch) && (mode_allowed(mode) || mode == OL_MCP_MODE_NORMAL_FD || mode == OL_MCP_MODE_NORMAL_20);
}

bool ol_mcp_tx_write_allowed(uint8_t ch, uint16_t addr, uint32_t v)
{
	if (!tx_channel(ch) || (addr & 3u) != 0u) {
		return false;
	}
	switch (addr) {
	case OL_MCP_C1CON:
		/* only written in Configuration mode; TXQEN and RTXAT allowed, the rest as listen-only */
		return ((v & OL_MCP_CON_REQOP_MASK) >> OL_MCP_CON_REQOP_SHIFT) == OL_MCP_MODE_CONFIG &&
		       (v & (OL_MCP_CON_STEF | OL_MCP_CON_ABAT | OL_MCP_CON_TXBWS_MASK)) == 0u &&
		       (v & OL_MCP_CON_SERR2LOM) != 0u;
	case OL_MCP_C1TXQCON:
		/* configuration only: no UINC / TXREQ / FRESET in a 32-bit write */
		return (v & (OL_MCP_FIFO_UINC | OL_MCP_FIFO_TXREQ | OL_MCP_FIFO_FRESET)) == 0u;
	default:
		return false;
	}
}

bool ol_mcp_tx_write8_allowed(uint8_t ch, uint16_t addr, uint8_t v)
{
	if (!tx_channel(ch)) {
		return false;
	}
	switch (addr) {
	case OL_MCP_C1CON + 3u:
		return (v & 0xF8u) == 0u && ol_mcp_tx_mode_allowed(ch, (uint8_t)(v & 0x07u));
	case OL_MCP_C1TXQCON + 1u:
		return v == OL_MCP_TXQ_B1_SEND || v == OL_MCP_TXQ_B1_FRESET;
	case OL_MCP_IOCON + 1u:
		/* LAT0 / LAT1 only; LAT0 = 0 drives S low (GPIO0 is already an output, PM0 = 1, no XSTBY) */
		return (v & 0xFCu) == 0u;
	default:
		return false;
	}
}

bool ol_mcp_tx_ram_allowed(uint8_t ch, uint16_t addr, size_t n)
{
	return tx_channel(ch) && n > 0u && (n & 3u) == 0u && (addr & 3u) == 0u && addr >= OL_MCP_TXQ_RAM_START &&
	       (size_t)addr + n - 1u <= OL_MCP_TXQ_RAM_END;
}

uint8_t ol_mcp_len_to_dlc(uint8_t len, bool fd)
{
	static const uint8_t fd_len[7] = {12, 16, 20, 24, 32, 48, 64};

	if (len <= 8u) {
		return len;
	}
	if (fd) {
		for (uint8_t i = 0; i < 7u; i++) {
			if (fd_len[i] == len) {
				return (uint8_t)(9u + i);
			}
		}
	}
	return 0xFFu;
}

size_t ol_mcp_build_tx(uint32_t id, bool ext, bool fd, bool brs, const uint8_t *data, uint8_t len,
		       uint8_t out[OL_MCP_TXQ_OBJ_SIZE])
{
	const uint8_t dlc = ol_mcp_len_to_dlc(len, fd);
	uint32_t t0, t1;
	size_t n, i;

	if (dlc == 0xFFu || (brs && !fd) || id > (ext ? 0x1FFFFFFFUL : 0x7FFUL)) {
		return 0;
	}
	t0 = ext ? (((id >> 18) & 0x7FFu) | ((id & 0x3FFFFu) << 11)) : (id & 0x7FFu);
	t1 = (uint32_t)dlc | (ext ? OL_MCP_T1_IDE : 0u) | (fd ? OL_MCP_T1_FDF : 0u) | (brs ? OL_MCP_T1_BRS : 0u);
	for (i = 0; i < 4u; i++) {
		out[i] = (uint8_t)(t0 >> (8u * i));
		out[4u + i] = (uint8_t)(t1 >> (8u * i));
	}
	n = 8u + (((size_t)len + 3u) & ~(size_t)3u);
	for (i = 8u; i < n; i++) {
		out[i] = (i - 8u) < len ? data[i - 8u] : 0u;
	}
	return n;
}
#endif /* CONFIG_OL_LIGHT_TX */
