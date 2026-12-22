/*
 * MCP2518FD register map and value builders for LISTEN-ONLY use (D7.3 layer 4,
 * P3.8 "v1 firmware has no CAN transmit path").
 *
 * The rules this header enforces at compile time (OL_STATIC_ASSERT below)
 * and at run time (ol_mcp_write_allowed):
 *   - the only operation modes ever requested are Configuration, Listen Only
 *     and Sleep. Normal CAN FD, Normal CAN 2.0, Restricted Operation (which
 *     ACKs), Internal and External Loopback have no constant here at all;
 *   - CiCON is written with SERR2LOM = 1 (a system error drops to Listen Only,
 *     never to Restricted Operation), TXQEN = 0, STEF = 0, RTXAT = 0, ABAT = 0;
 *   - no FIFO is configured as a transmit FIFO (TXEN = 0) and TXREQ is never
 *     set; CiTXREQ, CiTXQCON and message RAM are never written;
 *   - IOCON keeps the transceiver silent pin (CANn_SCTL = GPIO0) high: it is
 *     written byte by byte, never with XSTBYEN, PM0 = 0 or LAT0 = 0 (see IOCON).
 * Every SPI write in the driver goes through ol_mcp_write_allowed() /
 * ol_mcp_write8_allowed(); a refused write is a fault that powers the CAN
 * domain off.
 */
#ifndef OL_MCP2518FD_H
#define OL_MCP2518FD_H

#include "ol_common.h"

/* SPI instructions (4-bit opcode + 12-bit address). */
#define OL_MCP_INS_RESET 0x0u
#define OL_MCP_INS_WRITE 0x2u
#define OL_MCP_INS_READ 0x3u

/* Registers */
#define OL_MCP_C1CON 0x000u
#define OL_MCP_C1NBTCFG 0x004u
#define OL_MCP_C1DBTCFG 0x008u
#define OL_MCP_C1TDC 0x00Cu
#define OL_MCP_C1TBC 0x010u
#define OL_MCP_C1TSCON 0x014u
#define OL_MCP_C1VEC 0x018u
#define OL_MCP_C1INT 0x01Cu
#define OL_MCP_C1RXIF 0x020u
#define OL_MCP_C1RXOVIF 0x028u
#define OL_MCP_C1TXREQ 0x030u /* never written */
#define OL_MCP_C1TREC 0x034u
#define OL_MCP_C1BDIAG0 0x038u
#define OL_MCP_C1BDIAG1 0x03Cu
#define OL_MCP_C1TEFCON 0x040u
#define OL_MCP_C1TXQCON 0x050u /* FIFO 0 = TXQ: never written */
#define OL_MCP_FIFOCON(m) (0x050u + 12u * (m))
#define OL_MCP_FIFOSTA(m) (0x054u + 12u * (m))
#define OL_MCP_FIFOUA(m) (0x058u + 12u * (m))
#define OL_MCP_FLTCON(n) (0x1D0u + 4u * (n)) /* n = 0..7, four filters each */
#define OL_MCP_FLTOBJ(n) (0x1F0u + 8u * (n)) /* n = 0..31 */
#define OL_MCP_MASK(n) (0x1F4u + 8u * (n))
#define OL_MCP_RAM_START 0x400u
#define OL_MCP_RAM_END 0xBFFu
#define OL_MCP_OSC 0xE00u
#define OL_MCP_IOCON 0xE04u
#define OL_MCP_CRC 0xE08u
#define OL_MCP_ECCCON 0xE0Cu
#define OL_MCP_ECCSTAT 0xE10u
#define OL_MCP_DEVID 0xE14u

