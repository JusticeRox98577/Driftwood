/* Nova firmware, Light research build (research.c, docs/light-research.md). */
#ifndef RESEARCH_H
#define RESEARCH_H

#include <stdint.h>
#include <zephyr/kernel.h>

#include "light_ci.h"

void research_init(struct k_work_q *q);
/* The research block of a check-in answer: bit rates set by the owner, a capture to send. */
void research_apply(const struct light_ci_reply *r, uint32_t unix_now);
/* While the car is awake (CAN on): the ID map, and the next part of a capture. Returns the bytes moved. */
uint32_t research_upload(int wdt_ci, const uint8_t uid[12]);

#endif
