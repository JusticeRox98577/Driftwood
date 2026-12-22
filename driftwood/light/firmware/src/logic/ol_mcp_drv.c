/* MCP2518FD listen-only driver over an abstract SPI bus. See ol_mcp_drv.h. */
#include "ol_mcp_drv.h"

static void ev(struct ol_mcp *m, int e, uint32_t a, uint32_t b)
{
	if (m->bus->event != NULL) {
		m->bus->event(m->bus->ctx, m->ch, e, a, b);
	}
}

static uint32_t get_le32(const uint8_t *p)
{
	return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}

static void put_le32(uint8_t *p, uint32_t v)
{
	p[0] = (uint8_t)v;
	p[1] = (uint8_t)(v >> 8);
	p[2] = (uint8_t)(v >> 16);
	p[3] = (uint8_t)(v >> 24);
}

static int rd(struct ol_mcp *m, uint16_t addr, uint8_t *buf, size_t n)
{
	uint8_t cmd[2];

	ol_mcp_cmd(OL_MCP_INS_READ, addr, cmd);
	return m->bus->xfer(m->bus->ctx, cmd, sizeof(cmd), buf, n);
}

/* OSCRDY set and every unimplemented OSC bit 0. */
static bool osc_ready(uint32_t osc)
{
	return (osc & OL_MCP_OSC_OSCRDY) != 0u && (osc & OL_MCP_OSC_UNIMPL) == 0u;
}

static int rd32(struct ol_mcp *m, uint16_t addr, uint32_t *v)
{
	uint8_t b[4];
	int rc = rd(m, addr, b, sizeof(b));

	*v = (rc == 0) ? get_le32(b) : 0u;
	return rc;
}

#if defined(CONFIG_OL_LIGHT_TX)
/* Dev TX build: the second guard, only while a transmit window is open (ol_mcp2518fd.h). */
#define TX_OK32(m, a, v) ((m)->tx && ol_mcp_tx_write_allowed((m)->ch, (a), (v)))
#define TX_OK8(m, a, v) ((m)->tx && ol_mcp_tx_write8_allowed((m)->ch, (a), (v)))
#define TX_MODE_OK(m, mode) ((m)->tx && ol_mcp_tx_mode_allowed((m)->ch, (mode)))
#else
#define TX_OK32(m, a, v) false
#define TX_OK8(m, a, v) false
#define TX_MODE_OK(m, mode) false
#endif

static int wr32(struct ol_mcp *m, uint16_t addr, uint32_t v)
{
	uint8_t b[6];

	if (!ol_mcp_write_allowed(addr, v) && !TX_OK32(m, addr, v)) {
		ev(m, OL_MCP_EV_REFUSED_WRITE, addr, v);
		m->fault = true;
		m->refused = true;
		return OL_MCP_EPERM;
	}
	ol_mcp_cmd(OL_MCP_INS_WRITE, addr, b);
	put_le32(b + 2, v);
	return m->bus->xfer(m->bus->ctx, b, sizeof(b), NULL, 0);
}

static int wr8(struct ol_mcp *m, uint16_t addr, uint8_t v)
{
	uint8_t b[3];

	if (!ol_mcp_write8_allowed(addr, v) && !TX_OK8(m, addr, v)) {
		ev(m, OL_MCP_EV_REFUSED_WRITE8, addr, v);
		m->fault = true;
		m->refused = true;
		return OL_MCP_EPERM;
	}
	ol_mcp_cmd(OL_MCP_INS_WRITE, addr, b);
	b[2] = v;
	return m->bus->xfer(m->bus->ctx, b, sizeof(b), NULL, 0);
}

static int request_mode(struct ol_mcp *m, uint8_t mode)
{
	uint8_t b = ol_mcp_reqop_byte(mode);
	uint32_t con = 0;
	int i, rc;

	if (b == 0xFFu && TX_MODE_OK(m, mode)) {
		b = mode; /* dev TX build, transmit window open: Normal CAN FD */
	}
	if (b == 0xFFu) {
		m->fault = true;
		m->refused = true;
		return OL_MCP_EPERM;
	}
	rc = wr8(m, OL_MCP_C1CON + 3u, b);
	if (rc != 0) {
		return rc;
	}
	for (i = 0; i < 40; i++) {
		rc = rd32(m, OL_MCP_C1CON, &con);
		if (rc != 0) {
			return rc;
		}
		if (!ol_mcp_opmod_is_safe(con) && !TX_MODE_OK(m, ol_mcp_opmod(con))) {
			ev(m, OL_MCP_EV_BAD_MODE, ol_mcp_opmod(con), 0);
			m->fault = true;
			return OL_MCP_EIO;
		}
		if (ol_mcp_opmod(con) == mode) {
			return 0;
		}
		m->bus->delay_us(m->bus->ctx, 500u);
	}
	return OL_MCP_ETIMEDOUT;
}

