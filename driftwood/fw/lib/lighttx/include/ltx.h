/* Nova Light dev TX commands ("NVTX" v1), for the owner-only dev TX build (CONFIG_OL_LIGHT_TX,
 * driftwood/docs/light-tx-dev.md). Plain C, no Zephyr: unit tested in fw/tests/lighttx.
 *
 * A command is made and signed in the owner's browser (/admin Transmit panel) with the owner's DEV
 * COMMAND KEY. The server only stores and relays the blob; the board checks the Ed25519 signature
 * against the public key compiled into the dev build (CONFIG_OL_LIGHT_TX_PUBKEY), so the server
 * cannot make or change a command.
 *
 * Blob (all integers little-endian):
 *   header, 40 bytes:
 *     0 u32 magic "NVTX" | 4 u8 ver = 1 | 5 u8 kind | 6 u8 preset | 7 u8 nrec | 8 uid[12]
 *     20 u32 counter | 24 u32 issued | 28 u32 expires | 32 u16 body_len | 34 6 x 0
 *   nrec frame records from offset 40, 12 + len bytes each:
 *     +0 u8 ch 1..3 | +1 u8 flags (bit0 EXT, bit1 FD, bit2 BRS) | +2 u8 len | +3 u8 0
 *     +4 u32 id | +8 u16 repeat 1..200 | +10 u16 period_ms 0..10000 | +12 data[len]
 *   then a 64-byte Ed25519 signature over "nova-light-tx:v1\n" followed by body[0..body_len].
 *
 * kind 1 RAW: nrec 1..8, preset 0. kind 2 RUN_PRESET: nrec 0, preset 1 (lock) or 2 (unlock).
 * kind 3 SET_PRESET: nrec 1..8, preset 1 or 2 (stored on the board, nothing sent).
 * Caps (whole command, never truncated): sum of repeat <= 200 and sum of repeat x period_ms <= 10000.
 * Channel 4 (and 0) is always refused, and so are the diagnostic addresses: 11-bit 0x700-0x7FF,
 * 29-bit 0x18DAxxxx and 0x18DBxxxx. */
#ifndef LTX_H
#define LTX_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#define LTX_MAGIC 0x5854564Eu /* "NVTX" */
#define LTX_VER 1u
#define LTX_HDR 40u
#define LTX_REC_HDR 12u
#define LTX_MAX_REC 8u
#define LTX_MAX_DATA 64u
#define LTX_SIG 64u
#define LTX_MAX_BODY (LTX_HDR + LTX_MAX_REC * (LTX_REC_HDR + LTX_MAX_DATA)) /* 648 */
#define LTX_MAX_BLOB (LTX_MAX_BODY + LTX_SIG)                               /* 712 */
#define LTX_PREFIX "nova-light-tx:v1\n"
#define LTX_PREFIX_LEN 17u

#define LTX_MAX_FRAMES 200u    /* sum of repeat */
#define LTX_MAX_PLAN_MS 10000u /* sum of repeat x period_ms, and the hard runtime limit */
#define LTX_MAX_LIFE_S 3600u   /* expires - issued */
#define LTX_CLOCK_SLACK_S 60u  /* issued may be this far ahead of the board's clock */
#define LTX_FRAME_TIMEOUT_MS 50u

/* A stored preset: nrec, then the raw records as they were in the SET_PRESET blob. */
#define LTX_PRESET_MAX (1u + LTX_MAX_BODY - LTX_HDR) /* 609 */

enum ltx_kind { LTX_RAW = 1, LTX_RUN_PRESET = 2, LTX_SET_PRESET = 3 };
enum ltx_preset { LTX_PRESET_NONE = 0, LTX_PRESET_LOCK = 1, LTX_PRESET_UNLOCK = 2 };

#define LTX_F_EXT 0x01u
#define LTX_F_FD 0x02u
#define LTX_F_BRS 0x04u