/* CiCON fields */
#define OL_MCP_CON_REQOP_SHIFT 24u
#define OL_MCP_CON_REQOP_MASK (7UL << 24)
#define OL_MCP_CON_OPMOD_SHIFT 21u
#define OL_MCP_CON_OPMOD_MASK (7UL << 21)
#define OL_MCP_CON_ABAT (1UL << 27)
#define OL_MCP_CON_TXBWS_MASK (0xFUL << 28)
#define OL_MCP_CON_TXQEN (1UL << 20)
#define OL_MCP_CON_STEF (1UL << 19)
#define OL_MCP_CON_SERR2LOM (1UL << 18)
#define OL_MCP_CON_ESIGM (1UL << 17)
#define OL_MCP_CON_RTXAT (1UL << 16)
#define OL_MCP_CON_BRSDIS (1UL << 12)
#define OL_MCP_CON_BUSY (1UL << 11)
#define OL_MCP_CON_WFT_T11 (3UL << 9)
#define OL_MCP_CON_WAKFIL (1UL << 8)
#define OL_MCP_CON_PXEDIS (1UL << 6)
#define OL_MCP_CON_ISOCRCEN (1UL << 5)

/*
 * The only operation modes this firmware knows. The datasheet's other
 * values (0 Normal CAN FD, 2 Internal Loopback, 5 External Loopback,
 * 6 Normal CAN 2.0, 7 Restricted Operation) are deliberately not defined.
 */
#define OL_MCP_MODE_SLEEP 1u
#define OL_MCP_MODE_LISTEN_ONLY 3u
#define OL_MCP_MODE_CONFIG 4u

/* The mode the controllers run in while the CAN domain is on. */
#define OL_MCP_RUN_MODE OL_MCP_MODE_LISTEN_ONLY

/* CiCON value written in Configuration mode before Listen Only is requested. */
#define OL_MCP_C1CON_CFG                                                                                        \
	(((uint32_t)OL_MCP_MODE_CONFIG << OL_MCP_CON_REQOP_SHIFT) | OL_MCP_CON_SERR2LOM | OL_MCP_CON_BRSDIS |   \
	 OL_MCP_CON_WFT_T11 | OL_MCP_CON_WAKFIL | OL_MCP_CON_PXEDIS | OL_MCP_CON_ISOCRCEN)

/* CiFIFOCONm fields */
#define OL_MCP_FIFO_TFNRFNIE (1UL << 0)
#define OL_MCP_FIFO_RXOVIE (1UL << 3)
#define OL_MCP_FIFO_RXTSEN (1UL << 5)
#define OL_MCP_FIFO_RTREN (1UL << 6)
#define OL_MCP_FIFO_TXEN (1UL << 7)
#define OL_MCP_FIFO_UINC (1UL << 8)
#define OL_MCP_FIFO_TXREQ (1UL << 9)
#define OL_MCP_FIFO_FRESET (1UL << 10)
#define OL_MCP_FIFO_FSIZE_SHIFT 24u
#define OL_MCP_FIFO_PLSIZE_SHIFT 29u
#define OL_MCP_PLSIZE_64 7u

/* RX FIFO: FIFO 1, 25 messages of up to 64 data bytes with time stamps.
 * RAM use: 25 x (12 + 64) = 1900 of 2048 bytes (TEF and TXQ are disabled).
 * The owner-only dev TX build (CONFIG_OL_LIGHT_TX, driftwood/docs/light-tx-dev.md) keeps 20, so
 * the TXQ fits in front of it while a signed command is sent: 4 x 72 + 20 x 76 = 1808 bytes. */
#define OL_MCP_RX_FIFO 1u
#if defined(CONFIG_OL_LIGHT_TX)
#define OL_MCP_RX_DEPTH 20u
#else
#define OL_MCP_RX_DEPTH 25u
#endif
#define OL_MCP_RX_OBJ_SIZE (12u + 64u)
#define OL_MCP_FIFO1_CFG                                                                                        \
	(((uint32_t)OL_MCP_PLSIZE_64 << OL_MCP_FIFO_PLSIZE_SHIFT) |                                            \
	 ((uint32_t)(OL_MCP_RX_DEPTH - 1u) << OL_MCP_FIFO_FSIZE_SHIFT) | OL_MCP_FIFO_RXTSEN | OL_MCP_FIFO_RXOVIE |  \
	 OL_MCP_FIFO_TFNRFNIE)