/* GPIO0 back to an input (the POR state): Rn07 alone holds S high. Best effort. */
static void release_sctl(struct ol_mcp *m)
{
	(void)wr8(m, OL_MCP_IOCON, OL_MCP_IOCON_B0_INPUTS);
}

/*
 * Drive CANn_SCTL (GPIO0) high, straight after reset (see IOCON in
 * ol_mcp2518fd.h). At no step can the pin be driven low: it stays an input
 * until the latch has been read back high, and byte 2 is never written
 * (errata: that clears the latches).
 */
static int drive_silent(struct ol_mcp *m)
{
	uint32_t io = 0;
	int rc;

	/* D7.5: stop the clock on CLKO (SOF instead); GPIO0/GPIO1 stay GPIO. */
	rc = wr8(m, OL_MCP_IOCON + 3u, OL_MCP_IOCON_B3);
	/* GPIO0 latch high while the pin is still an input (the latch is undefined after reset). */
	rc = rc ? rc : wr8(m, OL_MCP_IOCON + 1u, OL_MCP_IOCON_B1);
	rc = rc ? rc : rd32(m, OL_MCP_IOCON, &io);
	if (rc != 0) {
		return rc; /* GPIO0 is still an input: silent */
	}
	if (!ol_mcp_iocon_ready_to_drive(io)) {
		ev(m, OL_MCP_EV_SCTL_NOT_SILENT, io, 1u);
		m->fault = true;
		return OL_MCP_EIO; /* never made an output */
	}
	/* GPIO0 an output: high, from the latch read back above. */
	rc = wr8(m, OL_MCP_IOCON, OL_MCP_IOCON_B0_DRIVE);
	rc = rc ? rc : rd32(m, OL_MCP_IOCON, &io);
	if (rc != 0) {
		return rc;
	}
	if (!ol_mcp_iocon_drives_silent(io)) {
		ev(m, OL_MCP_EV_SCTL_NOT_SILENT, io, 2u);
		release_sctl(m);
		m->fault = true;
		return OL_MCP_EIO;
	}
	return 0;
}

static int check_sctl(struct ol_mcp *m)
{
	uint32_t io = 0;
	int rc;

#if defined(CONFIG_OL_LIGHT_TX)
	if (m->tx) {
		return 0; /* S is low on purpose inside a transmit window; ol_mcp_tx_end checks it */
	}
#endif
	rc = rd32(m, OL_MCP_IOCON, &io);

	if (rc != 0) {
		return rc;
	}
	if (!ol_mcp_iocon_drives_silent(io)) {
		/* Once more: a single disturbed SPI read must not take the CAN side down. */
		rc = rd32(m, OL_MCP_IOCON, &io);
		if (rc != 0) {
			return rc;
		}
	}
	if (!ol_mcp_iocon_drives_silent(io)) {
		ev(m, OL_MCP_EV_SCTL_NOT_SILENT, io, 3u);
		release_sctl(m);
		m->fault = true;
		return OL_MCP_EIO;
	}
	return 0;
}

