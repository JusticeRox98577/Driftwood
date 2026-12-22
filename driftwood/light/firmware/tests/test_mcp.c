/*
 * MCP2518FD driver (src/logic/ol_mcp_drv.c) against a fake controller.
 *
 * The fake models what matters for the transceiver silent pin (CANn_SCTL =
 * the controller's INT0/GPIO0/XSTBY pin 9, GPIO map rev C):
 *   - RESET / power-on: every SFR back to its POR value (IOCON PM0 = 1,
 *     TRIS0 = 1, XSTBYEN = 0; the latches take a chosen "unknown" value);
 *   - an SPI write commits byte by byte in address order (DS20006027A 4.1.3),
 *     and the pin is evaluated after every byte, so a write that would make
 *     the pin an output before its latch is high is caught;
 *   - errata DS80000789 item 5: any write to IOCON byte 2 clears LAT0/LAT1;
 *   - S (CH1-CH3) = low only while pin 9 is driven low; otherwise Rn07 holds it
 *     high. CH4's pin 9 is open.
 * Fault injection: oscillator never ready, lost byte writes, bus errors at any
 * transaction, pin 9 shorted low, mode requests ignored or answered with a
 * forbidden mode, a brown-out reset while listening.
 */
#include "ol_mcp_drv.h"
#include "ol_test.h"

#define FK_LOG_MAX 512
#define FK_IOCON 0xE04u

typedef struct {
	uint8_t op; /* OL_MCP_INS_* */
	uint16_t addr;
	uint8_t n;    /* data bytes */
	uint8_t d[4]; /* first data bytes of a write */
} fk_tr_t;

typedef struct {
	uint8_t mem[0x1000];
	/* configuration */
	bool sctl_wired;         /* CH1-CH3: pin 9 -> Rn08 -> S, Rn07 pull-up. CH4: open. */
	uint8_t lat_after_reset; /* IOCON byte 1 after reset (the latches are 'x' in the datasheet) */
	int osc_ready_after;     /* OSC reads before OSCRDY is set; -1 = never */
	bool mode_stuck;         /* REQOP is ignored */
	bool glitch_mode;        /* the next CiCON read returns all ones once */
	uint16_t glitch_read;    /* the next read starting at this address returns all ones once (0 = none) */
	uint8_t listen_gives;    /* != 0: a Listen Only request ends in this OPMOD */
	uint8_t opmod_after_reset;
	bool pin_forced_low;     /* pin 9 / S shorted low outside the controller */
	uint16_t drop_write;     /* writes to this byte address are lost (0 = none) */
	int fail_at;             /* this transaction fails with a bus error (-1 = none) */
	bool miso_ones;          /* no controller driving SDO: every read returns 0xFF */
	/* state */
	int osc_reads;
	int ntr;
	int rx_count; /* frames waiting in FIFO 1 */
	/* observations */
	int low_events;     /* byte commits after which the controller drove pin 9 low */
	int xstby_events;   /* byte commits after which XSTBYEN was set */
	int iocon_b2_writes;
	int forbidden_writes; /* message RAM, TXREQ, TXQCON, TEFCON */
	int ram_reads, ram_odd_reads; /* message-RAM reads; those not a multiple of 4 bytes */
	int nlog;
	fk_tr_t log[FK_LOG_MAX];
	int ev_count[16];
	uint32_t sctl_ev_a, sctl_ev_b; /* the last OL_MCP_EV_SCTL_NOT_SILENT */
	/* dev TX build tests (CONFIG_OL_LIGHT_TX): how a TXREQ is answered, and what reached the bus */
	int tx_answer;          /* 0 sent (ACKed), 1 attempts used up (no ACK), 2 never leaves */
	int tx_on_bus;          /* frames that went out with S low in a Normal mode */
	int tx_silent;          /* TXREQs with S high or not in a Normal mode (would not reach the bus) */
	int low_outside_normal; /* byte commits with pin 9 low while not in a Normal mode */
	int ram_writes_outside_txq;
	uint8_t last_obj[72];   /* the last transmit object */
} fake_t;

static fake_t fk;

static uint32_t rd_le32(const uint8_t *p)
{
	return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}

static void wr_le32(uint8_t *p, uint32_t v)
{
	p[0] = (uint8_t)v;
	p[1] = (uint8_t)(v >> 8);
	p[2] = (uint8_t)(v >> 16);
	p[3] = (uint8_t)(v >> 24);
}

/* Level the controller drives on pin 9: 1 high, 0 low, -1 not driven (input). */
static int fk_drive(const fake_t *f)
{
	uint8_t b0 = f->mem[FK_IOCON], b1 = f->mem[FK_IOCON + 1u], b3 = f->mem[FK_IOCON + 3u];

	if ((b3 & 0x01u) == 0u) {
		return 1; /* INT0 (active low, TXIF never set here) */
	}
	if ((b0 & 0x40u) != 0u) {
		return 0; /* XSTBY: low while the controller is awake */
	}
	if ((b0 & 0x01u) == 0u) {
		return (b1 & 0x01u) ? 1 : 0;
	}
	return -1;
}

/* The transceiver's S level on a wired channel: 1 = silent. */
static int fk_s(const fake_t *f)
{
	return (f->pin_forced_low || fk_drive(f) == 0) ? 0 : 1;
}

/* IOCON GPIO0 status bit: the pin level. An open, undriven pin reads low. */
static bool fk_pin_high(const fake_t *f)
{
	int d = fk_drive(f);

	if (f->pin_forced_low) {
		return false;
	}
	return d >= 0 ? d == 1 : f->sctl_wired;
}

static void fk_set_opmod(fake_t *f, uint8_t mode)
{
	f->mem[2] = (uint8_t)((f->mem[2] & 0x1Fu) | (uint8_t)((mode & 7u) << 5));
}

static void fk_reset(fake_t *f)
{
	memset(f->mem, 0, 0x400);           /* SFRs (message RAM is kept) */
	memset(f->mem + 0xE00, 0, 0x200);
	wr_le32(f->mem + OL_MCP_C1CON, 0x04980760UL);
	fk_set_opmod(f, f->opmod_after_reset);
	wr_le32(f->mem + FK_IOCON, 0x03000003UL); /* PM1 PM0 TRIS1 TRIS0 */
	f->mem[FK_IOCON + 1u] = f->lat_after_reset;
	f->osc_reads = 0;
	f->rx_count = 0;
}

static void fk_init(bool wired, uint8_t lat)
{
	memset(&fk, 0, sizeof(fk));
	fk.sctl_wired = wired;
	fk.lat_after_reset = lat;
	fk.osc_ready_after = 2;
	fk.opmod_after_reset = OL_MCP_MODE_CONFIG;
	fk.fail_at = -1;
	fk_reset(&fk); /* power-on */
}

static uint8_t fk_opmod(const fake_t *f)
{
	return (uint8_t)((f->mem[2] >> 5) & 7u);
}

static bool fk_normal(const fake_t *f)
{
	return fk_opmod(f) == 0u || fk_opmod(f) == 6u;
}

