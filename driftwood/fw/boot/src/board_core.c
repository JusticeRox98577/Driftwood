/* Nova bootloader, supervisor board (nova_core): safe pins, the compute module's power, the Nova link. */
#include <zephyr/init.h>
#include <zephyr/kernel.h>

#include "bl.h"
#include "nb_stm32.h"
#include "novaboot.h"

#define QUIET_MS (10u * 60u * 1000u) /* waiting with no update and the car off: give up the rails */

/* ---- 1. before anything else ------------------------------------------------------------------- */

static int early(void)
{
	/* safe state: takeover off (VID_SEL PD0, VID_ACTIVE PD1 low), CAN transmit off (TX_EN PB3 low) */
	RCC->IOPENR |= RCC_IOPENR_GPIOBEN | RCC_IOPENR_GPIOCEN | RCC_IOPENR_GPIODEN;
	GPIOD->BRR = BIT(0) | BIT(1);
	GPIOD->MODER = (GPIOD->MODER & ~(3u << 0 | 3u << 2)) | (1u << 0 | 1u << 2);
	GPIOB->BRR = BIT(3);
	GPIOB->MODER = (GPIOB->MODER & ~(3u << 6)) | (1u << 6);

	if (nb_bkp_get(1) == NB_FLAG_RAILS_ON) {
		/* SUP_5V_OFF (PC6) low = 5 V on; EN_3V3M (PC7) high */
		GPIOC->BRR = BIT(6);
		GPIOC->BSRR = BIT(7);
		GPIOC->MODER = (GPIOC->MODER & ~(3u << 12 | 3u << 14)) | (1u << 12 | 1u << 14);
	}
	return 0;
}
SYS_INIT(early, EARLY, 0);

static void rails(bool on)
{
	if (on) {
		GPIOC->BRR = BIT(6);
		GPIOC->BSRR = BIT(7);
	} else {
		GPIOC->BSRR = BIT(6);
		GPIOC->BRR = BIT(7);
	}
	GPIOC->MODER = (GPIOC->MODER & ~(3u << 12 | 3u << 14)) | (1u << 12 | 1u << 14);
	nb_bkp_set(1, on ? NB_FLAG_RAILS_ON : 0);
}

/* The module was off: press its power button (SMARC_PWRBTN_N, PA15) for 300 ms once its supplies are up */
static void press_power(void)
{
	RCC->IOPENR |= RCC_IOPENR_GPIOAEN;
	k_msleep(100);
	bl_feed_watchdog();
	GPIOA->BRR = BIT(15);
	GPIOA->MODER = (GPIOA->MODER & ~(3u << 30)) | (1u << 30);
	k_msleep(300);
	GPIOA->BSRR = BIT(15);
	bl_feed_watchdog();
}

static bool ignition_on(void)
{
	/* SW12_DET_N (PC15) low = switched 12 V present */
	GPIOC->MODER &= ~(3u << 30);
	return !(GPIOC->IDR & BIT(15));
}

uint8_t bl_target(void)
{
	return NB_T_SUPERVISOR;
}

uint32_t bl_listen_ms(void)
{
	return NB_BOOT_LISTEN_MS;
}

void bl_board_recovery(void)
{
	bool was_on = nb_bkp_get(1) == NB_FLAG_RAILS_ON;

	/* SMARC_RST_N (PC13) released; video card held in reset (CARD_RST_N, PD3, low) */
	GPIOC->BSRR = BIT(13);
	GPIOC->MODER = (GPIOC->MODER & ~(3u << 26)) | (1u << 26);
	GPIOD->BRR = BIT(3);
	GPIOD->MODER = (GPIOD->MODER & ~(3u << 6)) | (1u << 6);
	rails(true);
	if (!was_on) {
		press_power();
	}
}

void bl_board_idle(uint32_t now, uint32_t *last_rx_ms)
{
	/* car off and nobody updating for a long time: stop draining the 12 V battery */
	if (!ignition_on() && (uint32_t)(now - *last_rx_ms) > QUIET_MS) {
		rails(false);
		while (!ignition_on()) {
			bl_feed_watchdog();
			k_msleep(200);
		}
		rails(true);
		press_power();
		*last_rx_ms = k_uptime_get_32();
	}
}
