/* Nova bootloader, STM32G0B1 parts (supervisor and video card). */
#include <zephyr/arch/arm/nmi.h>
#include <zephyr/drivers/hwinfo.h>
#include <zephyr/init.h>
#include <zephyr/kernel.h>
#include <string.h>

#include "bl.h"
#include "nb_stm32.h"

/* Power lost while a flash double word was written leaves it with a wrong ECC, and every read of it raises
 * an NMI. Zephyr's default handler never returns, so one such word in the slot or in the bootloader's own
 * pages would stop every start for good. Go on instead: what was read fails its signature or CRC. */
static void on_nmi(void)
{
	FLASH->ECCR |= FLASH_ECCR_ECCD; /* cleared by writing 1 */
	FLASH->ECC2R |= FLASH_ECC2R_ECCD;
}

static int nmi_init(void)
{
	z_arm_nmi_set_handler(on_nmi);
	return 0;
}
SYS_INIT(nmi_init, PRE_KERNEL_1, 0);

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
 * start counter. Needs SEC_SIZE set in the option bytes at the factory (docs/updates.md): on a board with
 * SEC_SIZE the app never starts with the area open. SEC_PROT is in FLASH_CR, which ignores writes until it
 * is unlocked. No calls in here: nothing outside this function may be fetched once the area is closed. */
static __ramfunc __attribute__((noreturn)) void secure_jump(uint32_t vtor, uint32_t sp, uint32_t pc)
{
	if (FLASH->CR & FLASH_CR_LOCK) {
		FLASH->KEYR = 0x45670123u;
		FLASH->KEYR = 0xCDEF89ABu;
	}
	while (FLASH->SR & (FLASH_SR_BSY1 | FLASH_SR_BSY2 | FLASH_SR_CFGBSY)) {
	}
	FLASH->CR |= FLASH_CR_SEC_PROT;
	__asm volatile("dsb\n\tisb" : : : "memory");
	if ((FLASH->SECR & FLASH_SECR_SEC_SIZE) && !(FLASH->CR & FLASH_CR_SEC_PROT)) {
		SCB->AIRCR = (0x5FAu << SCB_AIRCR_VECTKEY_Pos) | SCB_AIRCR_SYSRESETREQ_Msk;
		for (;;) {
		}
	}
	FLASH->CR |= FLASH_CR_LOCK; /* as after a reset; the app's flash driver unlocks it itself */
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