/* CiFIFOSTAm */
#define OL_MCP_FIFOSTA_TFNRFNIF (1UL << 0)
#define OL_MCP_FIFOSTA_RXOVIF (1UL << 3)

/* CiINT */
#define OL_MCP_INT_RXIF (1UL << 1)
#define OL_MCP_INT_MODIF (1UL << 3)
#define OL_MCP_INT_RXOVIF (1UL << 11)
#define OL_MCP_INT_SERRIF (1UL << 12)
#define OL_MCP_INT_CERRIF (1UL << 13)
#define OL_MCP_INT_IVMIF (1UL << 15)
#define OL_MCP_INT_FLAGS_MASK 0xFFFFUL
#define OL_MCP_INT_RXIE (1UL << 17)
#define OL_MCP_INT_MODIE (1UL << 19)
#define OL_MCP_INT_RXOVIE (1UL << 27)
#define OL_MCP_INT_SERRIE (1UL << 28)
#define OL_MCP_INT_CERRIE (1UL << 29)
#define OL_MCP_INT_IVMIE (1UL << 31)
#define OL_MCP_INT_ENABLES                                                                                      \
	(OL_MCP_INT_RXIE | OL_MCP_INT_MODIE | OL_MCP_INT_RXOVIE | OL_MCP_INT_SERRIE | OL_MCP_INT_CERRIE |       \
	 OL_MCP_INT_IVMIE)

/* CiTSCON: time base on, 1 us per tick at 40 MHz (prescaler 40). */
#define OL_MCP_TSCON_TBCEN (1UL << 16)
#define OL_MCP_TSCON_1US_40MHZ (OL_MCP_TSCON_TBCEN | 39u)

/* OSC */
#define OL_MCP_OSC_OSCRDY (1UL << 10)
#define OL_MCP_OSC_PLLEN (1UL << 0)
/* DS20006027A Register 3-1: bits 31-13, 11, 9, 7 and 1 are unimplemented and read 0. A reply
 * with any of them set (an all-ones or floating MISO) is not a controller. */
#define OL_MCP_OSC_UNIMPL 0xFFFFEA82UL

/*
 * IOCON (DS20006027A Register 3-2). Pin 9 INT0/GPIO0/XSTBY is CANn_SCTL (GPIO
 * map rev C): through Rn08 (1 k) it drives the CA-IF1051VS S pin of CH1-CH3,
 * which Rn07 (10 k to 3V3_CAN) pulls high. S high = transmitter off (silent).
 * CH4's pin 9 is not connected (its S is tied to VIO). Pin 8 INT1/GPIO1 is unused.
 *
 * Values after POR, brown-out or the RESET instruction: PM1 = PM0 = 1 (GPIO),
 * TRIS1 = TRIS0 = 1 (inputs), XSTBYEN = 0, SOF = 0, LAT1/LAT0 unknown. So a
 * controller that is unpowered, in reset or just reset leaves S to Rn07: silent.
 *
 * The firmware then drives GPIO0 high as well (ol_mcp_drv.c, drive_silent):
 *   byte 3 = SOF | PM1 | PM0  CLKO clock off (D7.5), both pins stay GPIO
 *   byte 1 = LAT0             GPIO0 latch high while the pin is still an input
 *   (read back: LAT0 = 1, TRIS0 = 1, PM0 = 1, XSTBYEN = 0)
 *   byte 0 = TRIS1            GPIO0 output (high), GPIO1 input, XSTBYEN = 0
 *   (read back: ol_mcp_iocon_drives_silent)
 * Only single-byte writes, and byte 2 (0xE06, the GPIO status bits) is never
 * written: errata DS80000789 item 5, a write that includes byte 2 clears LAT0 and
 * LAT1, which would drive S low. The write guard refuses 32-bit IOCON writes, any
 * byte-2 write, LAT0 = 0, PM0 = 0 (INT0 output) and XSTBYEN = 1 (automatic
 * standby control: drives the pin low whenever the controller is awake).
 * v1 has no way to release S (P3.8); a TX build would have to change these rules.
 */
