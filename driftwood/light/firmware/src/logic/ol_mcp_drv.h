/*
 * MCP2518FD driver, LISTEN ONLY (D7.3 layer 4; P3.8: v1 has no CAN transmit
 * path), written against an abstract SPI bus so that every register sequence
 * runs in the PC tests (tests/test_mcp.c). src/mcp2518fd_lom.c supplies the
 * Zephyr bus.
 *
 * This is deliberately not Zephyr's CAN driver: that driver can be put in
 * Normal mode and has a send API. Here:
 *   - the only modes that can be requested are Configuration, Listen Only and
 *     Sleep (ol_mcp_reqop_byte refuses the rest; OL_MCP_RUN_MODE is pinned to
 *     Listen Only at compile time);
 *   - every register write passes ol_mcp_write_allowed / ol_mcp_write8_allowed,
 *     which refuse TXQ/TEF/TXREQ/transmit-FIFO/message-RAM writes, any CiCON
 *     value without SERR2LOM and any IOCON write that could take the
 *     transceiver out of silent mode;
 *   - after every mode request the operating mode is read back, and any
 *     unexpected mode (or mode-change interrupt to something other than Listen
 *     Only), read twice, is a fault: the caller powers the whole CAN domain
 *     off until the next wake, and after repeated faults until reboot;
 *   - CANn_SCTL (the transceiver S pin, GPIO map rev C) is the controller's
 *     GPIO0. After every reset it is an input and Rn07 holds S high (silent);
 *     ol_mcp_start then drives it high as well, before any mode change, and
 *     reads IOCON back after configuration and at every ol_mcp_poll_diag. A
 *     read-back that is not silent puts GPIO0 back to an input and is a fault.
 * There is no function in this firmware that writes a transmit message object
 * or drives CANn_SCTL low. (The one exception is the owner-only dev TX build,
 * CONFIG_OL_LIGHT_TX, at the end of this header; it is compiled out of every
 * other build.)
 */
#ifndef OL_MCP_DRV_H
#define OL_MCP_DRV_H

#include "ol_mcp2518fd.h"

/* Return codes (negative; callers only test the sign). Bus errors are passed through. */
#define OL_MCP_EPERM (-1)      /* write refused by the guard */
#define OL_MCP_EIO (-5)        /* unexpected mode or IOCON read-back */
#define OL_MCP_ENODEV (-19)    /* oscillator not ready after reset */
#define OL_MCP_ETIMEDOUT (-116) /* mode request not reached */

/* Events for the log (ol_mcp_bus_t.event). */
enum {
	OL_MCP_EV_REFUSED_WRITE = 1,      /* a = address, b = value */
	OL_MCP_EV_REFUSED_WRITE8,         /* a = address, b = byte */
	OL_MCP_EV_BAD_MODE,               /* a = operating mode read back after a request */
	OL_MCP_EV_LEFT_LISTEN_ONLY,       /* a = operating mode */
	OL_MCP_EV_OSC_NOT_READY,          /* a = OSC */
	OL_MCP_EV_NOT_CONFIG_AFTER_RESET, /* a = CiCON */
	OL_MCP_EV_SCTL_NOT_SILENT,        /* a = IOCON read back, b = 1 before / 2 after driving, 3 periodic */
	OL_MCP_EV_START_FAILED,           /* a = (uint32_t)rc */
	OL_MCP_EV_LISTENING
};

/* One controller's SPI access, provided by the platform. */
typedef struct {
	/* One transaction with this controller's chip select held low: clock out
	 * ntx bytes, then clock in nrx bytes (nrx may be 0, rx then NULL). */
	int (*xfer)(void *ctx, const uint8_t *tx, size_t ntx, uint8_t *rx, size_t nrx);
	void (*delay_us)(void *ctx, uint32_t us);
	/* Optional (may be NULL). */
	void (*event)(void *ctx, uint8_t ch, int ev, uint32_t a, uint32_t b);
	void *ctx;
} ol_mcp_bus_t;