/* The TXQ was asked to send the object at RAM_START + TXQUA. */
static void fk_txreq(fake_t *f)
{
	const uint16_t at = (uint16_t)(OL_MCP_RAM_START + (rd_le32(f->mem + 0x058u) & 0x7FFu));

	memcpy(f->last_obj, f->mem + at, sizeof(f->last_obj));
	f->mem[0x054] = (uint8_t)(f->mem[0x054] & ~0x05u); /* not empty */
	if (fk_s(f) != 0 || !fk_normal(f)) {
		f->tx_silent++;
		return; /* nothing reaches the bus: it never goes */
	}
	if (f->tx_answer == 0) {
		f->tx_on_bus++;
		f->mem[0x054] |= 0x05u; /* empty again, not full */
	} else if (f->tx_answer == 1) {
		f->mem[0x054] |= 0x10u; /* TXATIF */
	}
}

static bool forbidden(uint16_t a)
{
	return (a >= OL_MCP_RAM_START && a <= OL_MCP_RAM_END) || (a >= OL_MCP_C1TXREQ && a < OL_MCP_C1TXREQ + 4u) ||
	       (a >= OL_MCP_C1TEFCON && a < OL_MCP_C1TEFCON + 4u) || (a >= OL_MCP_C1TXQCON && a < OL_MCP_C1TXQCON + 4u);
}

static void fk_write_byte(fake_t *f, uint16_t a, uint8_t v)
{
	if (forbidden(a)) {
		f->forbidden_writes++;
	}
	if (a >= OL_MCP_RAM_START && a <= OL_MCP_RAM_END && a >= OL_MCP_RAM_START + 4u * 72u) {
		f->ram_writes_outside_txq++;
	}
	if (a == FK_IOCON + 2u) {
		f->iocon_b2_writes++;
		f->mem[FK_IOCON + 1u] = 0; /* errata item 5: LAT0/LAT1 cleared */
		return;
	}
	if (f->drop_write != 0u && a == f->drop_write) {
		return;
	}
	switch (a) {
	case FK_IOCON:
		f->mem[a] = (uint8_t)(v & 0x43u);
		break;
	case FK_IOCON + 1u:
		f->mem[a] = (uint8_t)(v & 0x03u);
		break;
	case FK_IOCON + 3u:
		f->mem[a] = (uint8_t)(v & 0x73u);
		break;
	case OL_MCP_C1CON + 2u: /* OPMOD (bits 5-7 of this byte) is read-only */
		f->mem[a] = (uint8_t)((v & 0x1Fu) | (f->mem[a] & 0xE0u));
		break;
	case OL_MCP_C1CON + 3u:
		f->mem[a] = v;
		if (!f->mode_stuck) {
			uint8_t req = (uint8_t)(v & 7u);

			fk_set_opmod(f, (req == OL_MCP_MODE_LISTEN_ONLY && f->listen_gives != 0u) ? f->listen_gives : req);
			if (req == OL_MCP_MODE_CONFIG) {
				f->mem[0x054] = 0x05u; /* Configuration mode resets the TXQ: empty, not full */
			}
		}
		break;
	case OL_MCP_C1TXQCON + 1u:
		f->mem[a] = (uint8_t)(v & 0x03u);
		if ((v & 0x02u) != 0u) {
			fk_txreq(f);
		}
		break;
	case OL_MCP_FIFOCON(OL_MCP_RX_FIFO) + 1u: /* UINC */
		if ((v & 0x01u) != 0u && f->rx_count > 0) {
			f->rx_count--;
		}
		break;
	default:
		f->mem[a] = v;
		break;
	}
}

static uint8_t fk_read_byte(const fake_t *f, uint16_t a)
{
	if (a == OL_MCP_OSC + 1u) {
		bool rdy = f->osc_ready_after >= 0 && f->osc_reads > f->osc_ready_after;

		return (uint8_t)((f->mem[a] & ~0x04u) | (rdy ? 0x04u : 0u)); /* OSCRDY = bit 10 */
	}
	if (a == FK_IOCON + 2u) {
		return (uint8_t)(fk_pin_high(f) ? 0x01u : 0x00u); /* GPIO0; GPIO1 open, reads 0 */
	}
	if (a == OL_MCP_FIFOSTA(OL_MCP_RX_FIFO)) {
		return (uint8_t)((f->mem[a] & ~0x01u) | (f->rx_count > 0 ? 0x01u : 0u)); /* TFNRFNIF */
	}
	return f->mem[a];
}

static void fk_log(fake_t *f, uint8_t op, uint16_t a, const uint8_t *d, size_t n)
{
	fk_tr_t *t;
	size_t i;

	if (f->nlog >= FK_LOG_MAX) {
		return;
	}
	t = &f->log[f->nlog++];
	t->op = op;
	t->addr = a;
	t->n = (uint8_t)n;
	for (i = 0; i < n && i < sizeof(t->d); i++) {
		t->d[i] = d != NULL ? d[i] : 0u;
	}
}

static int fk_xfer(void *ctx, const uint8_t *tx, size_t ntx, uint8_t *rx, size_t nrx)
{
	fake_t *f = ctx;
	uint8_t op = (uint8_t)(tx[0] >> 4);
	uint16_t a = (uint16_t)(((tx[0] & 0x0Fu) << 8) | tx[1]);
	size_t i;

	if (f->ntr++ == f->fail_at) {
		return -5; /* bus error: nothing reached the controller */
	}
	if (op == OL_MCP_INS_RESET) {
		CHECK(ntx == 2u && nrx == 0u && a == 0u);
		fk_log(f, op, a, NULL, 0);
		fk_reset(f);
	} else if (op == OL_MCP_INS_WRITE) {
		CHECK(nrx == 0u && ntx > 2u);
		fk_log(f, op, a, tx + 2, ntx - 2u);
		for (i = 0; i + 2u < ntx; i++) {
			fk_write_byte(f, (uint16_t)(a + i), tx[2 + i]);
			if (fk_drive(f) == 0) {
				f->low_events++;
				if (!fk_normal(f)) {
					f->low_outside_normal++;
				}
			}
			if ((f->mem[FK_IOCON] & 0x40u) != 0u) {
				f->xstby_events++;
			}
		}
	} else if (op == OL_MCP_INS_READ) {
		CHECK(ntx == 2u);
		fk_log(f, op, a, NULL, nrx);
		if (a >= OL_MCP_RAM_START && a <= OL_MCP_RAM_END) {
			f->ram_reads++;
			if ((nrx % 4u) != 0u) {
				f->ram_odd_reads++; /* DS20006027A 4.2: the partial word is unreliable */
			}
		}
		for (i = 0; i < nrx; i++) {
			rx[i] = (f->miso_ones || (f->glitch_read != 0u && a == f->glitch_read))
					? 0xFFu
					: fk_read_byte(f, (uint16_t)(a + i));
		}
		if (f->glitch_read != 0u && a == f->glitch_read) {
			f->glitch_read = 0;
		}
		if (f->glitch_mode && a == OL_MCP_C1CON) {
			memset(rx, 0xFF, nrx);
			f->glitch_mode = false;
		}
		if (a == OL_MCP_OSC) {
			f->osc_reads++;
		}
	} else {
		CHECK(0); /* no other instruction is ever sent */
	}
	return 0;
}

static void fk_delay(void *ctx, uint32_t us)
{
	(void)ctx;
	(void)us;
}

