/* Nova bootloader, STM32G0B1 parts (supervisor and video card). */
#include <zephyr/drivers/hwinfo.h>
#include <zephyr/kernel.h>
#include <string.h>

#include "bl.h"
#include "nb_stm32.h"

uintptr_t bl_flash_base(void)
{
	return 0x08000000u;
}

void bl_device_id(uint8_t uid[12])
{
	memset(uid, 0, 12);
	(void)hwinfo_get_device_id(uid, 12); /* the STM32 96-bit unique ID */
}

bool bl_recovery_requested(void)
{
	return nb_bkp_get(0) == NB_FLAG_RECOVERY;
}

void bl_recovery_clear(void)
{
	nb_bkp_set(0, 0);
}

void bl_feed_watchdog(void)
{
	IWDG->KR = 0xAAAA; /* harmless if the watchdog isn't running */
}

/* Runs from RAM: once SEC_PROT is set, the securable area (bootloader + its pages) can't even be
 * fetched from, until the next reset. So the app can't change the certificate, the lease or the
 * start counter. Needs SEC_SIZE set in the option bytes at the factory (docs/updates.md). */
static __ramfunc __attribute__((noreturn)) void secure_jump(uint32_t vtor, uint32_t sp, uint32_t pc)
{
	FLASH->CR |= FLASH_CR_SEC_PROT;
	SCB->VTOR = vtor;
	__asm volatile("msr msp, %0\n\tbx %1" : : "r"(sp), "r"(pc) : "memory");
	for (;;) {
	}
}

void bl_start(uintptr_t addr)
{
	const uint32_t *vt = (const uint32_t *)addr;

	__disable_irq();
	SysTick->CTRL = 0;
	NVIC->ICER[0] = 0xFFFFFFFFu;
	NVIC->ICPR[0] = 0xFFFFFFFFu;
	__enable_irq();
	secure_jump(addr, vt[0], vt[1]);
}