int ol_mcp_start(struct ol_mcp *m, const ol_mcp_bt_t *nbt, const ol_mcp_bt_t *dbt, const ol_mcp_filter_t *flt,
		 size_t nflt)
{
	uint8_t reset[2] = {0, 0};
	uint32_t osc = 0, con = 0, fltcon[8] = {0};
	size_t i;
	int rc, tries;

	m->up = false;
	m->fault = false;
#if defined(CONFIG_OL_LIGHT_TX)
	m->tx = false;
#endif
	if (nflt > 32u) {
		nflt = 32u;
	}
	/* RESET: every SFR back to its POR value, so GPIO0 is an input and S is silent (Rn07). */
	ol_mcp_cmd(OL_MCP_INS_RESET, 0, reset);
	rc = m->bus->xfer(m->bus->ctx, reset, sizeof(reset), NULL, 0);
	if (rc != 0) {
		return rc;
	}
	for (tries = 0; tries < 30; tries++) {
		m->bus->delay_us(m->bus->ctx, 100u);
		rc = rd32(m, OL_MCP_OSC, &osc);
		if (rc == 0 && osc_ready(osc)) {
			break;
		}
	}
	if (rc != 0 || !osc_ready(osc)) {
		/* Missing, dead or unsoldered controller (MISO has no pull: it can read all ones). Only this
		 * channel is lost; no fault, and GPIO0 was never touched, so S stays silent (Rn07). */
		ev(m, OL_MCP_EV_OSC_NOT_READY, osc, 0);
		return OL_MCP_ENODEV;
	}
	/* CANn_SCTL driven silent (and CLKO stopped) before anything else is configured. */
	rc = drive_silent(m);
	rc = rc ? rc : rd32(m, OL_MCP_C1CON, &con);
	if (rc != 0) {
		ev(m, OL_MCP_EV_START_FAILED, (uint32_t)rc, 0);
		return rc;
	}
	if (ol_mcp_opmod(con) != OL_MCP_MODE_CONFIG) {
		ev(m, OL_MCP_EV_NOT_CONFIG_AFTER_RESET, con, 0);
		return OL_MCP_EIO;
	}
	rc = wr32(m, OL_MCP_C1CON, OL_MCP_C1CON_CFG);
	rc = rc ? rc : wr32(m, OL_MCP_C1NBTCFG, ol_mcp_btcfg_value(nbt));
	rc = rc ? rc : wr32(m, OL_MCP_C1DBTCFG, ol_mcp_btcfg_value(dbt));
	rc = rc ? rc : wr32(m, OL_MCP_C1TDC, ol_mcp_tdc_value(dbt));
	rc = rc ? rc : wr32(m, OL_MCP_C1TSCON, OL_MCP_TSCON_1US_40MHZ);
	rc = rc ? rc : wr32(m, OL_MCP_FIFOCON(OL_MCP_RX_FIFO), OL_MCP_FIFO1_CFG);
	for (i = 0; rc == 0 && i < 8u; i++) {
		rc = wr32(m, (uint16_t)OL_MCP_FLTCON(i), 0); /* filters must be disabled while changed */
	}
	for (i = 0; rc == 0 && i < nflt; i++) {
		uint32_t fo, mk;

		ol_mcp_filter_encode(&flt[i], &fo, &mk);
		rc = wr32(m, (uint16_t)OL_MCP_FLTOBJ(i), fo);
		rc = rc ? rc : wr32(m, (uint16_t)OL_MCP_MASK(i), mk);
		fltcon[i / 4u] |= (uint32_t)ol_mcp_fltcon_byte(true) << (8u * (i % 4u));
	}
	for (i = 0; rc == 0 && i < 8u; i++) {
		if (fltcon[i] != 0u) {
			rc = wr32(m, (uint16_t)OL_MCP_FLTCON(i), fltcon[i]);
		}
	}
	rc = rc ? rc : wr32(m, OL_MCP_C1BDIAG0, 0);
	rc = rc ? rc : wr32(m, OL_MCP_C1BDIAG1, 0);
	rc = rc ? rc : wr32(m, OL_MCP_C1INT, OL_MCP_INT_ENABLES);
	rc = rc ? rc : request_mode(m, OL_MCP_RUN_MODE);
	if (rc != 0) {
		ev(m, OL_MCP_EV_START_FAILED, (uint32_t)rc, 0);
		return rc;
	}
	m->up = true;
	ev(m, OL_MCP_EV_LISTENING, 0, 0);
	return 0;
}

void ol_mcp_stop(struct ol_mcp *m)
{
	if (m->up) {
		(void)request_mode(m, OL_MCP_MODE_CONFIG);
	}
	m->up = false;
}

static bool mode_ok(const struct ol_mcp *m, uint32_t con)
{
#if defined(CONFIG_OL_LIGHT_TX)
	if (m->tx && ol_mcp_opmod(con) == OL_MCP_MODE_NORMAL_FD) {
		return true;
	}
#else
	(void)m;
#endif
	return ol_mcp_opmod(con) == OL_MCP_RUN_MODE;
}

