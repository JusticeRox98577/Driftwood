/* Just enough Zephyr to compile fw/boot/src/main.c on a PC (run_host.py). Flash layout: the STM32G0B1's. */
#pragma once
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

struct device {
	int unused;
};
extern const struct device host_flash;

#define DEVICE_DT_GET(x) (&host_flash)
#define DT_CHOSEN(x) 0
#define DT_PROP(a, b) 2048
#define DT_NODELABEL(x) x
#define DT_NODE_EXISTS(x) 0
#define FIXED_PARTITION_OFFSET(x) OFF_##x
#define FIXED_PARTITION_SIZE(x) SIZE_##x
#define OFF_slot0_partition 0xB000
#define SIZE_slot0_partition (76 * 1024)
#define OFF_bootstate_partition 0x9000
#define ARG_UNUSED(x) (void)(x)
#define ROUND_UP(a, b) (((a) + (b) - 1) / (b) * (b))
#define MIN(a, b) ((a) < (b) ? (a) : (b))

uint32_t k_uptime_get_32(void);
void k_msleep(int ms);
int flash_erase(const struct device *d, uint32_t off, uint32_t len);
int flash_write(const struct device *d, uint32_t off, const void *p, uint32_t len);
