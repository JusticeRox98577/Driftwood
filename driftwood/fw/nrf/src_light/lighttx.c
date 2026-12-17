/* Nova firmware, Light DEV TX build: signed CAN transmit on CH1-3 for the owner's own test board
 * (driftwood/docs/light-tx-dev.md). Compiled only with CONFIG_OL_LIGHT_TX (fw/nrf/light_tx.conf);
 * the default and customer Light builds have none of this and stay listen-only.
 *
 * What it does, and the safeguards it keeps:
 *   - Commands arrive in check-in answers ("tx":{"cmds":[hex]}) from boxes the owner marked "dev TX"
 *     in /admin. Each one is an "NVTX" blob signed in the owner's browser with the DEV COMMAND KEY
 *     (fw/lib/lighttx/include/ltx.h). The public key is compiled in (CONFIG_OL_LIGHT_TX_PUBKEY); the
 *     server only relays, it cannot make or change a command.
 *   - A counter above the last one used (NVS 0x24, saved BEFORE acting) and an expiry window stop replays.
 *   - Only CH1-3 (CH4 has no TX link on the board and is refused here too); the channels stay silent
 *     Listen Only and leave it only for the length of one command (can_domain_tx_*), then return.
 *   - A run stops and returns to Listen Only on bus-off, TEC >= 96 / TXWARN, or a frame not sent in
 *     50 ms; at most 200 frames and 10 s per command. Results go back at the next check-in.
 *   - Only while the car is awake and the CAN domain is already on; TX never powers it on.
 *   - Lock / unlock presets (NVS 0x25 / 0x26) are set by a signed SET_PRESET command.
 *   - Live sessions (asked for in /admin): the board polls every CONFIG_OL_LIGHT_TX_LIVE_POLL_S..60 s
 *     until the session ends (main_light.c live_fn). Their bytes are kept in NVS 0x27 ("lkb"). */
#include <errno.h>
#include <string.h>

#include <zephyr/kernel.h>
#include <zephyr/logging/log.h>

#include "app.h"
#include "light_ci.h"
#include "lighttx.h"
#include "ltx.h"

LOG_MODULE_REGISTER(nova_tx, CONFIG_OL_LOG_LEVEL);

#define NVS_TX_STATE 0x24  /* u32 last_counter */
#define NVS_TX_LOCK 0x25   /* lock preset: nrec + records */
#define NVS_TX_UNLOCK 0x26 /* unlock preset */
#define NVS_TX_LIVE 0x27   /* u32 live-session bytes, total */
#define LIVE_MAX_S 3600u
#define LIVE_SAVE_BYTES 50000u /* save the live byte count after this much (flash wear) or at the end */
#define RECENT 8u

BUILD_ASSERT(sizeof(CONFIG_OL_LIGHT_TX_PUBKEY) == 65, "CONFIG_OL_LIGHT_TX_PUBKEY must be 64 hex characters");
BUILD_ASSERT(OL_HTTP_RESP_MAX >= 2048u, "a check-in answer must hold a 712-byte command as hex");
BUILD_ASSERT(LIGHT_CI_TX_CMD_MAX == LTX_MAX_BLOB, "lightci and lighttx disagree on the command size");
BUILD_ASSERT(OL_MCP_TXF_EXT == LTX_F_EXT && OL_MCP_TXF_FD == LTX_F_FD && OL_MCP_TXF_BRS == LTX_F_BRS,
	     "frame flags are passed through unchanged");
BUILD_ASSERT(CONFIG_OL_LIGHT_TX_LIVE_POLL_S >= 10 && CONFIG_OL_LIGHT_TX_LIVE_POLL_S <= 60, "live poll 10..60 s");

/* Everything below runs on the application work queue only (check-ins, live polls, tx_work): no locks. */
static struct k_work_q *wq;
static struct k_work tx_work;
static uint8_t uid[12];
static uint8_t pub[32];
static bool key_ok;
static bool (*can_ready_fn)(void);
static uint32_t (*unix_now_fn)(void);

static uint32_t last_counter;
static uint32_t live_bytes, live_unsaved;
static uint32_t live_until_up; /* uptime s; 0 = no session */
static uint32_t poll_s = CONFIG_OL_LIGHT_TX_LIVE_POLL_S;

static uint8_t pending[LTX_MAX_BLOB];
static size_t pending_len;
static struct light_ci_tx_res results[LIGHT_CI_TX_RES_MAX];
static size_t nresults;
static uint32_t recent[RECENT]; /* counters already handled (for silent de-duplication) */
static size_t recent_next;

static struct ltx_cmd cmd; /* ~700 bytes: not on the work queue's stack */
static uint8_t preset_buf[LTX_PRESET_MAX];
static ol_mcp_txstat_t st;

static uint32_t up_s(void)
{
	return (uint32_t)(k_uptime_get() / 1000);
}