/* Result codes (reported to the server as "res" entries) */
enum ltx_code {
	LTX_OK = 0,
	LTX_E_SIG = 1,
	LTX_E_FORMAT = 2,
	LTX_E_STALE = 3,
	LTX_E_CLOCK = 4,
	LTX_E_UID = 5,
	LTX_E_ASLEEP = 6,
	LTX_E_CAP = 7,
	LTX_E_BUSOFF = 8,
	LTX_E_TEC = 9,
	LTX_E_TIMEOUT = 10,
	LTX_E_PRESET_EMPTY = 11,
	LTX_E_CHANNEL = 12,
	LTX_E_FAULT = 13,
};

/* Result flags */
#define LTX_RF_BUSOFF 0x01u
#define LTX_RF_PASSIVE 0x02u
#define LTX_RF_ABORTED 0x04u
#define LTX_RF_PRESET_STORED 0x08u

struct ltx_rec {
	uint8_t ch, flags, len;
	uint32_t id;
	uint16_t repeat, period_ms;
	uint8_t data[LTX_MAX_DATA];
};

struct ltx_cmd {
	uint8_t kind, preset, nrec;
	uint8_t uid[12];
	uint32_t counter, issued, expires;
	uint16_t body_len;
	struct ltx_rec rec[LTX_MAX_REC];
	/* the raw records (for SET_PRESET): body + LTX_HDR .. body + body_len */
	const uint8_t *raw_recs;
	size_t raw_len;
};

struct ltx_result {
	uint32_t counter;
	uint8_t code;
	uint16_t sent;
	uint8_t tec, rec, flags;
};

/* The counter of a blob (0 if it is too short to have one). */
uint32_t ltx_peek_counter(const uint8_t *blob, size_t len);

/* Header and signature-independent framing only: magic, version, lengths. LTX_OK or LTX_E_FORMAT. */
int ltx_frame_ok(const uint8_t *blob, size_t len);

/* Every check, in this order: framing (2), signature (1), uid (5), counter > last (3), clock (4),
 * then the content: kind/nrec/preset/record layout (2), channels (12), lengths/IDs/flags (2), caps (7).
 * pub = the 32-byte dev command public key; now = Unix s (0 = clock unknown). On LTX_OK c is filled. */
int ltx_verify(const uint8_t *blob, size_t len, const uint8_t pub[32], const uint8_t uid[12], uint32_t now,
	       uint32_t last_counter, struct ltx_cmd *c);

/* Content checks on records alone (also used on a loaded preset): channel (12), format (2), caps (7). */
int ltx_check_recs(const struct ltx_rec *r, uint8_t nrec);

/* Preset storage: encode the SET_PRESET command's records; decode them back into c->rec / c->nrec.
 * encode returns the length (0 if it does not fit); decode returns LTX_OK, LTX_E_PRESET_EMPTY or LTX_E_FORMAT. */
size_t ltx_preset_encode(const struct ltx_cmd *c, uint8_t *out, size_t cap);
int ltx_preset_decode(const uint8_t *p, size_t n, struct ltx_cmd *c);

/* 64 hex chars -> 32 bytes. Returns false on anything else. */
bool ltx_parse_pubkey(const char *hex, uint8_t pub[32]);

/* ---- the send plan ---- */

/* The board's side, as callbacks (the Zephyr glue drives the MCP2518FD; the tests use a fake).
 * begin/send/end return LTX_OK or a result code (8 bus-off, 9 TEC high, 10 timeout, 13 fault, ...).
 * send updates res->tec / res->rec / res->flags (bus-off, passive) as it sees them. */
struct ltx_ops {
	int (*begin)(void *ctx, uint8_t ch, struct ltx_result *res);
	int (*send)(void *ctx, const struct ltx_rec *r, struct ltx_result *res);
	int (*end)(void *ctx, uint8_t ch, struct ltx_result *res);
	void (*sleep_ms)(void *ctx, uint32_t ms);
	uint32_t (*now_ms)(void *ctx);
	void *ctx;
};

/* Sends c's records in order: each record `repeat` times with period_ms between its sends, then the
 * next record. A channel is opened (begin) when the first record for it comes up and closed (end)
 * when a record for another channel comes up, and at the end. Any error (or the hard 10 s limit) stops the run:
 * the open channel is closed and the result carries the code and LTX_RF_ABORTED. res->sent counts
 * frames actually sent. Returns res->code. */
int ltx_run(const struct ltx_cmd *c, const struct ltx_ops *ops, struct ltx_result *res);

#endif
