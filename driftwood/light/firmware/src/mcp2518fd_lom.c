/*
 * Zephyr bus for the MCP2518FD listen-only driver (src/logic/ol_mcp_drv.c;
 * D7.3 layer 4; P3.8: v1 has no CAN transmit path).
 *
 * The driver itself, with the listen-only rules, the write guard and the
 * IOCON sequence that keeps each transceiver's silent pin (CANn_SCTL = the
 * controller's GPIO0, GPIO map rev C) high, is plain C and unit tested on a
 * PC (tests/test_mcp.c). This file only moves bytes: ol_spi_xfer with the
 * controller's chip select, k_usleep and log messages.
 */
#include <zephyr/kernel.h>
#include <zephyr/logging/log.h>

#include "mcp2518fd_lom.h"
#include "spi_bus.h"

LOG_MODULE_REGISTER(ol_mcp, CONFIG_OL_LOG_LEVEL);

BUILD_ASSERT(OL_MCP_RUN_MODE == OL_MCP_MODE_LISTEN_ONLY, "CAN controllers must only ever run in Listen Only mode");
/* (The owner-only dev TX build, CONFIG_OL_LIGHT_TX, still RUNS in Listen Only; it leaves it only inside a
 * transmit window for one signed command: ol_mcp_tx_begin .. ol_mcp_tx_end.) */
BUILD_ASSERT((OL_MCP_C1CON_CFG & OL_MCP_CON_SERR2LOM) != 0, "SERR2LOM must be set (never Restricted Operation)");
BUILD_ASSERT((OL_MCP_FIFO1_CFG & OL_MCP_FIFO_TXEN) == 0, "FIFO 1 must be a receive FIFO");
BUILD_ASSERT((OL_MCP_IOCON_SILENT & OL_MCP_IOCON_LAT0) != 0 && (OL_MCP_IOCON_SILENT & OL_MCP_IOCON_XSTBYEN) == 0,
	     "CANn_SCTL (GPIO0) is only ever driven high, never by XSTBY");

static int bus_xfer(void *ctx, const uint8_t *tx, size_t ntx, uint8_t *rx, size_t nrx)
{
	const struct gpio_dt_spec *cs = ctx;
	struct spi_buf t = {.buf = (void *)tx, .len = ntx};
	struct spi_buf r[2] = {{.buf = NULL, .len = ntx}, {.buf = rx, .len = nrx}};

	/* Reads: the first ntx received bytes (clocked in during the command) are skipped. */
	return ol_spi_xfer(cs, &t, 1, nrx > 0u ? r : NULL, nrx > 0u ? 2 : 0);
}

static void bus_delay_us(void *ctx, uint32_t us)
{
	ARG_UNUSED(ctx);
	k_usleep((int32_t)us);
}

static void bus_event(void *ctx, uint8_t ch, int ev, uint32_t a, uint32_t b)
{
	ARG_UNUSED(ctx);
	switch (ev) {
	case OL_MCP_EV_REFUSED_WRITE:
		LOG_ERR("CAN%u: refused write 0x%03x = 0x%08x", ch, a, b);
		break;
	case OL_MCP_EV_REFUSED_WRITE8:
		LOG_ERR("CAN%u: refused byte write 0x%03x = 0x%02x", ch, a, b);
		break;
	case OL_MCP_EV_BAD_MODE:
		LOG_ERR("CAN%u: unexpected operating mode %u", ch, a);
		break;
	case OL_MCP_EV_LEFT_LISTEN_ONLY:
		LOG_ERR("CAN%u: left Listen Only (mode %u)", ch, a);
		break;
	case OL_MCP_EV_OSC_NOT_READY:
		LOG_WRN("CAN%u: oscillator not ready (osc 0x%08x)", ch, a);
		break;
	case OL_MCP_EV_NOT_CONFIG_AFTER_RESET:
		LOG_WRN("CAN%u: not in configuration mode after reset (0x%08x)", ch, a);
		break;
	case OL_MCP_EV_SCTL_NOT_SILENT:
		LOG_ERR("CAN%u: silent pin (GPIO0) not silent, IOCON 0x%08x (check %u)", ch, a, b);
		break;
	case OL_MCP_EV_START_FAILED:
		LOG_WRN("CAN%u: start failed: %d", ch, (int)a);
		break;
	case OL_MCP_EV_LISTENING:
		LOG_INF("CAN%u: listen only", ch);
		break;
#if defined(CONFIG_OL_LIGHT_TX)
	case OL_MCP_EV_TX_OPEN:
		LOG_WRN("CAN%u: dev TX: transmit window open (mode %u)", ch, a);
		break;
	case OL_MCP_EV_TX_CLOSED:
		LOG_WRN("CAN%u: dev TX: %u frames sent, TEC max %u, back to listen only", ch, a, b);
		break;
	case OL_MCP_EV_TX_ABORT:
		LOG_WRN("CAN%u: dev TX: stopped (%d, 0x%08x)", ch, (int)a, b);
		break;
#endif
	default:
		break;
	}
}

void ol_mcp_bus_init(ol_mcp_bus_t *bus, const struct gpio_dt_spec *cs)
{
	bus->xfer = bus_xfer;
	bus->delay_us = bus_delay_us;
	bus->event = bus_event;
	bus->ctx = (void *)cs;
}
