/* Nova Light check-ins with hardware.oceanlive.org (docs/nrf.md, "Light build").
 *
 * The same POST /api/box/checkin as SuperNova, with kind "light", the car state from the Light's
 * own 12 V state machine, and the stored 12 V readings since the last acknowledged one:
 *
 *   { "uid": "<24 hex>", "kind": "light", "fw": N, "v12": mV, "ignition": 0|1, "state": S,
 *     "rsrp": dBm, "budget": kB, "alerts": bits, "gear": 0, "speed": 0, "fix": 0, "lat": 0, "lon": 0,
 *     "phones": 0, "counter": 0, "cmd": [0, 0],
 *     "rn": [first, last], "r": [[t, mV, flags], ...] }
 *   <- { "ack": last record number stored, "t": server Unix time, "commands": [],
 *        "update": { "id": release, "v": version, "size": bytes } }   when a newer Light build is published
 *
 * Updates (docs/nrf.md): the Light downloads the signed .nova file with
 *   GET /api/updates/file/<id>, Range: bytes=<off>-<off + len - 1>   -> 206
 * into its staging area while the car is awake; the Nova bootloader installs it at the next start.
 *
 * S is ol_car_state_t (0 boot, 1 parked, 2 awake, 3 self-protect). Record times are Unix seconds,
 * or seconds since boot when flags has OL_FL_NOCLOCK (the server skips those). Plain C, no Zephyr:
 * unit tested in fw/tests/lightci. */
#ifndef LIGHT_CI_H
#define LIGHT_CI_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#include "ol_ring.h"

/* readings per request: about 22 bytes each, so a request stays under 6 kB */
#define LIGHT_CI_MAX_READINGS 200u
#define LIGHT_CI_BODY_MAX 6144u

struct light_ci_status {
	uint8_t uid[12];
	uint32_t fw;
	int32_t v12_mv;   /* last reading, 0 = none */
	bool awake;
	uint8_t state;
	int32_t rsrp_dbm; /* 0 = unknown */
	uint32_t budget_kb;
	uint8_t alerts;   /* bit n = alert code n open */
};

/* Readings stored before the clock was known in this boot (OL_FL_NOCLOCK, this boot's number, a time
 * that isn't in the future) get their Unix time and lose the flag, so the server keeps them. Older
 * boots' stay as they are: nobody knows when those were. unix_off: Unix time - seconds since boot. */
void light_ci_clock(ol_rec_t *recs, size_t n, uint8_t boot8, uint32_t up_s, int64_t unix_off);

/* The request body. recs/rns: the readings to send (rns[i] is recs[i]'s record number, ascending).
 * Returns its length, or 0 if it does not fit in cap. */
size_t light_ci_build(char *out, size_t cap, const struct light_ci_status *st, const ol_rec_t *recs,
		      const uint32_t *rns, size_t n);

#if defined(CONFIG_OL_LIGHT_TX)
#define LIGHT_CI_TX_CMD_MAX 712u /* the largest signed "NVTX" blob (fw/lib/lighttx) */
#define LIGHT_CI_TX_RES_MAX 4u

/* Dev TX build: what the request carries after the readings,
 *   "txb":1,"tx":{"last":n,"lkb":kB,"res":[[counter,code,sent,tec,rec,flags],...]} */
struct light_ci_tx_res {
	uint32_t counter;
	uint8_t code;
	uint16_t sent;
	uint8_t tec, rec, flags;
};

struct light_ci_tx {
	uint32_t last; /* last command counter used */
	uint32_t lkb;  /* live-session kB, total */
	size_t nres;
	struct light_ci_tx_res res[LIGHT_CI_TX_RES_MAX];
};

/* Appends the dev TX fields to a body made by light_ci_build (len bytes, ending in '}').
 * Returns the new length, or 0 if it does not fit (out is then unchanged). */
size_t light_ci_tx_append(char *out, size_t cap, size_t len, const struct light_ci_tx *t);
#endif

struct light_ci_reply {
	bool has_ack;
	uint32_t ack;
	bool has_time;
	uint32_t time;
	bool has_update; /* id, version and size all present */
	uint32_t update_id, update_version, update_size;
	/* research boards only: { "research": { "capture": n, "rates": [r1, r2, r3, r4] } }
	 * capture: the latest capture the owner asked for; rates: index into lr_rates, or -1 = detect */
	bool research;
	uint32_t capture;
	int8_t rates[4];
#if defined(CONFIG_OL_LIGHT_TX)
	/* owner-only dev TX build (driftwood/docs/light-tx-dev.md), boxes marked "dev TX" only:
	 * { "tx": { "ack": n, "live": s, "poll": s, "cmds": ["<hex blob>"] } }  (at most one blob used) */
	bool has_tx;
	uint32_t tx_ack;  /* highest command counter whose result the server stored */
	uint32_t tx_live; /* live session: seconds left, 0 = none */
	uint32_t tx_poll; /* live poll interval, s (0 = not given) */
	uint8_t tx_cmd[LIGHT_CI_TX_CMD_MAX];
	size_t tx_cmd_len; /* 0 = no command (or not valid hex / too long) */
#endif
};

/* The reply body (not NUL-terminated). Unknown keys are skipped. Returns false if it isn't a JSON object. */
bool light_ci_parse(const char *body, size_t len, struct light_ci_reply *r);

/* The request head of one download step (Connection: close on the last one). Returns its length or 0. */
size_t light_ci_get_head(char *out, size_t cap, const char *host, uint32_t release_id, uint32_t off, uint32_t len,
			 const char *fw_version, bool close);

/* The request head of a research upload (binary body): POST <path_query>, application/octet-stream. */
size_t light_ci_post_head(char *out, size_t cap, const char *host, const char *path_query, const char *fw_version,
			  size_t body_len, bool close);

#endif