static int check_mode(struct ol_mcp *m)
{
	uint32_t con = 0;
	int rc = rd32(m, OL_MCP_C1CON, &con);

	if (rc == 0 && !mode_ok(m, con)) {
		rc = rd32(m, OL_MCP_C1CON, &con); /* once more: see check_sctl */
	}
	if (rc != 0) {
		return rc;
	}
	if (!mode_ok(m, con)) {
		ev(m, OL_MCP_EV_LEFT_LISTEN_ONLY, ol_mcp_opmod(con), 0);
		m->fault = true;
		return OL_MCP_EIO;
	}
	return 0;
}

int ol_mcp_service(struct ol_mcp *m, bool want_data, ol_mcp_frame_cb cb, void *ctx, uint32_t *bus_errors)
{
	uint8_t obj[OL_MCP_RX_OBJ_SIZE];
	uint32_t ints = 0, sta = 0, ua = 0, clear;
	ol_can_frame_t f;
	int n = 0, rc, guard;

	if (!m->up) {
		return 0;
	}
	rc = rd32(m, OL_MCP_C1INT, &ints);
	if (rc != 0) {
		return rc;
	}
	if ((ints & OL_MCP_INT_MODIF) != 0u && check_mode(m) != 0) {
		return OL_MCP_EIO;
	}
	for (guard = 0; guard < (int)(2u * OL_MCP_RX_DEPTH); guard++) {
		rc = rd32(m, OL_MCP_FIFOSTA(OL_MCP_RX_FIFO), &sta);
		if (rc != 0) {
			return rc;
		}
		if ((sta & OL_MCP_FIFOSTA_RXOVIF) != 0u) {
			m->rx_lost++; /* frames lost: the host fell behind; the bus itself is fine */
			(void)wr32(m, OL_MCP_FIFOSTA(OL_MCP_RX_FIFO), sta & ~OL_MCP_FIFOSTA_RXOVIF);
		}
		if ((sta & OL_MCP_FIFOSTA_TFNRFNIF) == 0u) {
			break;
		}
		rc = rd32(m, OL_MCP_FIFOUA(OL_MCP_RX_FIFO), &ua);
		rc = rc ? rc : rd(m, (uint16_t)(OL_MCP_RAM_START + (ua & 0x7FFu)), obj, 12);
		if (rc != 0) {
			return rc;
		}
		ol_mcp_parse_rx(obj, &f);
		if (want_data && f.len > 0u) {
			/* RAM reads are whole words (DS20006027A 4.2): round up; obj has room for 64 bytes. */
			rc = rd(m, (uint16_t)(OL_MCP_RAM_START + (ua & 0x7FFu) + 12u), obj + 12, (f.len + 3u) & ~(size_t)3u);
			if (rc != 0) {
				return rc;
			}
		}
		f.data = obj + 12;
		/* Release the slot: UINC is the only bit set in this byte write. */
		rc = wr8(m, (uint16_t)(OL_MCP_FIFOCON(OL_MCP_RX_FIFO) + 1u), 0x01u);
		if (rc != 0) {
			return rc;
		}
		if (cb != NULL) {
			cb(ctx, m->ch, &f);
		}
		n++;
	}
	/* Bus error flags: count them and clear (writing 0 clears; enables stay set). */
	clear = ints & (OL_MCP_INT_IVMIF | OL_MCP_INT_CERRIF | OL_MCP_INT_SERRIF | OL_MCP_INT_MODIF);
	if (clear != 0u) {
		*bus_errors += ((ints & OL_MCP_INT_IVMIF) ? 1u : 0u) + ((ints & OL_MCP_INT_CERRIF) ? 1u : 0u) +
			       ((ints & OL_MCP_INT_SERRIF) ? 1u : 0u);
		rc = wr32(m, OL_MCP_C1INT, OL_MCP_INT_ENABLES | ((ints & OL_MCP_INT_FLAGS_MASK) & ~clear));
		if (rc != 0) {
			return rc;
		}
	}
	return m->fault ? OL_MCP_EIO : n;
}

