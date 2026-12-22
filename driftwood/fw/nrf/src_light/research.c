/* Nova firmware, Light research build (docs/light-research.md): mapping the car's CAN networks from
 * the owner's own research board. Built only with CONFIG_OL_RESEARCH (light_research.conf).
 *
 *   ID map + log filter    fw/lib/lightres, fed by the CAN hooks in light/firmware/src/can_domain.c
 *   Bit rates              every 5 s while CAN is on, each channel that only sees errors tries the next
 *                          rate (listen-only); the owner can fix a channel's rate in /admin
 *   Capture                when the owner clicks Capture in /admin, the next check-in freezes the log
 *                          and the last CAPTURE_SECTORS (4 KB each) go up over LTE, a part per check-in
 *                          while the car is awake; then logging carries on
 *   ID map upload          at every awake check-in
 *
 * Nothing here transmits on a car bus: the channels stay listen-only (the CAN driver's own guards). */
#include <stdio.h>
#include <string.h>

#include <app_version.h>
#include <zephyr/kernel.h>
#include <zephyr/logging/log.h>
#include <zephyr/task_wdt/task_wdt.h>

#include "app.h"
#include "light_ci.h"
#include "lightres.h"
#include "research.h"

LOG_MODULE_REGISTER(nova_research, CONFIG_OL_LOG_LEVEL);

#define NVS_RESEARCH 0x22
#define CAPTURE_SECTORS 512u        /* 2 MB: the last minutes before the capture */
#define SECTORS_PER_CHECKIN 128u    /* 512 KB a check-in */
#define BAUD_WINDOW_S 5
#define SECTOR 4096u

static struct lr_map map;
static struct lr_baud baud[4];
static uint32_t win_f[4], win_e[4];
static bool retry[4]; /* the last rate change failed: again at the next window */
static bool frozen;

static struct {
	bool active;
	bool meta_sent;
	uint32_t id;
	uint32_t total;
	int32_t next_back; /* the next sector to send, counted back from the newest (oldest first) */
	uint32_t seq;      /* the newest sector's sequence when frozen */
	uint32_t unix_at, up_at;
	uint8_t fails; /* 4xx answers in a row */
} cap;
static uint32_t done_capture; /* the last capture sent in full (kept across restarts) */

/* one buffer for the ID map block and the 4 KB log sectors (RAM is tight) */
static uint8_t buf[LR_STATS_HDR + LR_MAX_IDS * LR_STATS_REC];
static uint8_t rxb[2048];

static struct k_work_q *wq;
static struct k_work_delayable baud_work;

static bool on_frame(uint8_t ch, const ol_can_frame_t *f)
{
	const bool log = lr_frame(&map, ch, f->id, f->ext, f->fd, f->brs, f->dlc, f->data, f->len, k_uptime_get_32());

	return log && !frozen;
}

static void on_errors(uint8_t ch, uint32_t n)
{
	lr_errors(&map, ch, n);
}

static void set_rate(int i)
{
	const struct lr_rate *r = &lr_rates[baud[i].idx];

	retry[i] = can_domain_set_rate((uint8_t)(i + 1), r->nominal, r->data) != 0;
	win_f[i] = map.frames[i];
	win_e[i] = map.errors[i];
}

static void baud_fn(struct k_work *w)
{
	ARG_UNUSED(w);
	if (can_domain_is_on()) {
		for (int i = 0; i < 4; i++) {
			const uint32_t df = map.frames[i] - win_f[i], de = map.errors[i] - win_e[i];

			win_f[i] = map.frames[i];
			win_e[i] = map.errors[i];
			if (retry[i]) {
				set_rate(i);
				continue;
			}
			if (lr_baud_step(&baud[i], df, de) == LR_BAUD_NEXT) {
				LOG_INF("CAN%d: %u errors, %u frames: trying %u / %u bit/s", i + 1, de, df,
					lr_rates[baud[i].idx].nominal, lr_rates[baud[i].idx].data);
				set_rate(i);
			}
		}
	}
	(void)k_work_reschedule_for_queue(wq, &baud_work, K_SECONDS(BAUD_WINDOW_S));
}

void research_init(struct k_work_q *q)
{
	wq = q;
	lr_init(&map);
	memset(baud, 0, sizeof(baud)); /* lr_rates[0] = the build's default rate */
	if (store_read(NVS_RESEARCH, &done_capture, sizeof(done_capture)) != (int)sizeof(done_capture)) {
		done_capture = 0;
	}
	can_domain_set_research_hooks(on_frame, on_errors);
	k_work_init_delayable(&baud_work, baud_fn);
	(void)k_work_reschedule_for_queue(wq, &baud_work, K_SECONDS(BAUD_WINDOW_S));
	LOG_INF("research build: ID map, log filter, bit rate detection; last capture sent %u", done_capture);
}

/* Give the capture up: log again. */
static void capture_drop(const char *why)
{
	if (cap.active) {
		LOG_WRN("capture %u dropped (%s); logging again", cap.id, why);
	}
	cap.active = false;
	frozen = false;
}

