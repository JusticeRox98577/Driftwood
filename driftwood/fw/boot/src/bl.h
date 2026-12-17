/* Nova bootloader: the parts that differ per chip (board_*.c, link_*.c) and the common core (main.c). */
#ifndef NOVA_BL_H
#define NOVA_BL_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <stdint.h>
#include <stddef.h>

/* board */
uint8_t bl_target(void);                              /* enum nb_target */
uint32_t bl_listen_ms(void);                          /* start-up window for tokens */
void bl_board_recovery(void);                         /* get ready to receive an update */
void bl_board_idle(uint32_t now, uint32_t *last_rx_ms);

/* link to the host */
void bl_link_start(void);
void bl_link_poll(void);                              /* calls bl_on_message for each message */
void bl_link_send(uint8_t type, const uint8_t *p, size_t len, bool is_hello);
void bl_link_flush(void);

/* chip (stm32.c, board_nrf.c) */
uintptr_t bl_flash_base(void);                        /* address flash offset 0 is mapped at */
void bl_device_id(uint8_t uid[12]);                   /* the chip's unique ID, zero-padded */
bool bl_recovery_requested(void);                     /* the app asked for update mode before resetting */
void bl_recovery_clear(void);
void bl_start(uintptr_t vtor) __attribute__((noreturn)); /* lock the boot area, start the app */

/* common */
void bl_on_message(uint8_t type, const uint8_t *p, size_t len);
void bl_feed_watchdog(void);

#endif