static bool seen(uint32_t counter)
{
	for (size_t i = 0; i < RECENT; i++) {
		if (recent[i] != 0u && recent[i] == counter) {
			return true;
		}
	}
	for (size_t i = 0; i < nresults; i++) {
		if (results[i].counter == counter) {
			return true;
		}
	}
	return false;
}

static void add_result(const struct ltx_result *r)
{
	if (nresults == LIGHT_CI_TX_RES_MAX) {
		memmove(&results[0], &results[1], sizeof(results[0]) * (LIGHT_CI_TX_RES_MAX - 1u));
		nresults--;
	}
	results[nresults++] = (struct light_ci_tx_res){
		.counter = r->counter, .code = r->code, .sent = r->sent, .tec = r->tec, .rec = r->rec, .flags = r->flags};
	if (r->counter != 0u) {
		recent[recent_next] = r->counter;
		recent_next = (recent_next + 1u) % RECENT;
	}
}

/* ---------------- the board side of ltx_run ---------------- */

static void st_to_res(struct ltx_result *res)
{
	res->tec = st.tec_max;
	res->rec = st.rec_max;
	if (st.busoff) {
		res->flags |= LTX_RF_BUSOFF;
	}
	if (st.passive) {
		res->flags |= LTX_RF_PASSIVE;
	}
}

static int map_rc(int rc)
{
	switch (rc) {
	case 0:
		return LTX_OK;
	case OL_MCP_EBUSOFF:
		return LTX_E_BUSOFF;
	case OL_MCP_ETEC:
		return LTX_E_TEC;
	case OL_MCP_ETXTIMEOUT:
		return LTX_E_TIMEOUT;
	case -ENODEV:
		return LTX_E_ASLEEP;
	default:
		return LTX_E_FAULT;
	}
}

static int op_begin(void *ctx, uint8_t ch, bool fd, struct ltx_result *res)
{
	int rc;

	ARG_UNUSED(ctx);
	if (ch < 1u || ch > 3u) {
		return LTX_E_CHANNEL;
	}
	rc = can_domain_tx_begin(ch, fd, &st);
	st_to_res(res);
	return map_rc(rc);
}

static int op_send(void *ctx, const struct ltx_rec *r, struct ltx_result *res)
{
	const ol_mcp_txf_t f = {.id = r->id, .flags = r->flags, .len = r->len, .data = r->data};
	int rc;

	ARG_UNUSED(ctx);
	rc = can_domain_tx_frame(r->ch, &f, &st);
	st_to_res(res);
	return map_rc(rc);
}

static int op_end(void *ctx, uint8_t ch, struct ltx_result *res)
{
	int rc;

	ARG_UNUSED(ctx);
	rc = can_domain_tx_end(ch, &st);
	st_to_res(res);
	return rc == 0 ? LTX_OK : LTX_E_FAULT; /* not proven silent: the domain is off now */
}

static void op_sleep(void *ctx, uint32_t ms)
{
	ARG_UNUSED(ctx);
	k_msleep((int32_t)ms);
}

static uint32_t op_now(void *ctx)
{
	ARG_UNUSED(ctx);
	return k_uptime_get_32();
}

static const struct ltx_ops ops = {
	.begin = op_begin, .send = op_send, .end = op_end, .sleep_ms = op_sleep, .now_ms = op_now};

/* ---------------- one command ---------------- */

static uint8_t run_cmd(struct ltx_result *res)
{
	int rc;

	if (cmd.kind == LTX_SET_PRESET) {
		const size_t n = ltx_preset_encode(&cmd, preset_buf, sizeof(preset_buf));

		if (n == 0u ||
		    store_write(cmd.preset == LTX_PRESET_LOCK ? NVS_TX_LOCK : NVS_TX_UNLOCK, preset_buf, n) < 0) {
			return LTX_E_FAULT;
		}
		res->flags |= LTX_RF_PRESET_STORED;
		LOG_INF("dev TX: %s preset stored (%u frames)", cmd.preset == LTX_PRESET_LOCK ? "lock" : "unlock",
			cmd.nrec);
		return LTX_OK;
	}
	if (cmd.kind == LTX_RUN_PRESET) {
		const int n = store_read(cmd.preset == LTX_PRESET_LOCK ? NVS_TX_LOCK : NVS_TX_UNLOCK, preset_buf,
					 sizeof(preset_buf));

		/* nvs_read returns the stored item's length, which may exceed the buffer: never parse past it */
		rc = n <= 0 ? LTX_E_PRESET_EMPTY
			    : (size_t)n > sizeof(preset_buf) ? LTX_E_FORMAT
							     : ltx_preset_decode(preset_buf, (size_t)n, &cmd);
		if (rc != LTX_OK) {
			return (uint8_t)rc;
		}
	}
	if (can_ready_fn == NULL || !can_ready_fn()) {
		return LTX_E_ASLEEP;
	}
	memset(&st, 0, sizeof(st));
	return (uint8_t)ltx_run(&cmd, &ops, res);
}