static void fk_event(void *ctx, uint8_t ch, int e, uint32_t a, uint32_t b)
{
	fake_t *f = ctx;

	(void)ch;
	if (e >= 0 && e < 16) {
		f->ev_count[e]++;
	}
	if (e == OL_MCP_EV_SCTL_NOT_SILENT) {
		f->sctl_ev_a = a;
		f->sctl_ev_b = b;
	}
}

static const ol_mcp_bus_t fk_bus = {fk_xfer, fk_delay, fk_event, &fk};

static uint32_t fk_iocon(void)
{
	uint8_t b[4];
	int i;

	for (i = 0; i < 4; i++) {
		b[i] = fk_read_byte(&fk, (uint16_t)(FK_IOCON + (unsigned)i));
	}
	return rd_le32(b);
}

/* Index of the first logged write that touches [lo, hi] at or after from, else -1. */
static int find_write(int from, uint16_t lo, uint16_t hi)
{
	int i;

	for (i = from; i < fk.nlog; i++) {
		const fk_tr_t *t = &fk.log[i];

		if (t->op == OL_MCP_INS_WRITE && t->addr <= hi && t->addr + t->n - 1u >= lo) {
			return i;
		}
	}
	return -1;
}

static int find_read(int from, uint16_t addr)
{
	int i;

	for (i = from; i < fk.nlog; i++) {
		if (fk.log[i].op == OL_MCP_INS_READ && fk.log[i].addr == addr) {
			return i;
		}
	}
	return -1;
}

static int count_writes(int from, uint16_t lo, uint16_t hi)
{
	int n = 0, i = from;

	while ((i = find_write(i, lo, hi)) >= 0) {
		n++;
		i++;
	}
	return n;
}

static ol_mcp_bt_t nbt, dbt;
static const ol_mcp_filter_t accept_all = {0, 0, false, true};

static int start(struct ol_mcp *m)
{
	memset(m, 0, sizeof(*m));
	m->bus = &fk_bus;
	m->ch = 1;
	return ol_mcp_start(m, &nbt, &dbt, &accept_all, 1);
}

/* ---- the write guard and the values ---- */
static void test_iocon_rules(void)
{
	static const uint32_t v32[] = {0, 0x03000003UL, 0x23000003UL, OL_MCP_IOCON_SILENT,
				       OL_MCP_IOCON_SILENT | OL_MCP_IOCON_GPIO0, 0xFFFFFFFFUL};
	uint8_t cmd[2];
	unsigned v;
	size_t i;

	CHECK_EQ(OL_MCP_IOCON, 0xE04);
	CHECK_EQ(OL_MCP_IOCON_B3, 0x23);       /* SOF | PM1 | PM0 */
	CHECK_EQ(OL_MCP_IOCON_B1, 0x01);       /* LAT0 */
	CHECK_EQ(OL_MCP_IOCON_B0_DRIVE, 0x02); /* TRIS1: GPIO0 output, GPIO1 input, XSTBYEN 0 */
	CHECK_EQ(OL_MCP_IOCON_B0_INPUTS, 0x03);
	CHECK_EQ(OL_MCP_IOCON_SILENT, 0x23000102UL);
	CHECK_EQ(OL_MCP_IOCON_PM0, 1UL << 24);
	CHECK_EQ(OL_MCP_IOCON_GPIO0, 1UL << 16);
	CHECK_EQ(OL_MCP_IOCON_LAT0, 1UL << 8);
	CHECK_EQ(OL_MCP_IOCON_XSTBYEN, 1UL << 6);
	CHECK_EQ(OL_MCP_IOCON_TRIS0, 1UL << 0);
	ol_mcp_cmd(OL_MCP_INS_WRITE, OL_MCP_IOCON + 3u, cmd);
	CHECK(cmd[0] == 0x2E && cmd[1] == 0x07);
	ol_mcp_cmd(OL_MCP_INS_WRITE, OL_MCP_IOCON + 1u, cmd);
	CHECK(cmd[0] == 0x2E && cmd[1] == 0x05);
	ol_mcp_cmd(OL_MCP_INS_WRITE, OL_MCP_IOCON, cmd);
	CHECK(cmd[0] == 0x2E && cmd[1] == 0x04);

	/* 32-bit IOCON writes always include byte 2 (errata: clears the latches): refused. */
	for (i = 0; i < OL_ARRAY_LEN(v32); i++) {
		CHECK(!ol_mcp_write_allowed(OL_MCP_IOCON, v32[i]));
	}
	for (v = 0; v < 256u; v++) {
		uint8_t b = (uint8_t)v;

		CHECK_EQ(ol_mcp_write8_allowed(OL_MCP_IOCON, b), (b & 0xFCu) == 0u);                         /* no XSTBY */
		CHECK_EQ(ol_mcp_write8_allowed(OL_MCP_IOCON + 1u, b), (b & 0xFCu) == 0u && (b & 1u) != 0u);  /* LAT0 high */
		CHECK(!ol_mcp_write8_allowed(OL_MCP_IOCON + 2u, b));                                         /* status byte */
		CHECK_EQ(ol_mcp_write8_allowed(OL_MCP_IOCON + 3u, b), (b & 0x8Cu) == 0u && (b & 1u) != 0u);  /* PM0 GPIO */
	}
	CHECK(!ol_mcp_write8_allowed(OL_MCP_IOCON, 0x40u | 0x02u)); /* XSTBYEN */
	CHECK(!ol_mcp_write8_allowed(OL_MCP_IOCON + 1u, 0x00u));    /* LAT0 low */
	CHECK(!ol_mcp_write8_allowed(OL_MCP_IOCON + 3u, 0x22u));    /* PM0 = 0: INT0 output */

	/* Read-back checks */
	CHECK(ol_mcp_iocon_ready_to_drive(0x03000103UL | (1UL << 29)));
	CHECK(!ol_mcp_iocon_ready_to_drive(0x03000003UL));                             /* latch low (or unknown) */
	CHECK(!ol_mcp_iocon_ready_to_drive(0x03000143UL));                             /* XSTBYEN */
	CHECK(!ol_mcp_iocon_ready_to_drive(0x02000103UL));                             /* PM0 = 0 */
	CHECK(!ol_mcp_iocon_ready_to_drive(0x03000102UL));                             /* already an output */
	CHECK(ol_mcp_iocon_drives_silent(OL_MCP_IOCON_SILENT | OL_MCP_IOCON_GPIO0));
	CHECK(ol_mcp_iocon_drives_silent(0x03010102UL));                               /* SOF does not matter */
	CHECK(!ol_mcp_iocon_drives_silent(OL_MCP_IOCON_SILENT));                       /* pin reads low */
	CHECK(!ol_mcp_iocon_drives_silent(0x23010103UL));                              /* still an input */
	CHECK(!ol_mcp_iocon_drives_silent(0x23010002UL));                              /* latch low */
	CHECK(!ol_mcp_iocon_drives_silent(0x23010142UL));                              /* XSTBYEN */
	CHECK(!ol_mcp_iocon_drives_silent(0x22010102UL));                              /* INT0 */
}