#define OL_MCP_IOCON_INTOD (1UL << 30)
#define OL_MCP_IOCON_SOF (1UL << 29)
#define OL_MCP_IOCON_TXCANOD (1UL << 28)
#define OL_MCP_IOCON_PM1 (1UL << 25)
#define OL_MCP_IOCON_PM0 (1UL << 24)
#define OL_MCP_IOCON_GPIO1 (1UL << 17) /* pin level (status) */
#define OL_MCP_IOCON_GPIO0 (1UL << 16) /* pin level (status) */
#define OL_MCP_IOCON_LAT1 (1UL << 9)
#define OL_MCP_IOCON_LAT0 (1UL << 8)
#define OL_MCP_IOCON_XSTBYEN (1UL << 6)
#define OL_MCP_IOCON_TRIS1 (1UL << 1)
#define OL_MCP_IOCON_TRIS0 (1UL << 0)

/* The three byte writes, in the order the driver makes them. */
#define OL_MCP_IOCON_B3 ((uint8_t)((OL_MCP_IOCON_SOF | OL_MCP_IOCON_PM1 | OL_MCP_IOCON_PM0) >> 24)) /* 0x23 at 0xE07 */
#define OL_MCP_IOCON_B1 ((uint8_t)(OL_MCP_IOCON_LAT0 >> 8))                                        /* 0x01 at 0xE05 */
#define OL_MCP_IOCON_B0_DRIVE ((uint8_t)OL_MCP_IOCON_TRIS1)                                        /* 0x02 at 0xE04 */
/* Both pins back to inputs (the POR value of byte 0): S is left to Rn07. */
#define OL_MCP_IOCON_B0_INPUTS ((uint8_t)(OL_MCP_IOCON_TRIS1 | OL_MCP_IOCON_TRIS0)) /* 0x03 at 0xE04 */
/* IOCON read back once CANn_SCTL is driven silent (GPIO0 status also reads 1). */
#define OL_MCP_IOCON_SILENT                                                                                     \
	(OL_MCP_IOCON_SOF | OL_MCP_IOCON_PM1 | OL_MCP_IOCON_PM0 | OL_MCP_IOCON_LAT0 | OL_MCP_IOCON_TRIS1) /* 0x23000102 */

/* CiTREC / CiBDIAG1 */
#define OL_MCP_TREC_REC(v) ((v)&0xFFu)
#define OL_MCP_BDIAG1_EFMSGCNT(v) ((v)&0xFFFFu)

/* ---- Compile-time guarantees: no transmit configuration can be built. ---- */
OL_STATIC_ASSERT(OL_MCP_RUN_MODE == 3u, run_mode_is_listen_only);
OL_STATIC_ASSERT((OL_MCP_C1CON_CFG & OL_MCP_CON_TXQEN) == 0u, con_no_txq);
OL_STATIC_ASSERT((OL_MCP_C1CON_CFG & OL_MCP_CON_STEF) == 0u, con_no_tef);
OL_STATIC_ASSERT((OL_MCP_C1CON_CFG & OL_MCP_CON_SERR2LOM) != 0u, con_serr2lom);
OL_STATIC_ASSERT((OL_MCP_C1CON_CFG & OL_MCP_CON_RTXAT) == 0u, con_no_rtxat);
OL_STATIC_ASSERT((OL_MCP_C1CON_CFG & OL_MCP_CON_ABAT) == 0u, con_no_abat);
OL_STATIC_ASSERT(((OL_MCP_C1CON_CFG & OL_MCP_CON_REQOP_MASK) >> OL_MCP_CON_REQOP_SHIFT) == OL_MCP_MODE_CONFIG,
		 con_cfg_mode);
