/* Nova firmware, Light build: what the factory shell needs from main_light.c. */
#ifndef LIGHT_MAIN_H
#define LIGHT_MAIN_H

#include <stdint.h>

#include "ol_adc.h"

int light_store_cal(const ol_cal_t *c);
const ol_cal_t *light_cal(void);
const uint8_t *light_uid(void);

#endif