/* ---- the start sequence: register addresses, values and order ---- */
static void check_clean_start(bool wired, uint8_t lat)
{
	struct ol_mcp m;
	int i_reset, i_osc, i_b3, i_b1, i_rd1, i_b0, i_rd2, i_con, i_req;

	fk_init(wired, lat);
	CHECK_EQ(fk_drive(&fk), -1); /* power-on: GPIO0 an input */
	CHECK_EQ(fk_s(&fk), 1);      /* Rn07: silent */
	CHECK_EQ(start(&m), 0);
	CHECK(m.up && !m.fault);
	/* Never driven low, never XSTBY, IOCON byte 2 never written, nothing transmit-related written. */
	CHECK_EQ(fk.low_events, 0);
	CHECK_EQ(fk.xstby_events, 0);
	CHECK_EQ(fk.iocon_b2_writes, 0);
	CHECK_EQ(fk.forbidden_writes, 0);
	/* Now driven high, IOCON as intended. */
	CHECK_EQ(fk_drive(&fk), 1);
	CHECK_EQ(fk_s(&fk), 1);
	CHECK_EQ(fk_iocon(), OL_MCP_IOCON_SILENT | OL_MCP_IOCON_GPIO0);
	CHECK_EQ(ol_mcp_opmod(rd_le32(fk.mem + OL_MCP_C1CON)), OL_MCP_MODE_LISTEN_ONLY);

	/* Order: RESET, oscillator ready, IOCON byte 3, byte 1, read, byte 0, read, then CiCON. */
	i_reset = 0;
	CHECK_EQ(fk.log[i_reset].op, OL_MCP_INS_RESET);
	i_osc = find_read(i_reset, OL_MCP_OSC);
	i_b3 = find_write(0, FK_IOCON, FK_IOCON + 3u);
	CHECK(i_osc > i_reset && i_b3 > i_osc);
	CHECK(fk.log[i_b3].addr == FK_IOCON + 3u && fk.log[i_b3].n == 1u && fk.log[i_b3].d[0] == 0x23u);
	i_b1 = find_write(i_b3 + 1, FK_IOCON, FK_IOCON + 3u);
	CHECK(i_b1 == i_b3 + 1);
	CHECK(fk.log[i_b1].addr == FK_IOCON + 1u && fk.log[i_b1].n == 1u && fk.log[i_b1].d[0] == 0x01u);
	i_rd1 = find_read(i_b1, FK_IOCON);
	CHECK(i_rd1 == i_b1 + 1 && fk.log[i_rd1].n == 4u);
	i_b0 = find_write(i_b1 + 1, FK_IOCON, FK_IOCON + 3u);
	CHECK(i_b0 == i_rd1 + 1);
	CHECK(fk.log[i_b0].addr == FK_IOCON && fk.log[i_b0].n == 1u && fk.log[i_b0].d[0] == 0x02u);
	i_rd2 = find_read(i_b0, FK_IOCON);
	CHECK(i_rd2 == i_b0 + 1);
	CHECK_EQ(count_writes(0, FK_IOCON, FK_IOCON + 3u), 3);
	/* Nothing between RESET and the IOCON writes except the oscillator polls. */
	{
		int i;

		for (i = i_reset + 1; i < i_b3; i++) {
			CHECK(fk.log[i].op == OL_MCP_INS_READ && fk.log[i].addr == OL_MCP_OSC);
		}
	}
	/* Every CiCON write (configuration, then the Listen Only request) comes after. */
	i_con = find_write(0, OL_MCP_C1CON, OL_MCP_C1CON + 3u);
	CHECK(i_con > i_rd2);
	i_req = -1;
	{
		int i = 0;

		while ((i = find_write(i, OL_MCP_C1CON + 3u, OL_MCP_C1CON + 3u)) >= 0) {
			if (fk.log[i].addr == OL_MCP_C1CON + 3u && fk.log[i].n == 1u) {
				i_req = i;
			}
			i++;
		}
	}
	CHECK(i_req > i_con);
	CHECK_EQ(fk.log[i_req].d[0], OL_MCP_MODE_LISTEN_ONLY);
	CHECK_EQ(fk.ev_count[OL_MCP_EV_LISTENING], 1);
	CHECK_EQ(fk.ev_count[OL_MCP_EV_SCTL_NOT_SILENT], 0);
}

static void test_start_sequence(void)
{
	check_clean_start(true, 0x00u);  /* latch powered up low: the worst case */
	check_clean_start(true, 0x01u);
	check_clean_start(true, 0x03u);
	check_clean_start(false, 0x00u); /* CH4: pin 9 open, driven high just the same */
}