OL_STATIC_ASSERT((OL_MCP_FIFO1_CFG & OL_MCP_FIFO_TXEN) == 0u, fifo1_is_rx);
OL_STATIC_ASSERT((OL_MCP_FIFO1_CFG & OL_MCP_FIFO_TXREQ) == 0u, fifo1_no_txreq);
OL_STATIC_ASSERT(OL_MCP_RX_DEPTH * OL_MCP_RX_OBJ_SIZE <= OL_MCP_RAM_END - OL_MCP_RAM_START + 1u, fifo1_fits_ram);
/* CANn_SCTL: GPIO0 stays a GPIO, never XSTBY, and is only ever an output with its latch high. */
OL_STATIC_ASSERT((OL_MCP_IOCON_B3 & 0x01u) != 0u, iocon_pm0_gpio);
OL_STATIC_ASSERT((OL_MCP_IOCON_B1 & 0x01u) != 0u, iocon_lat0_high);
OL_STATIC_ASSERT((OL_MCP_IOCON_B0_DRIVE & (OL_MCP_IOCON_XSTBYEN | OL_MCP_IOCON_TRIS0)) == 0u, iocon_out_no_xstby);
OL_STATIC_ASSERT((OL_MCP_IOCON_SILENT & (OL_MCP_IOCON_PM0 | OL_MCP_IOCON_LAT0 | OL_MCP_IOCON_XSTBYEN |
					 OL_MCP_IOCON_TRIS0)) == (OL_MCP_IOCON_PM0 | OL_MCP_IOCON_LAT0),
		 iocon_silent_value);

#if defined(CONFIG_OL_LIGHT_TX)
/*
 * ---- Owner-only dev TX build (CONFIG_OL_LIGHT_TX; driftwood/docs/light-tx-dev.md) ----
 * Nothing in this block exists in the default or customer build. Everything above still holds
 * there and here: the controllers RUN in Listen Only, and ol_mcp_write_allowed / write8_allowed are
 * unchanged. A second guard (ol_mcp_tx_*_allowed) is consulted ONLY while the driver has a
 * transmit window open (ol_mcp_tx_begin .. ol_mcp_tx_end) and only for channels 1-3 (CH4's S and
 * TXD are tied high on the board: never). It additionally allows: CiCON with TXQEN / RTXAT (still
 * SERR2LOM, never STEF, ABAT, TXBWS), the Normal CAN FD mode request (never Normal CAN 2.0), CiTXQCON,
 * UINC|TXREQ or FRESET on the TXQ, message-RAM writes inside the TXQ only, and IOCON byte 1 with
 * LAT0 = 0 (S low). Byte 2 of IOCON stays refused (errata), XSTBYEN and PM0 = 0 stay refused.
 */
#define OL_MCP_MODE_NORMAL_FD 0u
#define OL_MCP_MODE_NORMAL_20 6u

#define OL_MCP_C1TXQSTA 0x054u
#define OL_MCP_C1TXQUA 0x058u

/* CiTXQCON: 4 objects of 64 data bytes, TXAT = 01 (three retransmission attempts), priority 0. */
#define OL_MCP_TXQ_DEPTH 4u
#define OL_MCP_TXQ_OBJ_SIZE (8u + 64u)
#define OL_MCP_TXQ_TXAT_3 (1UL << 21)
#define OL_MCP_TXQ_CFG                                                                                          \
	(((uint32_t)OL_MCP_PLSIZE_64 << OL_MCP_FIFO_PLSIZE_SHIFT) |                                            \
	 ((uint32_t)(OL_MCP_TXQ_DEPTH - 1u) << OL_MCP_FIFO_FSIZE_SHIFT) | OL_MCP_TXQ_TXAT_3)