static void tx_fn(struct k_work *w)
{
	struct ltx_result res = {0};
	uint32_t now;
	int rc;

	ARG_UNUSED(w);
	if (pending_len == 0u) {
		return;
	}
	now = unix_now_fn != NULL ? unix_now_fn() : 0u;
	res.counter = ltx_peek_counter(pending, pending_len);
	rc = key_ok ? ltx_verify(pending, pending_len, pub, uid, now, last_counter, &cmd) : LTX_E_SIG;
	if (rc == LTX_OK) {
		/* the counter is used up before anything is done */
		last_counter = cmd.counter;
		if (store_write(NVS_TX_STATE, &last_counter, sizeof(last_counter)) < 0) {
			LOG_ERR("dev TX: counter not saved: command refused");
			rc = LTX_E_FAULT;
		} else {
			rc = run_cmd(&res);
		}
	}
	res.code = (uint8_t)rc;
	add_result(&res);
	pending_len = 0;
	LOG_WRN("dev TX: command %u kind %u: code %u, %u sent, TEC %u REC %u, flags 0x%02x", res.counter, cmd.kind,
		res.code, res.sent, res.tec, res.rec, res.flags);
}

/* ---------------- check-in side ---------------- */

void lighttx_init(struct k_work_q *q, const uint8_t uid_in[12], bool (*can_ready)(void), uint32_t (*unix_now)(void))
{
	wq = q;
	memcpy(uid, uid_in, sizeof(uid));
	can_ready_fn = can_ready;
	unix_now_fn = unix_now;
	k_work_init(&tx_work, tx_fn);
	if (store_read(NVS_TX_STATE, &last_counter, sizeof(last_counter)) != (int)sizeof(last_counter)) {
		last_counter = 0;
	}
	if (store_read(NVS_TX_LIVE, &live_bytes, sizeof(live_bytes)) != (int)sizeof(live_bytes)) {
		live_bytes = 0;
	}
	key_ok = ltx_parse_pubkey(CONFIG_OL_LIGHT_TX_PUBKEY, pub);
	if (!key_ok) {
		LOG_ERR("dev TX: no valid OL_LIGHT_TX_PUBKEY: every command is refused");
	}
	LOG_WRN("DEV TX BUILD: signed transmit on CAN channels 1-3 (owner test board only), last counter %u",
		last_counter);
}

void lighttx_on_reply(const struct light_ci_reply *r)
{
	size_t i, k = 0;

	if (!r->has_tx) {
		return;
	}
	/* results the server has stored */
	for (i = 0; i < nresults; i++) {
		if (results[i].counter > r->tx_ack) {
			results[k++] = results[i];
		}
	}
	nresults = k;
	/* live session */
	if (r->tx_live > 0u) {
		live_until_up = up_s() + MIN(r->tx_live, LIVE_MAX_S);
	} else if (live_until_up != 0u) {
		live_until_up = 0;
		lighttx_count_live(0); /* save the count at the end of a session */
	}
	poll_s = r->tx_poll > 0u ? CLAMP(r->tx_poll, 10u, 60u) : CONFIG_OL_LIGHT_TX_LIVE_POLL_S;
	/* a command: one at a time; one already handled is ignored without a new result */
	if (r->tx_cmd_len > 0u && pending_len == 0u && r->tx_cmd_len <= sizeof(pending)) {
		const uint32_t c = ltx_peek_counter(r->tx_cmd, r->tx_cmd_len);

		if (c != 0u && c <= last_counter && seen(c)) {
			return;
		}
		memcpy(pending, r->tx_cmd, r->tx_cmd_len);
		pending_len = r->tx_cmd_len;
	}
}

size_t lighttx_append(char *body, size_t cap, size_t len)
{
	struct light_ci_tx t = {.last = last_counter, .lkb = live_bytes / 1000u, .nres = nresults};

	memcpy(t.res, results, sizeof(results[0]) * nresults);
	return light_ci_tx_append(body, cap, len, &t);
}

void lighttx_after_post(void)
{
	if (pending_len > 0u && wq != NULL) {
		(void)k_work_submit_to_queue(wq, &tx_work);
	}
}

bool lighttx_live(void)
{
	if (live_until_up != 0u && up_s() >= live_until_up) {
		live_until_up = 0;
		lighttx_count_live(0);
	}
	return live_until_up != 0u;
}

uint32_t lighttx_poll_s(void)
{
	return poll_s;
}

void lighttx_count_live(uint32_t bytes)
{
	live_bytes += bytes;
	live_unsaved += bytes;
	if (live_unsaved > 0u && (live_unsaved >= LIVE_SAVE_BYTES || bytes == 0u)) {
		(void)store_write(NVS_TX_LIVE, &live_bytes, sizeof(live_bytes));
		live_unsaved = 0;
	}
}