/* ---- error paths: the pin is never driven low and S stays silent ---- */
static void test_start_errors(void)
{
	struct ol_mcp m;
	int n_clean, k;

	/* Oscillator never ready: no IOCON write at all, GPIO0 left an input (Rn07 = silent). */
	fk_init(true, 0);
	fk.osc_ready_after = -1;
	CHECK(start(&m) < 0);
	CHECK(!m.up);
	CHECK_EQ(count_writes(0, 0, 0xFFF), 0);
	CHECK_EQ(fk_drive(&fk), -1);
	CHECK_EQ(fk_s(&fk), 1);
	CHECK_EQ(fk.ev_count[OL_MCP_EV_OSC_NOT_READY], 1);

	/* No controller answering (MISO floats high, reads 0xFFFFFFFF): OSCRDY looks set but the
	 * unimplemented OSC bits are too. ENODEV for this channel only: no fault, no IOCON access. */
	fk_init(true, 0);
	fk.miso_ones = true;
	CHECK_EQ(start(&m), OL_MCP_ENODEV);
	CHECK(!m.up && !m.fault);
	CHECK_EQ(count_writes(0, 0, 0xFFF), 0);
	CHECK_EQ(find_read(0, FK_IOCON), -1);
	CHECK_EQ(fk.ev_count[OL_MCP_EV_SCTL_NOT_SILENT], 0);
	CHECK_EQ(fk.ev_count[OL_MCP_EV_OSC_NOT_READY], 1);
	CHECK_EQ(fk_drive(&fk), -1);
	CHECK_EQ(fk_s(&fk), 1);
	CHECK_EQ(fk.low_events, 0);

	/* The latch write is lost: GPIO0 is never made an output; fault. */
	fk_init(true, 0);
	fk.drop_write = FK_IOCON + 1u;
	CHECK(start(&m) < 0);
	CHECK(!m.up && m.fault);
	CHECK_EQ(find_write(0, FK_IOCON, FK_IOCON), -1);
	CHECK_EQ(find_write(0, OL_MCP_C1CON, OL_MCP_C1CON + 3u), -1);
	CHECK_EQ(fk_drive(&fk), -1);
	CHECK_EQ(fk_s(&fk), 1);
	CHECK_EQ(fk.low_events, 0);
	CHECK_EQ(fk.ev_count[OL_MCP_EV_SCTL_NOT_SILENT], 1);
	CHECK_EQ(fk.sctl_ev_b, 1);

	/* The direction write is lost: read-back fails, GPIO0 put back to an input; fault. */
	fk_init(true, 0);
	fk.drop_write = FK_IOCON;
	CHECK(start(&m) < 0);
	CHECK(!m.up && m.fault);
	CHECK_EQ(fk_drive(&fk), -1);
	CHECK_EQ(fk.low_events, 0);
	CHECK_EQ(fk.sctl_ev_b, 2);

	/* Pin 9 shorted low on the board: read-back fails, GPIO0 released to an input, no Listen Only. */
	fk_init(true, 0);
	fk.pin_forced_low = true;
	CHECK(start(&m) < 0);
	CHECK(!m.up && m.fault);
	k = find_write(0, FK_IOCON, FK_IOCON);
	CHECK(k >= 0 && fk.log[k].d[0] == OL_MCP_IOCON_B0_DRIVE);
	k = find_write(k + 1, FK_IOCON, FK_IOCON);
	CHECK(k >= 0 && fk.log[k].d[0] == OL_MCP_IOCON_B0_INPUTS);
	CHECK_EQ(fk_drive(&fk), -1);
	CHECK_EQ(fk.low_events, 0);
	CHECK_EQ(find_write(0, OL_MCP_C1CON + 3u, OL_MCP_C1CON + 3u), -1);

	/* Not in Configuration mode after reset: stop before configuring; S driven silent. */
	fk_init(true, 0);
	fk.opmod_after_reset = OL_MCP_MODE_LISTEN_ONLY;
	CHECK(start(&m) < 0);
	CHECK(!m.up);
	CHECK_EQ(fk_drive(&fk), 1);
	CHECK_EQ(find_write(0, OL_MCP_C1CON, OL_MCP_C1CON + 3u), -1);
	CHECK_EQ(fk.ev_count[OL_MCP_EV_NOT_CONFIG_AFTER_RESET], 1);

	/* Mode request never completes: not up, S still driven silent. */
	fk_init(true, 0);
	fk.mode_stuck = true;
	CHECK_EQ(start(&m), OL_MCP_ETIMEDOUT);
	CHECK(!m.up && !m.fault);
	CHECK_EQ(fk_drive(&fk), 1);
	CHECK_EQ(fk.low_events, 0);

	/* A Listen Only request answered with Restricted Operation (7): fault, S driven silent. */
	fk_init(true, 0);
	fk.listen_gives = 7u;
	CHECK(start(&m) < 0);
	CHECK(!m.up && m.fault);
	CHECK_EQ(fk_drive(&fk), 1);
	CHECK_EQ(fk.ev_count[OL_MCP_EV_BAD_MODE], 1);

	/* A bus error at every single transaction of a start, with the latch powered up low. */
	fk_init(true, 0);
	CHECK_EQ(start(&m), 0);
	n_clean = fk.ntr;
	CHECK(n_clean > 20);
	for (k = 0; k <= n_clean; k++) {
		int rc;

		fk_init(true, 0);
		fk.fail_at = k;
		rc = start(&m);
		CHECK_EQ(fk.low_events, 0);
		CHECK_EQ(fk.xstby_events, 0);
		CHECK_EQ(fk.iocon_b2_writes, 0);
		CHECK_EQ(fk_s(&fk), 1);
		CHECK(fk_drive(&fk) != 0);
		if (rc == 0) {
			CHECK(m.up && fk_drive(&fk) == 1); /* only a failed oscillator poll can be absorbed */
		} else {
			CHECK(!m.up);
		}
	}
	/* The same with CH4 (pin open) and lost writes at every IOCON byte. */
	for (k = 0; k < 4; k++) {
		fk_init(k % 2 == 0, 0);
		fk.drop_write = (uint16_t)(FK_IOCON + (unsigned)k);
		(void)start(&m);
		CHECK_EQ(fk.low_events, 0);
		CHECK(fk_drive(&fk) != 0);
	}
}

/* ---- stop, restart, periodic check ---- */
static void test_stop_and_poll(void)
{
	struct ol_mcp m;
	uint32_t errs = 0, ok = 0;
	int mark;

	fk_init(true, 0);
	CHECK_EQ(start(&m), 0);
	/* Periodic check: mode and IOCON read back, nothing else changes. */
	mark = fk.nlog;
	CHECK_EQ(ol_mcp_poll_diag(&m, &errs, &ok), 0);
	CHECK(!m.fault);
	CHECK(find_read(mark, OL_MCP_C1CON) >= mark);
	CHECK(find_read(mark, FK_IOCON) >= mark);
	CHECK_EQ(count_writes(mark, FK_IOCON, FK_IOCON + 3u), 0);

	/* Stop: back to Configuration mode; IOCON untouched, S still driven silent. */
	mark = fk.nlog;
	ol_mcp_stop(&m);
	CHECK(!m.up);
	CHECK_EQ(ol_mcp_opmod(rd_le32(fk.mem + OL_MCP_C1CON)), OL_MCP_MODE_CONFIG);
	CHECK_EQ(count_writes(mark, FK_IOCON, FK_IOCON + 3u), 0);
	CHECK_EQ(fk_drive(&fk), 1);

	/* Restart (next power-up): reset makes GPIO0 an input again, then it is driven high again. */
	fk.lat_after_reset = 0;
	CHECK_EQ(start(&m), 0);
	CHECK_EQ(fk_drive(&fk), 1);
	CHECK_EQ(fk.low_events, 0);

	/* The latch found low while listening (e.g. cleared by an IOCON byte-2 write): fault, released. */
	fk.mem[FK_IOCON + 1u] = 0;
	CHECK_EQ(fk_drive(&fk), 0); /* the condition the check exists for */
	mark = fk.nlog;
	CHECK(ol_mcp_poll_diag(&m, &errs, &ok) < 0);
	CHECK(m.fault);
	CHECK_EQ(fk.sctl_ev_b, 3);
	{
		int k = find_write(mark, FK_IOCON, FK_IOCON + 3u);

		CHECK(k >= 0 && fk.log[k].addr == FK_IOCON && fk.log[k].d[0] == OL_MCP_IOCON_B0_INPUTS);
	}
	CHECK_EQ(fk_drive(&fk), -1);
	CHECK_EQ(fk_s(&fk), 1);

	/* Brown-out reset while listening: GPIO0 back to an input (silent); the mode check faults. */
	fk_init(true, 0);
	CHECK_EQ(start(&m), 0);
	fk_reset(&fk);
	CHECK_EQ(fk_drive(&fk), -1);
	CHECK_EQ(fk_s(&fk), 1);
	mark = fk.nlog;
	CHECK(ol_mcp_poll_diag(&m, &errs, &ok) < 0);
	CHECK(m.fault);
	CHECK_EQ(count_writes(mark, 0, 0xFFF), 0);
	CHECK_EQ(fk.ev_count[OL_MCP_EV_LEFT_LISTEN_ONLY], 1);

	/* One disturbed read of IOCON: read again, no fault. (C1CON is address 0: glitch_mode below.) */
	fk_init(true, 0);
	CHECK_EQ(start(&m), 0);
	fk.glitch_read = FK_IOCON;
	CHECK_EQ(ol_mcp_poll_diag(&m, &errs, &ok), 0);
	CHECK_EQ(fk.glitch_read, 0);
	CHECK(!m.fault && m.up);
	CHECK_EQ(fk_drive(&fk), 1);
	fk.glitch_mode = true;
	CHECK_EQ(ol_mcp_poll_diag(&m, &errs, &ok), 0);
	CHECK(!fk.glitch_mode);
	CHECK(!m.fault && m.up);

	/* Pin 9 pulled low while listening: the periodic check sees GPIO0 = 0. */
	fk_init(true, 0);
	CHECK_EQ(start(&m), 0);
	fk.pin_forced_low = true;
	CHECK(ol_mcp_poll_diag(&m, &errs, &ok) < 0);
	CHECK(m.fault);
	CHECK_EQ(fk_drive(&fk), -1);
}

