/* STM32G0 pieces shared by the bootloader and the apps: flags that survive a reset (TAMP backup
 * registers) and starting the app. Direct register access, so it also works before drivers start. */
#ifndef NB_STM32_H
#define NB_STM32_H

#include <stdbool.h>
#include <stdint.h>
#include <soc.h>

#define NB_FLAG_RECOVERY 0x4E4F5642u /* BKP0R "NOVB": the app asks the bootloader to wait for an update */
#define NB_FLAG_RAILS_ON 0x50575231u /* BKP1R "PWR1": the 5 V / 3V3M rails were on; keep them on */

static inline void nb_bkp_enable(void)
{
	RCC->APBENR1 |= RCC_APBENR1_PWREN | RCC_APBENR1_RTCAPBEN;
	(void)RCC->APBENR1;
	PWR->CR1 |= PWR_CR1_DBP; /* backup registers writable */
}

static inline uint32_t nb_bkp_get(int n)
{
	nb_bkp_enable(); /* without its clock the TAMP block reads 0 */
	return (&TAMP->BKP0R)[n];
}

static inline void nb_bkp_set(int n, uint32_t v)
{
	nb_bkp_enable();
	(&TAMP->BKP0R)[n] = v;
}

/* Start the app whose vector table is at addr. Never returns. */
static inline void nb_start_app(uint32_t addr)
{
	const uint32_t *vt = (const uint32_t *)addr;

	__disable_irq();
	SysTick->CTRL = 0;
	NVIC->ICER[0] = 0xFFFFFFFFu;
	NVIC->ICPR[0] = 0xFFFFFFFFu;
	SCB->VTOR = addr;
	__set_MSP(vt[0]);
	__enable_irq();
	((void (*)(void))vt[1])();
	for (;;) {
	}
}

#endif
