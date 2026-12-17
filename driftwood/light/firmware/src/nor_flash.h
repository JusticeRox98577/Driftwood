/* Discovery-log SPI NOR (see nor_flash.c). */
#ifndef OL_NOR_FLASH_H
#define OL_NOR_FLASH_H

#include <zephyr/drivers/gpio.h>

#include "ol_ring.h" /* ol_flash_t */

int nor_init(const struct gpio_dt_spec *cs);
const ol_flash_t *nor_flash(void);
int nor_chip_erase_start(void);
bool nor_busy(void);

#endif /* OL_NOR_FLASH_H */