/* ---- receive path (moved from the Zephyr file) ---- */
static int got;
static uint32_t got_id;
static uint8_t got_len, got_d0, got_d4;

static void on_frame(void *ctx, uint8_t ch, const ol_can_frame_t *f)
{
	(void)ctx;
	(void)ch;
	got++;
	got_id = f->id;
	got_len = f->len;
	got_d0 = f->data[0];
	got_d4 = f->len > 4u ? f->data[4] : 0u;
}

static void test_service(void)
{
	struct ol_mcp m;
	uint32_t errs = 0;
	uint8_t *obj;
	int mark;

	fk_init(true, 0);
	CHECK_EQ(start(&m), 0);
	/* One classic frame in FIFO 1 at RAM offset 0x40. */
	wr_le32(fk.mem + OL_MCP_FIFOUA(OL_MCP_RX_FIFO), 0x40u);
	obj = fk.mem + OL_MCP_RAM_START + 0x40u;
	wr_le32(obj, 0x123u);
	wr_le32(obj + 4, 8u);
	wr_le32(obj + 8, 777u);
	obj[12] = 0xA5u;
	fk.rx_count = 1;
	wr_le32(fk.mem + OL_MCP_C1INT, OL_MCP_INT_ENABLES | OL_MCP_INT_RXIF | OL_MCP_INT_CERRIF);
	got = 0;
	mark = fk.nlog;
	CHECK_EQ(ol_mcp_service(&m, true, on_frame, NULL, &errs), 1);
	CHECK_EQ(got, 1);
	CHECK_EQ(got_id, 0x123);
	CHECK_EQ(got_len, 8);
	CHECK_EQ(got_d0, 0xA5);
	CHECK_EQ(fk.rx_count, 0);
	CHECK_EQ(errs, 1); /* CERRIF counted and cleared */
	CHECK_EQ(rd_le32(fk.mem + OL_MCP_C1INT) & OL_MCP_INT_CERRIF, 0);
	CHECK_EQ(fk.forbidden_writes, 0);
	CHECK_EQ(count_writes(mark, FK_IOCON, FK_IOCON + 3u), 0);
	CHECK(!m.fault);
	/* A 5-byte classic frame: the payload read is rounded up to whole words (8 bytes). */
	wr_le32(obj, 0x456u);
	wr_le32(obj + 4, 5u);
	obj[12] = 0x11u;
	obj[16] = 0x55u;
	fk.rx_count = 1;
	wr_le32(fk.mem + OL_MCP_C1INT, OL_MCP_INT_ENABLES | OL_MCP_INT_RXIF);
	got = 0;
	mark = fk.nlog;
	CHECK_EQ(ol_mcp_service(&m, true, on_frame, NULL, &errs), 1);
	CHECK_EQ(got, 1);
	CHECK_EQ(got_id, 0x456);
	CHECK_EQ(got_len, 5);
	CHECK_EQ(got_d0, 0x11);
	CHECK_EQ(got_d4, 0x55);
	CHECK(find_read(mark, (uint16_t)(OL_MCP_RAM_START + 0x40u + 12u)) >= 0);
	CHECK_EQ(fk.log[find_read(mark, (uint16_t)(OL_MCP_RAM_START + 0x40u + 12u))].n, 8);
	CHECK(fk.ram_reads >= 4);
	CHECK_EQ(fk.ram_odd_reads, 0);
	/* The FIFO overflowed: frames were lost here, which is no bus error (autobaud counts those). */
	errs = 0;
	fk.mem[OL_MCP_FIFOSTA(OL_MCP_RX_FIFO)] |= (uint8_t)OL_MCP_FIFOSTA_RXOVIF;
	wr_le32(fk.mem + OL_MCP_C1INT, OL_MCP_INT_ENABLES);
	mark = (int)m.rx_lost;
	CHECK_EQ(ol_mcp_service(&m, true, on_frame, NULL, &errs), 0);
	CHECK_EQ(errs, 0);
	CHECK_EQ(m.rx_lost, (uint32_t)mark + 1u);
	CHECK_EQ(fk.mem[OL_MCP_FIFOSTA(OL_MCP_RX_FIFO)] & OL_MCP_FIFOSTA_RXOVIF, 0);
	/* Mode-change interrupt with the controller out of Listen Only: fault. */
	wr_le32(fk.mem + OL_MCP_C1INT, OL_MCP_INT_ENABLES | OL_MCP_INT_MODIF);
	fk_set_opmod(&fk, OL_MCP_MODE_CONFIG);
	CHECK(ol_mcp_service(&m, false, on_frame, NULL, &errs) < 0);
	CHECK(m.fault);
	CHECK_EQ(fk_drive(&fk), 1);
}