/* TEF off: the TXQ is the first object area in message RAM. */
#define OL_MCP_TXQ_RAM_START OL_MCP_RAM_START
#define OL_MCP_TXQ_RAM_END (OL_MCP_RAM_START + OL_MCP_TXQ_DEPTH * OL_MCP_TXQ_OBJ_SIZE - 1u)
/* Byte 1 of CiTXQCON: UINC (bit 0) | TXREQ (bit 1) queues the object just written; FRESET (bit 2). */
#define OL_MCP_TXQ_B1_SEND 0x03u
#define OL_MCP_TXQ_B1_FRESET 0x04u

/* CiTXQSTA */
#define OL_MCP_TXQSTA_TXQNIF (1UL << 0) /* not full */
#define OL_MCP_TXQSTA_TXQEIF (1UL << 2) /* empty: everything queued has gone */
#define OL_MCP_TXQSTA_TXATIF (1UL << 4) /* attempts used up */
#define OL_MCP_TXQSTA_TXERR (1UL << 5)
#define OL_MCP_TXQSTA_TXLARB (1UL << 6)
#define OL_MCP_TXQSTA_TXABT (1UL << 7)

/* CiTREC */
#define OL_MCP_TREC_TEC(v) (((v) >> 8) & 0xFFu)
#define OL_MCP_TREC_EWARN (1UL << 16)
#define OL_MCP_TREC_TXWARN (1UL << 18)
#define OL_MCP_TREC_RXBP (1UL << 19)
#define OL_MCP_TREC_TXBP (1UL << 20)
#define OL_MCP_TREC_TXBO (1UL << 21)

/* CiCON while a command is sent: the listen-only value plus TXQEN and RTXAT, BRS allowed. */
#define OL_MCP_C1CON_TX ((OL_MCP_C1CON_CFG & ~OL_MCP_CON_BRSDIS) | OL_MCP_CON_TXQEN | OL_MCP_CON_RTXAT)

/* Transmit message object flags (T1) */
#define OL_MCP_T1_IDE (1UL << 4)
#define OL_MCP_T1_BRS (1UL << 6)
#define OL_MCP_T1_FDF (1UL << 7)

OL_STATIC_ASSERT(OL_MCP_TXQ_DEPTH * OL_MCP_TXQ_OBJ_SIZE + OL_MCP_RX_DEPTH * OL_MCP_RX_OBJ_SIZE <=
			 OL_MCP_RAM_END - OL_MCP_RAM_START + 1u,
		 tx_ram_fits);
OL_STATIC_ASSERT((OL_MCP_C1CON_TX & OL_MCP_CON_SERR2LOM) != 0u, con_tx_serr2lom);
OL_STATIC_ASSERT((OL_MCP_C1CON_TX & (OL_MCP_CON_STEF | OL_MCP_CON_ABAT | OL_MCP_CON_TXBWS_MASK)) == 0u,
		 con_tx_no_tef_abat);
OL_STATIC_ASSERT(((OL_MCP_C1CON_TX & OL_MCP_CON_REQOP_MASK) >> OL_MCP_CON_REQOP_SHIFT) == OL_MCP_MODE_CONFIG,
		 con_tx_cfg_mode);
OL_STATIC_ASSERT((OL_MCP_TXQ_CFG & (OL_MCP_FIFO_UINC | OL_MCP_FIFO_TXREQ | OL_MCP_FIFO_FRESET)) == 0u,
		 txq_cfg_no_request);

/* The extra writes allowed while a transmit window is open on channel ch (1..3 only). */
bool ol_mcp_tx_write_allowed(uint8_t ch, uint16_t addr, uint32_t value);
bool ol_mcp_tx_write8_allowed(uint8_t ch, uint16_t addr, uint8_t value);
/* A message-RAM write of n bytes at addr: whole words inside the TXQ only. */
bool ol_mcp_tx_ram_allowed(uint8_t ch, uint16_t addr, size_t n);
/* Modes a transmit window may request / read back: the three listen-only ones plus Normal FD / 2.0. */
bool ol_mcp_tx_mode_allowed(uint8_t ch, uint8_t mode);
/* DLC for a data length (classic: 0..8; FD: 0..8, 12, 16, 20, 24, 32, 48, 64), else 0xFF. */
uint8_t ol_mcp_len_to_dlc(uint8_t len, bool fd);
/* A transmit object (T0, T1, data padded to whole words). Returns its size, or 0 if the frame is invalid. */
size_t ol_mcp_build_tx(uint32_t id, bool ext, bool fd, bool brs, const uint8_t *data, uint8_t len,
		       uint8_t out[OL_MCP_TXQ_OBJ_SIZE]);
