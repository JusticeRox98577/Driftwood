/* The bootloader's waiting loop (fw/boot/src/main.c, compiled as it is) with simulated time, flash and link:
 * when it gives an upload up, and when it starts the installed firmware again. The Nova app keeps sending 10
 * heartbeats a second to a chip that is in its bootloader; none of these times may depend on them. */
#include <setjmp.h>
#include <stdio.h>
#include <string.h>

#include "monocypher.h"

#define main boot_main
#include "../src/main.c"
#undef main

#define CODE 4096u
#define HEARTBEAT 0x02 /* NL_HEARTBEAT */

enum end { APP_STARTED = 1, TIME_UP, HOST_DONE };

const struct device host_flash;
static uint8_t mem[128 * 1024], img[NB_HDR_AREA + CODE];
static uint32_t t, limit, hellos, off, sent, wait_ms, last_beat;
static int step, last_err;
static bool asked, beats;
static void (*host)(void);
static jmp_buf out;

uint32_t k_uptime_get_32(void)
{
	return t;
}

void k_msleep(int ms)
{
	t += (uint32_t)ms;
	if (t > limit) {
		longjmp(out, TIME_UP);
	}
}

int flash_erase(const struct device *d, uint32_t o, uint32_t n)
{
	(void)d;
	memset(mem + o, 0xFF, n);
	t += 22;
	return 0;
}

int flash_write(const struct device *d, uint32_t o, const void *p, uint32_t n)
{
	(void)d;
	memcpy(mem + o, p, n);
	return 0;
}

uintptr_t bl_flash_base(void)
{
	return (uintptr_t)mem;
}

uint8_t bl_target(void)
{
	return NB_T_SUPERVISOR;
}

uint32_t bl_listen_ms(void)
{
	return NB_BOOT_LISTEN_MS;
}

void bl_device_id(uint8_t uid[12])
{
	memset(uid, 7, 12);
}

bool bl_recovery_requested(void)
{
	return asked;
}

void bl_recovery_clear(void)
{
	asked = false;
}

void bl_start(uintptr_t vtor)
{
	(void)vtor;
	longjmp(out, APP_STARTED);
}

void bl_link_send(uint8_t type, const uint8_t *p, size_t len, bool is_hello)
{
	(void)len;
	if (is_hello) {
		hellos++;
	} else if (type == NB_BL_RESULT) {
		last_err = p[1];
	}
}

void bl_link_poll(void)
{
	static const uint8_t beat[6];

	if (beats && t - last_beat >= 100) {
		last_beat = t;
		bl_on_message(HEARTBEAT, beat, sizeof(beat));
	}
	host();
}

void bl_board_recovery(void) {}
void bl_board_idle(uint32_t now, uint32_t *last) { (void)now; (void)last; }
void bl_link_start(void) {}
void bl_link_flush(void) {}
void bl_feed_watchdog(void) {}

/* ---- hosts ---- */

static void nobody(void) {}

static void data(void)
{
	uint8_t m[4 + NB_CHUNK] = {(uint8_t)off, (uint8_t)(off >> 8)};

	memcpy(m + 4, img + NB_HDR_AREA + off, NB_CHUNK);
	bl_on_message(NB_BL_DATA, m, sizeof(m));
	off += NB_CHUNK;
}

/* begins, sends one piece, and is never heard of again */
static void killed(void)
{
	if (t >= 1000 && step == 0) {
		bl_on_message(NB_BL_BEGIN, img, NB_HDR_LEN + NB_SIG_LEN);
		data();
		hellos = 0;
		step = 1;
	}
}

/* a whole upload whose END is lost and said again after wait_ms */
static void lost_end(void)
{
	if (t < 1000) {
		return;
	}
	if (step == 0) {
		bl_on_message(NB_BL_BEGIN, img, NB_HDR_LEN + NB_SIG_LEN);
		step = 1;
	} else if (off < CODE) {
		data();
		sent = t;
	} else if (t - sent >= wait_ms) {
		bl_on_message(NB_BL_END, NULL, 0);
		longjmp(out, HOST_DONE);
	}
}

/* starts over: BOOT_ENTER and the new BEGIN are read in the same poll */
static void starts_over(void)
{
	if (t >= 1000) {
		bl_on_message(NB_BL_BEGIN, img, NB_HDR_LEN + NB_SIG_LEN);
		data();
		bl_on_message(NB_BOOT_ENTER, (const uint8_t[]){NB_T_SUPERVISOR}, 1);
		off = 0;
		bl_on_message(NB_BL_BEGIN, img, NB_HDR_LEN + NB_SIG_LEN);
		step = 1;
		host = lost_end;
	}
}

/* ---- */

static int failed;

static enum end boot(void (*h)(void), uint32_t max_ms, bool with_beats)
{
	beats = with_beats;
	host = h;
	limit = max_ms;
	t = last_beat = off = sent = hellos = 0;
	step = last_err = 0;
	asked = true;
	memset(&sess, 0, sizeof(sess));
	last_rx_ms = 0;
	enter_req = false;
	memset(mem, 0xFF, sizeof(mem));
	memcpy(mem + SLOT_OFF, img, sizeof(img));
	switch (setjmp(out)) {
	case 0:
		(void)boot_main();
		return TIME_UP; /* it never returns */
	case APP_STARTED:
		return APP_STARTED;
	case HOST_DONE:
		return HOST_DONE;
	default:
		return TIME_UP;
	}
}

static void run(const char *what, void (*h)(void), uint32_t max_ms, enum end want, bool want_hellos)
{
	for (int b = 0; b < 2; b++) {
		const enum end end = boot(h, max_ms, b);
		const bool ok = end == want && last_err == 0 && (!want_hellos || hellos > 0);

		failed += !ok;
		printf("%-4s %s, %s heartbeats: %s after %u s, error %d, %u HELLOs\n", ok ? "ok" : "FAIL", what,
		       b ? "with" : "no", end == APP_STARTED ? "firmware started" : end == TIME_UP ? "still waiting" : "host done",
		       (unsigned)(t / 1000), last_err, (unsigned)hellos);
	}
}

int main(void)
{
	uint8_t seed[32] = {1}, secret[64], digest[64];
	struct nb_header h = {.target = NB_T_SUPERVISOR, .version = 1, .size = CODE};

	crypto_eddsa_key_pair(secret, owner_pub, seed);
	memset(img, 0xFF, NB_HDR_AREA);
	nb_header_write(&h, img);
	for (uint32_t i = 0; i < CODE; i++) {
		img[NB_HDR_AREA + i] = (uint8_t)(i * 7);
	}
	nb_digest(img, img + NB_HDR_AREA, CODE, digest);
	crypto_eddsa_sign(img + NB_HDR_LEN, secret, digest, sizeof(digest));

	run("asked for an update that never comes", nobody, 10 * 60000, APP_STARTED, true);
	run("upload cut off", killed, 5 * 60000, TIME_UP, true);
	wait_ms = 10000;
	run("lost END, novaboot.py", lost_end, 5 * 60000, HOST_DONE, false);
	wait_ms = 80000;
	run("lost END, the Nova app's last try", lost_end, 5 * 60000, HOST_DONE, false);
	wait_ms = 10;
	run("BOOT_ENTER and BEGIN together", starts_over, 5 * 60000, HOST_DONE, false);
	printf("%s\n", failed ? "FAILED" : "all passed");
	return failed != 0;
}