int ol_mcp_poll_diag(struct ol_mcp *m, uint32_t *bus_errors, uint32_t *ok_frames)
{
	uint32_t d0 = 0, d1 = 0;
	int rc;

	if (!m->up) {
		return 0;
	}
	rc = check_mode(m);
	rc = rc ? rc : check_sctl(m);
	rc = rc ? rc : rd32(m, OL_MCP_C1BDIAG0, &d0);
	rc = rc ? rc : rd32(m, OL_MCP_C1BDIAG1, &d1);
	if (rc != 0) {
		return rc;
	}
	/* Nominal and data receive error counters (bits 0-7, 16-23). */
	*bus_errors += (d0 & 0xFFu) + ((d0 >> 16) & 0xFFu);
	*ok_frames += OL_MCP_BDIAG1_EFMSGCNT(d1);
	rc = wr32(m, OL_MCP_C1BDIAG0, 0);
	return rc ? rc : wr32(m, OL_MCP_C1BDIAG1, 0);
}

#if defined(CONFIG_OL_LIGHT_TX)
/* ---- Owner-only dev TX build (ol_mcp_drv.h). Absent from every other build. ---- */

static int wr_ram(struct ol_mcp *m, uint16_t addr, const uint8_t *d, size_t n)
{
	uint8_t b[2 + OL_MCP_TXQ_OBJ_SIZE];

	if (!m->tx || n > OL_MCP_TXQ_OBJ_SIZE || !ol_mcp_tx_ram_allowed(m->ch, addr, n)) {
		ev(m, OL_MCP_EV_REFUSED_WRITE, addr, (uint32_t)n);
		m->fault = true;
		m->refused = true;
		return OL_MCP_EPERM;
	}
	ol_mcp_cmd(OL_MCP_INS_WRITE, addr, b);
	for (size_t i = 0; i < n; i++) {
		b[2 + i] = d[i];
	}
	return m->bus->xfer(m->bus->ctx, b, 2u + n, NULL, 0);
}

/* CiTREC into the run's statistics. Returns OL_MCP_EBUSOFF / OL_MCP_ETEC / 0, or a bus error. */
static int tx_check(struct ol_mcp *m, ol_mcp_txstat_t *st)
{
	uint32_t trec = 0;
	uint8_t tec, rec;
	int rc = rd32(m, OL_MCP_C1TREC, &trec);

	if (rc != 0) {
		return rc;
	}
	tec = (uint8_t)OL_MCP_TREC_TEC(trec);
	rec = (uint8_t)OL_MCP_TREC_REC(trec);
	if (tec > st->tec_max) {
		st->tec_max = tec;
	}
	if (rec > st->rec_max) {
		st->rec_max = rec;
	}
	if ((trec & (OL_MCP_TREC_TXBP | OL_MCP_TREC_RXBP)) != 0u) {
		st->passive = true;
	}
	if ((trec & OL_MCP_TREC_TXBO) != 0u) {
		st->busoff = true;
		ev(m, OL_MCP_EV_TX_ABORT, (uint32_t)OL_MCP_EBUSOFF, trec);
		return OL_MCP_EBUSOFF;
	}
	if (tec >= OL_MCP_TX_TEC_LIMIT || (trec & OL_MCP_TREC_TXWARN) != 0u) {
		ev(m, OL_MCP_EV_TX_ABORT, (uint32_t)OL_MCP_ETEC, trec);
		return OL_MCP_ETEC;
	}
	return 0;
}

int ol_mcp_tx_begin(struct ol_mcp *m, ol_mcp_txstat_t *st)
{
	int rc;

	if (!m->up || m->fault || m->tx || m->ch < 1u || m->ch > 3u) {
		return OL_MCP_EPERM; /* not a fault: nothing was written */
	}
	m->tx = true;
	rc = request_mode(m, OL_MCP_MODE_CONFIG);
	rc = rc ? rc : wr32(m, OL_MCP_C1CON, OL_MCP_C1CON_TX);
	rc = rc ? rc : wr32(m, OL_MCP_C1TXQCON, OL_MCP_TXQ_CFG);
	rc = rc ? rc : request_mode(m, OL_MCP_MODE_NORMAL_FD);
	rc = rc ? rc : tx_check(m, st);
	/* S low last: the controller is in Normal mode with an empty TXQ. */
	rc = rc ? rc : wr8(m, OL_MCP_IOCON + 1u, 0x00u);
	if (rc != 0) {
		int rc2 = ol_mcp_tx_end(m, st);

		return rc2 ? rc2 : rc;
	}
	m->bus->delay_us(m->bus->ctx, 10u); /* transceiver leaves silent mode */
	ev(m, OL_MCP_EV_TX_OPEN, OL_MCP_MODE_NORMAL_FD, 0);
	return 0;
}