#if defined(CONFIG_OL_LIGHT_TX)
/* ---- owner-only dev TX build: the second guard and the transmit window ---- */
static void test_tx_guard(void)
{
	uint8_t obj[OL_MCP_TXQ_OBJ_SIZE];
	const uint8_t d[64] = {1, 2, 3, 4, 5, 6, 7, 8, 9};
	uint8_t ch;

	/* The listen-only guard is unchanged in this build. */
	CHECK(!ol_mcp_write8_allowed(OL_MCP_IOCON + 1u, 0x00u));
	CHECK(!ol_mcp_write8_allowed(OL_MCP_C1CON + 3u, OL_MCP_MODE_NORMAL_FD));
	CHECK(!ol_mcp_write8_allowed(OL_MCP_C1CON + 3u, OL_MCP_MODE_NORMAL_20));
	CHECK(!ol_mcp_write_allowed(OL_MCP_C1CON, OL_MCP_C1CON_TX));
	CHECK(!ol_mcp_write8_allowed(OL_MCP_C1TXQCON + 1u, OL_MCP_TXQ_B1_SEND));
	CHECK_EQ(OL_MCP_RX_DEPTH, 20);
	/* The TX guard: channels 1-3 only. */
	for (ch = 0; ch <= 5u; ch++) {
		const bool ok = ch >= 1u && ch <= 3u;

		CHECK_EQ(ol_mcp_tx_write_allowed(ch, OL_MCP_C1CON, OL_MCP_C1CON_TX), ok);
		CHECK_EQ(ol_mcp_tx_write8_allowed(ch, OL_MCP_C1CON + 3u, OL_MCP_MODE_NORMAL_FD), ok);
		CHECK(!ol_mcp_tx_write8_allowed(ch, OL_MCP_C1CON + 3u, OL_MCP_MODE_NORMAL_20)); /* breaks FD buses */
		CHECK_EQ(ol_mcp_tx_write8_allowed(ch, OL_MCP_IOCON + 1u, 0x00u), ok);
		CHECK_EQ(ol_mcp_tx_write8_allowed(ch, OL_MCP_C1TXQCON + 1u, OL_MCP_TXQ_B1_SEND), ok);
		CHECK_EQ(ol_mcp_tx_ram_allowed(ch, OL_MCP_RAM_START, 72u), ok);
		CHECK_EQ(ol_mcp_tx_mode_allowed(ch, OL_MCP_MODE_NORMAL_FD), ok);
		CHECK(!ol_mcp_tx_mode_allowed(ch, OL_MCP_MODE_NORMAL_20));
	}
	/* Still never: Restricted (7), loopbacks (2, 5), ABAT, TXBWS, STEF, no SERR2LOM, CiCON outside Config. */
	CHECK(!ol_mcp_tx_write8_allowed(1, OL_MCP_C1CON + 3u, 7u));
	CHECK(!ol_mcp_tx_write8_allowed(1, OL_MCP_C1CON + 3u, 2u));
	CHECK(!ol_mcp_tx_write8_allowed(1, OL_MCP_C1CON + 3u, 5u));
	CHECK(!ol_mcp_tx_write8_allowed(1, OL_MCP_C1CON + 3u, 0x08u));
	CHECK(!ol_mcp_tx_write8_allowed(1, OL_MCP_C1CON + 3u, 0x10u));
	CHECK(!ol_mcp_tx_write_allowed(1, OL_MCP_C1CON, OL_MCP_C1CON_TX | OL_MCP_CON_STEF));
	CHECK(!ol_mcp_tx_write_allowed(1, OL_MCP_C1CON, OL_MCP_C1CON_TX | OL_MCP_CON_ABAT));
	CHECK(!ol_mcp_tx_write_allowed(1, OL_MCP_C1CON, OL_MCP_C1CON_TX & ~OL_MCP_CON_SERR2LOM));
	CHECK(!ol_mcp_tx_write_allowed(1, OL_MCP_C1CON, (OL_MCP_C1CON_TX & ~OL_MCP_CON_REQOP_MASK)));
	CHECK(ol_mcp_tx_write_allowed(1, OL_MCP_C1TXQCON, OL_MCP_TXQ_CFG));
	CHECK(!ol_mcp_tx_write_allowed(1, OL_MCP_C1TXQCON, OL_MCP_TXQ_CFG | OL_MCP_FIFO_TXREQ));
	CHECK(!ol_mcp_tx_write_allowed(1, OL_MCP_C1TXREQ, 1));
	CHECK(!ol_mcp_tx_write_allowed(1, OL_MCP_C1TEFCON, 0));
	CHECK(!ol_mcp_tx_write_allowed(1, OL_MCP_IOCON, OL_MCP_IOCON_SILENT));
	CHECK(!ol_mcp_tx_write8_allowed(1, OL_MCP_C1TXQCON + 1u, 0x01u)); /* UINC alone */
	CHECK(!ol_mcp_tx_write8_allowed(1, OL_MCP_FIFOCON(2u) + 1u, 0x03u)); /* only the TXQ */
	CHECK(!ol_mcp_tx_write8_allowed(1, OL_MCP_IOCON + 2u, 0x00u));     /* errata byte: never */
	CHECK(!ol_mcp_tx_write8_allowed(1, OL_MCP_IOCON, 0x40u));          /* XSTBYEN: never */
	CHECK(!ol_mcp_tx_write8_allowed(1, OL_MCP_IOCON + 3u, 0x22u));     /* PM0 = 0: never */
	CHECK(!ol_mcp_tx_ram_allowed(1, OL_MCP_RAM_START + 2u, 8u));
	CHECK(!ol_mcp_tx_ram_allowed(1, OL_MCP_RAM_START, 6u));
	CHECK(!ol_mcp_tx_ram_allowed(1, (uint16_t)(OL_MCP_TXQ_RAM_END - 3u), 8u)); /* runs past the TXQ */
	CHECK(ol_mcp_tx_ram_allowed(1, (uint16_t)(OL_MCP_TXQ_RAM_END - 7u), 8u));
	/* DLC and objects */
	CHECK_EQ(ol_mcp_len_to_dlc(8, false), 8);
	CHECK_EQ(ol_mcp_len_to_dlc(12, false), 0xFF);
	CHECK_EQ(ol_mcp_len_to_dlc(12, true), 9);
	CHECK_EQ(ol_mcp_len_to_dlc(64, true), 15);
	CHECK_EQ(ol_mcp_len_to_dlc(13, true), 0xFF);
	CHECK_EQ(ol_mcp_build_tx(0x123, false, false, false, d, 8, obj), 16);
	CHECK_EQ(rd_le32(obj), 0x123);
	CHECK_EQ(rd_le32(obj + 4), 8);
	CHECK_EQ(obj[8], 1);
	CHECK_EQ(ol_mcp_build_tx(0x18DAF110, true, true, true, d, 64, obj), 72);
	CHECK_EQ(rd_le32(obj), ((0x18DAF110UL >> 18) & 0x7FFu) | ((0x18DAF110UL & 0x3FFFFu) << 11));
	CHECK_EQ(rd_le32(obj + 4), 15u | OL_MCP_T1_IDE | OL_MCP_T1_FDF | OL_MCP_T1_BRS);
	CHECK_EQ(ol_mcp_build_tx(0x800, false, false, false, d, 1, obj), 0);   /* 11-bit ID too big */
	CHECK_EQ(ol_mcp_build_tx(0x1, false, false, true, d, 1, obj), 0);     /* BRS without FD */
	CHECK_EQ(ol_mcp_build_tx(0x1, false, false, false, d, 9, obj), 0);    /* classic > 8 */
	CHECK_EQ(ol_mcp_build_tx(0x1, false, false, false, d, 5, obj), 16);   /* padded to words */
}

