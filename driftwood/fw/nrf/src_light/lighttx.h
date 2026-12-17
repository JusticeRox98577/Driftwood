/* Nova firmware, Light DEV TX build (lighttx.c, driftwood/docs/light-tx-dev.md).
 * Owner-only: compiled only with CONFIG_OL_LIGHT_TX (fw/nrf/light_tx.conf). */
#ifndef LIGHTTX_H
#define LIGHTTX_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <zephyr/kernel.h>

#include "light_ci.h"

/* can_ready: car AWAKE with the CAN domain powered (TX never powers it on). unix_now: 0 = unknown. */
void lighttx_init(struct k_work_q *q, const uint8_t uid[12], bool (*can_ready)(void), uint32_t (*unix_now)(void));
/* A parsed check-in answer: acks, live session, and at most one command to run after the connection. */
void lighttx_on_reply(const struct light_ci_reply *r);
/* Appends "txb"/"tx" (last counter, live kB, pending results) to a check-in body. 0 if it does not fit. */
size_t lighttx_append(char *body, size_t cap, size_t len);
/* After transport_close: queue the received command (its own work item on the application queue). */
void lighttx_after_post(void);
/* A live session is running (the server asked for one and its time has not run out). */
bool lighttx_live(void);
uint32_t lighttx_poll_s(void);
/* Bytes moved by a live poll (also counted in the normal data budget by the caller). */
void lighttx_count_live(uint32_t bytes);

#endif