struct ol_mcp {
	const ol_mcp_bus_t *bus;
	uint8_t ch;   /* 1..4 */
	bool up;      /* configured and listening */
	bool fault;   /* refused write, unexpected operating mode or IOCON not silent */
	bool refused; /* the fault is a refused write: a bug in this firmware, not a glitch on the board */
	uint32_t rx_lost; /* RX FIFO overflows since start-up (frames lost here; not a bus error) */
#if defined(CONFIG_OL_LIGHT_TX)
	bool tx; /* dev TX build: a transmit window is open (ol_mcp_tx_begin .. ol_mcp_tx_end) */
#endif
};

typedef void (*ol_mcp_frame_cb)(void *ctx, uint8_t ch, const ol_can_frame_t *f);

/* Reset, drive CANn_SCTL silent, configure, request Listen Only. */
int ol_mcp_start(struct ol_mcp *m, const ol_mcp_bt_t *nbt, const ol_mcp_bt_t *dbt, const ol_mcp_filter_t *flt,
		 size_t nflt);
/* Back to Configuration mode (stops receiving). CANn_SCTL stays driven silent. */
void ol_mcp_stop(struct ol_mcp *m);
/* Drain the RX FIFO and handle interrupt flags. Returns frames read, or < 0 on a fault. */
int ol_mcp_service(struct ol_mcp *m, bool want_data, ol_mcp_frame_cb cb, void *ctx, uint32_t *bus_errors);
/* Periodic check: operating mode still Listen Only, CANn_SCTL still silent, error and message counters. */
int ol_mcp_poll_diag(struct ol_mcp *m, uint32_t *bus_errors, uint32_t *ok_frames);

#if defined(CONFIG_OL_LIGHT_TX)
/*
 * ---- Owner-only dev TX build (CONFIG_OL_LIGHT_TX; driftwood/docs/light-tx-dev.md) ----
 * One signed command on one channel (1..3; CH4 always refused):
 *   ol_mcp_tx_begin   Configuration mode, CiCON with TXQEN + RTXAT, TXQ (TXAT = 3 attempts), Normal CAN FD
 *                     (sends classic frames too; Normal CAN 2.0 is never used: it answers other
 *                     nodes' FD frames with error frames), then CANn_SCTL low (IOCON byte 1 LAT0 = 0)
 *   ol_mcp_tx_frame   one frame through the TXQ, waiting until it has gone (or timeout_ms)
 *   ol_mcp_tx_end     CANn_SCTL high, Configuration mode (aborts anything pending), CiCON back to the
 *                     listen-only value, Listen Only, IOCON and mode read back. Always called after
 *                     a begin, whatever happened. A failure here is a fault (the domain powers off).
 * Between begin and end the controller may receive as usual; the RX FIFO is reset by the mode changes.
 */
#define OL_MCP_EBUSOFF (-1001)    /* TXBO: bus-off */
#define OL_MCP_ETEC (-1002)       /* TEC >= 96 or TXWARN */
#define OL_MCP_ETXTIMEOUT (-1003) /* not sent in time, or attempts used up (no ACK) */
#define OL_MCP_TX_TEC_LIMIT 96u

enum {
	OL_MCP_EV_TX_OPEN = 32, /* a = Normal mode */
	OL_MCP_EV_TX_CLOSED,    /* a = frames sent, b = last TEC */
	OL_MCP_EV_TX_ABORT,     /* a = (uint32_t)rc, b = CiTREC */
};

#define OL_MCP_TXF_EXT 0x01u
#define OL_MCP_TXF_FD 0x02u
#define OL_MCP_TXF_BRS 0x04u

typedef struct {
	uint32_t id;
	uint8_t flags; /* OL_MCP_TXF_* */
	uint8_t len;
	const uint8_t *data;
} ol_mcp_txf_t;

typedef struct {
	uint8_t tec_max, rec_max;
	bool busoff, passive;
	uint32_t sent;
} ol_mcp_txstat_t;

int ol_mcp_tx_begin(struct ol_mcp *m, ol_mcp_txstat_t *st);
int ol_mcp_tx_frame(struct ol_mcp *m, const ol_mcp_txf_t *f, uint32_t timeout_ms, ol_mcp_txstat_t *st);
int ol_mcp_tx_end(struct ol_mcp *m, ol_mcp_txstat_t *st);
#endif /* CONFIG_OL_LIGHT_TX */

#endif /* OL_MCP_DRV_H */