static void test_tx_window(void)
{
	static const uint8_t data[64] = {0xA1, 0xB2, 0xC3, 0xD4, 0xE5, 0xF6, 0x07, 0x18};
	ol_mcp_txf_t f = {.id = 0x321, .flags = 0, .len = 8, .data = data};
	ol_mcp_txstat_t st;
	struct ol_mcp m;
	uint32_t errs = 0, ok = 0;
	int mark;

	/* No window: nothing can be sent, and nothing is written. */
	fk_init(true, 0);
	CHECK_EQ(start(&m), 0);
	memset(&st, 0, sizeof(st));
	mark = fk.nlog;
	CHECK(ol_mcp_tx_frame(&m, &f, 50, &st) < 0);
	CHECK_EQ(count_writes(mark, 0, 0xFFF), 0);
	CHECK(!m.fault);

	/* CH4 (and anything not 1-3): refused before any write; not a fault. */
	m.ch = 4;
	mark = fk.nlog;
	CHECK_EQ(ol_mcp_tx_begin(&m, &st), OL_MCP_EPERM);
	CHECK_EQ(count_writes(mark, 0, 0xFFF), 0);
	CHECK(!m.fault && !m.tx);
	m.ch = 0;
	CHECK_EQ(ol_mcp_tx_begin(&m, &st), OL_MCP_EPERM);
	m.ch = 1;

	/* A classic frame: Normal CAN FD (never CAN 2.0), S low only inside the window, back to silent Listen Only. */
	CHECK_EQ(ol_mcp_tx_begin(&m, &st), 0);
	CHECK(m.tx);
	CHECK_EQ(fk_opmod(&fk), OL_MCP_MODE_NORMAL_FD);
	CHECK_EQ(fk_s(&fk), 0);
	CHECK((rd_le32(fk.mem + OL_MCP_C1CON) & OL_MCP_CON_TXQEN) != 0u);
	CHECK((rd_le32(fk.mem + OL_MCP_C1CON) & OL_MCP_CON_RTXAT) != 0u);
	CHECK_EQ(rd_le32(fk.mem + OL_MCP_C1TXQCON) & ~0xFFFFu, OL_MCP_TXQ_CFG & ~0xFFFFu);
	CHECK_EQ(ol_mcp_tx_frame(&m, &f, 50, &st), 0);
	CHECK_EQ(ol_mcp_tx_frame(&m, &f, 50, &st), 0);
	CHECK_EQ(fk.tx_on_bus, 2);
	CHECK_EQ(st.sent, 2);
	CHECK_EQ(rd_le32(fk.last_obj), 0x321);
	CHECK_EQ(rd_le32(fk.last_obj + 4), 8);
	CHECK_EQ(fk.last_obj[8], 0xA1);
	CHECK_EQ(fk.last_obj[15], 0x18);
	CHECK_EQ(rd_le32(fk.last_obj + 4) & OL_MCP_T1_FDF, 0); /* still sent as a classic frame */
	CHECK_EQ(ol_mcp_tx_end(&m, &st), 0);
	CHECK(!m.tx && !m.fault && m.up);
	CHECK_EQ(fk_opmod(&fk), OL_MCP_MODE_LISTEN_ONLY);
	CHECK_EQ(fk_drive(&fk), 1);
	CHECK_EQ(fk_s(&fk), 1);
	/* CiCON back to the listen-only value: no TXQ, no RTXAT, BRSDIS set */
	CHECK_EQ(rd_le32(fk.mem + OL_MCP_C1CON) & (OL_MCP_CON_TXQEN | OL_MCP_CON_RTXAT | OL_MCP_CON_BRSDIS),
		 OL_MCP_CON_BRSDIS);
	CHECK_EQ(fk.low_outside_normal, 0);
	CHECK_EQ(fk.tx_silent, 0);
	CHECK_EQ(fk.ram_writes_outside_txq, 0);
	CHECK_EQ(fk.iocon_b2_writes, 0);
	CHECK_EQ(fk.xstby_events, 0);
	/* Listening again: the periodic check passes, and the window can't be used any more. */
	CHECK_EQ(ol_mcp_poll_diag(&m, &errs, &ok), 0);
	mark = fk.nlog;
	CHECK(ol_mcp_tx_frame(&m, &f, 50, &st) < 0);
	CHECK_EQ(count_writes(mark, 0, 0xFFF), 0);

	/* FD with BRS: the same window, BRSDIS cleared only in it. */
	f.flags = OL_MCP_TXF_FD | OL_MCP_TXF_BRS | OL_MCP_TXF_EXT;
	f.id = 0x1ABCDE;
	f.len = 64;
	CHECK_EQ(ol_mcp_tx_begin(&m, &st), 0);
	CHECK_EQ(fk_opmod(&fk), OL_MCP_MODE_NORMAL_FD);
	CHECK_EQ(rd_le32(fk.mem + OL_MCP_C1CON) & OL_MCP_CON_BRSDIS, 0);
	CHECK_EQ(ol_mcp_tx_frame(&m, &f, 50, &st), 0);
	CHECK_EQ(rd_le32(fk.last_obj + 4), 15u | OL_MCP_T1_IDE | OL_MCP_T1_FDF | OL_MCP_T1_BRS);
	CHECK_EQ(ol_mcp_tx_end(&m, &st), 0);
	CHECK((rd_le32(fk.mem + OL_MCP_C1CON) & OL_MCP_CON_BRSDIS) != 0u);
	CHECK_EQ(fk_s(&fk), 1);
	f.flags = 0;
	f.id = 0x321;
	f.len = 8;

	/* No ACK: attempts used up -> timeout code; the window still closes cleanly. */
	fk.tx_answer = 1;
	CHECK_EQ(ol_mcp_tx_begin(&m, &st), 0);
	CHECK_EQ(ol_mcp_tx_frame(&m, &f, 50, &st), OL_MCP_ETXTIMEOUT);
	CHECK_EQ(ol_mcp_tx_end(&m, &st), 0);
	CHECK_EQ(fk_s(&fk), 1);
	/* Never leaves: timeout after the polls. */
	fk.tx_answer = 2;
	CHECK_EQ(ol_mcp_tx_begin(&m, &st), 0);
	CHECK_EQ(ol_mcp_tx_frame(&m, &f, 5, &st), OL_MCP_ETXTIMEOUT);
	CHECK_EQ(ol_mcp_tx_end(&m, &st), 0);
	CHECK_EQ(fk_opmod(&fk), OL_MCP_MODE_LISTEN_ONLY);
	fk.tx_answer = 0;

	/* TEC high, then bus-off: refused before the frame is queued, statistics kept. */
	CHECK_EQ(ol_mcp_tx_begin(&m, &st), 0);
	wr_le32(fk.mem + OL_MCP_C1TREC, (100u << 8) | 3u);
	mark = fk.tx_on_bus;
	CHECK_EQ(ol_mcp_tx_frame(&m, &f, 50, &st), OL_MCP_ETEC);
	CHECK_EQ(fk.tx_on_bus, mark);
	CHECK_EQ(st.tec_max, 100);
	CHECK_EQ(st.rec_max, 3);
	wr_le32(fk.mem + OL_MCP_C1TREC, OL_MCP_TREC_TXBO | OL_MCP_TREC_TXBP | (255u << 8));
	CHECK_EQ(ol_mcp_tx_frame(&m, &f, 50, &st), OL_MCP_EBUSOFF);
	CHECK(st.busoff && st.passive);
	CHECK_EQ(ol_mcp_tx_end(&m, &st), 0);
	CHECK_EQ(fk_s(&fk), 1);
	wr_le32(fk.mem + OL_MCP_C1TREC, 0);
	/* Bus-off already at begin: never goes low. */
	wr_le32(fk.mem + OL_MCP_C1TREC, OL_MCP_TREC_TXBO);
	mark = fk.low_events;
	CHECK_EQ(ol_mcp_tx_begin(&m, &st), OL_MCP_EBUSOFF);
	CHECK_EQ(fk.low_events, mark);
	CHECK(!m.tx && !m.fault);
	CHECK_EQ(fk_opmod(&fk), OL_MCP_MODE_LISTEN_ONLY);
	wr_le32(fk.mem + OL_MCP_C1TREC, 0);

	/* The controller won't leave Normal mode at the end: a fault, S left to Rn07 (silent). */
	CHECK_EQ(ol_mcp_tx_begin(&m, &st), 0);
	fk.mode_stuck = true;
	CHECK(ol_mcp_tx_end(&m, &st) < 0);
	CHECK(m.fault && !m.tx && !m.up);
	CHECK_EQ(fk_drive(&fk), -1);
	CHECK_EQ(fk_s(&fk), 1);
	fk.mode_stuck = false;

	/* A faulted controller can't open a window. */
	mark = fk.nlog;
	CHECK_EQ(ol_mcp_tx_begin(&m, &st), OL_MCP_EPERM);
	CHECK_EQ(count_writes(mark, 0, 0xFFF), 0);
}
#endif

void test_mcp_drv(void)
{
	CHECK_EQ(ol_mcp_bittiming(40000000u, 500000u, 800, false, &nbt), 0);
	CHECK_EQ(ol_mcp_bittiming(40000000u, 2000000u, 800, true, &dbt), 0);
	test_iocon_rules();
	test_start_sequence();
	test_start_errors();
	test_stop_and_poll();
	test_service();
#if defined(CONFIG_OL_LIGHT_TX)
	test_tx_guard();
	test_tx_window();
#endif
}