#endif /* CONFIG_OL_LIGHT_TX */

/* Two command bytes for an SPI transfer. */
void ol_mcp_cmd(uint8_t ins, uint16_t addr, uint8_t out[2]);

/* Is a 32-bit write of value to addr allowed? (the run-time TX guard) */
bool ol_mcp_write_allowed(uint16_t addr, uint32_t value);
/* Is a single-byte write allowed? (REQOP byte of CiCON, UINC byte of an RX FIFO, IOCON bytes 0, 1, 3) */
bool ol_mcp_write8_allowed(uint16_t addr, uint8_t value);

/* IOCON read back before GPIO0 is made an output: GPIO mode, no XSTBY, still an input, latch high. */
bool ol_mcp_iocon_ready_to_drive(uint32_t iocon);
/* IOCON read back while CANn_SCTL should be driven silent: GPIO mode, no XSTBY, output with
 * latch high, and the pin reads high. */
bool ol_mcp_iocon_drives_silent(uint32_t iocon);

/* Mode request byte for CiCON + 3. Only the three allowed modes are accepted (else 0xFF). */
uint8_t ol_mcp_reqop_byte(uint8_t mode);

/* Read-back check: is the operating mode one this firmware may be in? */
bool ol_mcp_opmod_is_safe(uint32_t c1con);
uint8_t ol_mcp_opmod(uint32_t c1con);

/* Bit timing */
typedef struct {
	uint32_t brp;   /* prescaler, 1.. */
	uint32_t tseg1; /* time quanta incl. propagation segment */
	uint32_t tseg2;
	uint32_t sjw;
} ol_mcp_bt_t;

/*
 * Find bit timing for bitrate at sysclk with the sample point closest to
 * sp_permille. data_phase selects the narrower CiDBTCFG field limits.
 * Returns 0 or -1 if no exact setting exists.
 */
int ol_mcp_bittiming(uint32_t sysclk_hz, uint32_t bitrate, uint32_t sp_permille, bool data_phase, ol_mcp_bt_t *bt);
uint32_t ol_mcp_btcfg_value(const ol_mcp_bt_t *bt);
uint32_t ol_mcp_tdc_value(const ol_mcp_bt_t *dbt);

/* Acceptance filters */
typedef struct {
	uint32_t id;
	uint32_t mask;   /* 1 = bit must match */
	bool ext;        /* 29-bit identifier */
	bool any_type;   /* match standard and extended frames (MIDE = 0) */
} ol_mcp_filter_t;

void ol_mcp_filter_encode(const ol_mcp_filter_t *f, uint32_t *fltobj, uint32_t *mask);
/* FLTCON byte for one filter: enabled, pointing at the RX FIFO. */
uint8_t ol_mcp_fltcon_byte(bool enable);

/* Received message object */
typedef struct {
	uint32_t id;     /* 11 or 29 bits */
	bool ext;
	bool fd;
	bool brs;
	bool rtr;
	bool esi;
	uint8_t dlc;
	uint8_t len;     /* data bytes */
	uint8_t filhit;
	uint32_t ts;     /* time stamp, 1 us ticks */
	const uint8_t *data;
} ol_can_frame_t;

uint8_t ol_mcp_dlc_to_len(uint8_t dlc, bool fd);
/* Parse an RX object read from RAM (header 12 bytes with time stamp, then data). */
void ol_mcp_parse_rx(const uint8_t *obj, ol_can_frame_t *f);

#endif /* OL_MCP2518FD_H */
