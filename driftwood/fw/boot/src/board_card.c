/* Nova bootloader, video card (nova_card): keep the takeover off while the bootloader runs. */
#include <zephyr/init.h>
#include <zephyr/kernel.h>

#include "bl.h"
#include "nb_stm32.h"
#include "novaboot.h"

/* Before anything else: CARD_READY (PB0) low, so the relay AND gate stays off and the factory picture
 * passes straight through; both FPD-Link chips powered down (DES_PDB PA4, SER_PDB PA7 low);
 * CARD_INT_N (PC7, open drain) released. */
static int early(void)
{
	RCC->IOPENR |= RCC_IOPENR_GPIOAEN | RCC_IOPENR_GPIOBEN | RCC_IOPENR_GPIOCEN;
	GPIOB->BRR = BIT(0);
	GPIOB->MODER = (GPIOB->MODER & ~(3u << 0)) | (1u << 0);
	GPIOA->BRR = BIT(4) | BIT(7);
	GPIOA->MODER = (GPIOA->MODER & ~(3u << 8 | 3u << 14)) | (1u << 8 | 1u << 14);
	GPIOC->MODER &= ~(3u << 14);
	return 0;
}
SYS_INIT(early, EARLY, 0);

uint8_t bl_target(void)
{
	return NB_T_CARD;
}

/* The supervisor forwards the HELLO to the compute module and the answer comes back through it, so
 * give it longer than the supervisor's own window. Nothing waits on the card meanwhile: the relays
 * stay on the factory picture. */
uint32_t bl_listen_ms(void)
{
	return 1000;
}

void bl_board_recovery(void)
{
}

void bl_board_idle(uint32_t now, uint32_t *last_rx_ms)
{
	ARG_UNUSED(now);
	ARG_UNUSED(last_rx_ms); /* the supervisor powers the card down with the box */
}
