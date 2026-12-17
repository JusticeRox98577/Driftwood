/* Nova bootloader, SuperNova's nRF9151 (secure side). The Nova link to the compute module is the UART
 * on P0.26 (RX) / P0.27 (TX), SMARC SER2 (link_uart.c). Flash: 1 MB, 4 KB pages, the SPU protects it in
 * 32 KB regions.
 *
 *   0x00000  48 KB  this bootloader                     \  SPU regions 0-1: locked before the app
 *   0x0C000  16 KB  certificate, lease, counter, revoked /  starts (no read, write or execute)
 *   0x10000 896 KB  the signed image: 0x100 header area, then TF-M (secure), then the Nova firmware (NS)
 *   0xF0000  64 KB  the firmware's own settings
 *
 * Update mode: the firmware restarts on BOOT_ENTER; the Nova app says BOOT_ENTER again in this
 * bootloader's start window (or simply starts the upload: BEGIN in the window invalidates the slot). */
#include <zephyr/drivers/hwinfo.h>
#include <zephyr/init.h>
#include <zephyr/kernel.h>
#include <hal/nrf_gpio.h>
#include <hal/nrf_spu.h>
#include <string.h>

#include "bl.h"
#include "novaboot.h"

#define TX_EN_NRF NRF_GPIO_PIN_MAP(0, 10) /* half of the CAN transmit gate: off */
#define BOOT_REGIONS 2                    /* 2 x 32 KB */

static int early(void)
{
	nrf_gpio_pin_clear(TX_EN_NRF);
	nrf_gpio_cfg_output(TX_EN_NRF);
	return 0;
}
SYS_INIT(early, EARLY, 0);

uint8_t bl_target(void)
{
	return NB_T_NRF;
}

uint32_t bl_listen_ms(void)
{
	return NB_BOOT_LISTEN_MS;
}

void bl_board_recovery(void)
{
}

void bl_board_idle(uint32_t now, uint32_t *last_rx_ms)
{
	ARG_UNUSED(now);
	ARG_UNUSED(last_rx_ms); /* the supervisor powers and resets the nRF9151 */
}

uintptr_t bl_flash_base(void)
{
	return 0;
}

void bl_device_id(uint8_t uid[12])
{
	memset(uid, 0, 12);
	(void)hwinfo_get_device_id(uid, 12); /* FICR DEVICEID, 8 bytes */
}

bool bl_recovery_requested(void)
{
	return false; /* no retained flag: BOOT_ENTER arrives in the start window */
}

void bl_recovery_clear(void)
{
}

void bl_feed_watchdog(void)
{
	NRF_WDT_S->RR[0] = 0x6E524635UL; /* harmless if the watchdog isn't running */
}

/* Runs from RAM. Locking the boot area takes away even instruction fetch from it, so the code that
 * does the lock must not live there: run from flash, the next fetch after the lock faults, and so
 * does the fault handler (also in the boot area) -> lockup. Seen on the first Light board:
 * pc 0xeffffffe, xpsr exception 3, r0 = the image address. Same pattern as stm32.c's secure_jump. */
static __ramfunc __attribute__((noreturn)) void secure_jump(uint32_t vtor, uint32_t sp, uint32_t pc)
{
	SCB->VTOR = vtor;
	/* the boot area: secure, no access at all, locked until the next reset */
	for (int r = 0; r < BOOT_REGIONS; r++) {
		NRF_SPU_S->FLASHREGION[r].PERM = SPU_FLASHREGION_PERM_SECATTR_Msk | SPU_FLASHREGION_PERM_LOCK_Msk;
	}
	__DSB();
	__ISB();
	__asm volatile("msr msplim, %0\n\tmsr msp, %1\n\tcpsie i\n\tbx %2" : : "r"(0), "r"(sp), "r"(pc) : "memory");
	for (;;) {
	}
}

void bl_start(uintptr_t addr)
{
	const uint32_t *vt = (const uint32_t *)addr;
	uint32_t sp = vt[0], pc = vt[1];

	__disable_irq();
	/* Stop the Nova link UART. Its receive DMA stays armed into this bootloader's (secure) RAM, and
	 * TF-M hands UARTE0 to the non-secure side: the next byte, or line noise on the Light where the
	 * pin is open, is then a non-secure DMA write to secure RAM -> SPU violation -> TF-M halts in the
	 * SPU interrupt before the app starts (first Light board: pc in TF-M, IPSR 0x13, msp_ns 0). */
	NRF_UARTE0_S->INTENCLR = 0xFFFFFFFFu;
	NRF_UARTE0_S->TASKS_STOPRX = 1;
	NRF_UARTE0_S->TASKS_STOPTX = 1;
	for (volatile int t = 0; t < 20000 && !NRF_UARTE0_S->EVENTS_RXTO; t++) {
	}
	NRF_UARTE0_S->ENABLE = 0;
	NRF_UARTE0_S->PSEL.TXD = 0xFFFFFFFFu;
	NRF_UARTE0_S->PSEL.RXD = 0xFFFFFFFFu;
	NRF_UARTE0_S->EVENTS_RXTO = 0;
	NRF_UARTE0_S->EVENTS_ENDRX = 0;
	NRF_UARTE0_S->EVENTS_ENDTX = 0;
	for (int i = 0; i < 8; i++) {
		NVIC->ICER[i] = 0xFFFFFFFFu;
		NVIC->ICPR[i] = 0xFFFFFFFFu;
	}
	SysTick->CTRL = 0;
	secure_jump(addr, sp, pc);
}