void research_apply(const struct light_ci_reply *r, uint32_t unix_now)
{
	if (!r->research) {
		capture_drop("no research board any more");
		return;
	}
	for (int i = 0; i < 4; i++) {
		const int8_t want = r->rates[i];

		if (want >= 0 && want < (int8_t)LR_RATES) {
			if (!baud[i].fixed || baud[i].idx != (uint8_t)want) {
				baud[i].fixed = true;
				baud[i].idx = (uint8_t)want;
				set_rate(i);
			}
		} else if (baud[i].fixed) {
			baud[i].fixed = false; /* back to detection */
		}
	}
	if (r->capture > done_capture && !cap.active) {
		const uint32_t seq = can_domain_log_seq();

		if (seq == 0u) {
			return; /* CAN is off or the log isn't running yet: start at a later check-in */
		}
		memset(&cap, 0, sizeof(cap));
		cap.active = true;
		cap.id = r->capture;
		cap.seq = seq;
		cap.total = MIN(CAPTURE_SECTORS, seq);
		cap.next_back = (int32_t)cap.total - 1;
		cap.unix_at = unix_now;
		cap.up_at = (uint32_t)(k_uptime_get() / 1000);
		frozen = true;
		LOG_INF("capture %u: %u sectors frozen, uploading while the car is awake", cap.id, cap.total);
	}
}

#define DROP_FAILS 5u /* 4xx answers in a row that end a capture */

/* 0 = stored (HTTP 200); > 0 = the server's other HTTP status; < 0 = no answer. */
static int post(const uint8_t uid[12], const char *kind, uint32_t capture, uint32_t seq, const uint8_t *body,
		size_t len, uint32_t *bytes)
{
	char path[128], head[320], uidh[25];
	ol_http_resp_t resp;
	size_t hl, rx_len = 0;
	int rc;

	for (int i = 0; i < 12; i++) {
		snprintf(&uidh[2 * i], 3, "%02x", uid[i]);
	}
	snprintf(path, sizeof(path), "/api/box/research?uid=%s&kind=%s&capture=%u&seq=%u", uidh, kind, capture, seq);
	hl = light_ci_post_head(head, sizeof(head), CONFIG_OL_API_HOST, path, APP_VERSION_STRING, len, false);
	if (hl == 0u) {
		return -ENOMEM;
	}
	rc = transport_exchange(head, hl, body, len, rxb, sizeof(rxb), &resp, &rx_len);
	*bytes += (uint32_t)(hl + len + rx_len);
	if (rc != 0) {
		return rc;
	}
	if (resp.status != 200) {
		LOG_WRN("research upload %s: HTTP %d", kind, resp.status);
		return resp.status;
	}
	return 0;
}

/* A part of the capture: true if stored. The server refusing it for good (4xx) ends the capture, so the
 * log isn't frozen for ever; no answer, 429 and 5xx: the same part again at the next check-in. */
static bool post_capture(const uint8_t uid[12], const char *kind, uint32_t seq, const uint8_t *body, size_t len,
			 uint32_t *bytes)
{
	const int rc = post(uid, kind, cap.id, seq, body, len, bytes);

	if (rc == 0) {
		cap.fails = 0;
		return true;
	}
	if (rc == 403 || rc == 409) {
		capture_drop("the server doesn't expect it"); /* asked for again: starts over with its meta */
	} else if (rc >= 400 && rc < 500 && rc != 429 && ++cap.fails >= DROP_FAILS) {
		/* never this one again: the server asks with a new number */
		done_capture = cap.id;
		(void)store_write(NVS_RESEARCH, &done_capture, sizeof(done_capture));
		capture_drop("refused by the server");
	}
	return false;
}

uint32_t research_upload(int wdt_ci, const uint8_t uid[12])
{
	uint32_t bytes = 0;
	size_t n;

	if (!can_domain_is_on() || transport_open() != 0) {
		return 0;
	}
	/* the ID map */
	n = lr_stats(&map, buf, sizeof(buf));
	if (n > 0u && post(uid, "stats", 0, 0, buf, n, &bytes) != 0) {
		goto out;
	}
	if (!cap.active) {
		goto out;
	}
	if (!cap.meta_sent) {
		int m = snprintf((char *)buf, sizeof(buf),
				 "{\"capture\":%u,\"unix\":%u,\"up\":%u,\"seq\":%u,\"sectors\":%u,\"rates\":[%u,%u,%u,%u],"
				 "\"fixed\":[%d,%d,%d,%d],\"fw\":\"%s\"}",
				 cap.id, cap.unix_at, cap.up_at, cap.seq, cap.total, baud[0].idx, baud[1].idx, baud[2].idx,
				 baud[3].idx, baud[0].fixed, baud[1].fixed, baud[2].fixed, baud[3].fixed, APP_VERSION_STRING);

		if (!post_capture(uid, "meta", 0, buf, (size_t)m, &bytes)) {
			goto out;
		}
		cap.meta_sent = true;
	}
	for (uint32_t k = 0; k < SECTORS_PER_CHECKIN && cap.next_back >= 0; k++) {
		uint32_t seq = 0;
		int rc = can_domain_log_sector((uint32_t)cap.next_back, buf, sizeof(buf), &seq);

		if (wdt_ci >= 0) {
			(void)task_wdt_feed(wdt_ci);
		}
		if (rc == -ENOENT) {
			cap.next_back--; /* never written (a new log), or not this round's: nothing to send */
			continue;
		}
		if (rc < 0 || !post_capture(uid, "log", seq, buf, SECTOR, &bytes)) {
			goto out; /* the same sector again at the next check-in */
		}
		cap.next_back--;
	}
	if (cap.next_back < 0) {
		if (post_capture(uid, "end", 0, NULL, 0, &bytes)) {
			done_capture = cap.id;
			(void)store_write(NVS_RESEARCH, &done_capture, sizeof(done_capture));
			cap.active = false;
			frozen = false;
			LOG_INF("capture %u sent; logging again", done_capture);
		}
	}
out:
	transport_close();
	return bytes;
}