int ol_mcp_tx_frame(struct ol_mcp *m, const ol_mcp_txf_t *f, uint32_t timeout_ms, ol_mcp_txstat_t *st)
{
	uint8_t obj[OL_MCP_TXQ_OBJ_SIZE];
	uint32_t ua = 0, sta = 0;
	size_t n;
	int rc;

	if (!m->tx || m->fault) {
		return OL_MCP_EPERM;
	}
	n = ol_mcp_build_tx(f->id, (f->flags & OL_MCP_TXF_EXT) != 0u, (f->flags & OL_MCP_TXF_FD) != 0u,
			    (f->flags & OL_MCP_TXF_BRS) != 0u, f->data, f->len, obj);
	if (n == 0u) {
		return OL_MCP_EPERM;
	}
	rc = tx_check(m, st);
	rc = rc ? rc : rd32(m, OL_MCP_C1TXQSTA, &sta);
	if (rc != 0) {
		return rc;
	}
	if ((sta & OL_MCP_TXQSTA_TXQNIF) == 0u) {
		return OL_MCP_ETXTIMEOUT; /* the queue should be empty here: something is stuck */
	}
	rc = rd32(m, OL_MCP_C1TXQUA, &ua);
	rc = rc ? rc : wr_ram(m, (uint16_t)(OL_MCP_RAM_START + (ua & 0x7FFu)), obj, n);
	rc = rc ? rc : wr8(m, OL_MCP_C1TXQCON + 1u, OL_MCP_TXQ_B1_SEND);
	if (rc != 0) {
		return rc;
	}
	/* Wait until the TXQ is empty again (the frame went out), 0.5 ms steps. */
	for (uint32_t i = 0; i < 2u * timeout_ms + 1u; i++) {
		rc = rd32(m, OL_MCP_C1TXQSTA, &sta);
		if (rc != 0) {
			return rc;
		}
		if ((sta & (OL_MCP_TXQSTA_TXATIF | OL_MCP_TXQSTA_TXABT)) != 0u) {
			/* three attempts without success (no ACK, or errors): stop */
			rc = tx_check(m, st);
			ev(m, OL_MCP_EV_TX_ABORT, (uint32_t)OL_MCP_ETXTIMEOUT, sta);
			return rc ? rc : OL_MCP_ETXTIMEOUT;
		}
		if ((sta & OL_MCP_TXQSTA_TXQEIF) != 0u) {
			st->sent++;
			return 0;
		}
		m->bus->delay_us(m->bus->ctx, 500u);
	}
	rc = tx_check(m, st);
	ev(m, OL_MCP_EV_TX_ABORT, (uint32_t)OL_MCP_ETXTIMEOUT, sta);
	return rc ? rc : OL_MCP_ETXTIMEOUT;
}

int ol_mcp_tx_end(struct ol_mcp *m, ol_mcp_txstat_t *st)
{
	int rc, rc2;

	if (!m->tx) {
		return 0;
	}
	/* S high first (the base guard allows this write), then Configuration mode: pending frames aborted. */
	rc = wr8(m, OL_MCP_IOCON + 1u, OL_MCP_IOCON_B1);
	(void)tx_check(m, st);
	rc2 = request_mode(m, OL_MCP_MODE_CONFIG);
	rc = rc ? rc : rc2;
	m->tx = false; /* from here only the listen-only rules apply */
	rc = rc ? rc : wr32(m, OL_MCP_C1CON, OL_MCP_C1CON_CFG);
	rc = rc ? rc : request_mode(m, OL_MCP_RUN_MODE);
	rc = rc ? rc : check_sctl(m);
	rc = rc ? rc : check_mode(m);
	if (rc != 0) {
		/* Could not prove the channel is silent and listening again: S to Rn07, and a fault, so the
		 * caller powers the whole CAN domain off. */
		release_sctl(m);
		m->fault = true;
		m->up = false;
		return rc < 0 ? rc : OL_MCP_EIO;
	}
	ev(m, OL_MCP_EV_TX_CLOSED, st->sent, st->tec_max);
	return 0;
}
#endif /* CONFIG_OL_LIGHT_TX */
