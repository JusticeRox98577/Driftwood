/*
 * Persistent storage: NVS for settings and counters, and a raw flash
 * partition for the 12V reading ring (src/logic/ol_ring.c does the layout).
 * Both partitions are declared in pm_ol.yml (nRF Connect SDK Partition Manager).
 */
#include <errno.h>

#include <zephyr/drivers/flash.h>
#include <zephyr/fs/nvs.h>
#include <zephyr/kernel.h>
#include <zephyr/logging/log.h>
#include <zephyr/storage/flash_map.h>

#include <pm_config.h>

#include "app.h"

LOG_MODULE_REGISTER(ol_store, CONFIG_OL_LOG_LEVEL);

static struct nvs_fs nvs;
static bool nvs_ok;
static const struct flash_area *ring_fa;
static ol_flash_t ring_ops;

static int ring_read(void *ctx, uint32_t off, void *dst, size_t len)
{
	return flash_area_read((const struct flash_area *)ctx, off, dst, len);
}

static int ring_write(void *ctx, uint32_t off, const void *src, size_t len)
{
	return flash_area_write((const struct flash_area *)ctx, off, src, len);
}

static int ring_erase(void *ctx, uint32_t off, size_t len)
{
	return flash_area_erase((const struct flash_area *)ctx, off, len);
}

int store_init(void)
{
	const struct flash_area *fa;
	struct flash_pages_info info;
	int rc;

	rc = flash_area_open(PM_OL_NVS_ID, &fa);
	if (rc != 0) {
		LOG_ERR("nvs partition: %d", rc);
		return rc;
	}
	nvs.flash_device = flash_area_get_device(fa);
	if (nvs.flash_device == NULL || !device_is_ready(nvs.flash_device)) {
		flash_area_close(fa);
		return -ENODEV;
	}
	nvs.offset = fa->fa_off;
	rc = flash_get_page_info_by_offs(nvs.flash_device, nvs.offset, &info);
	if (rc != 0) {
		flash_area_close(fa);
		return rc;
	}
	nvs.sector_size = (uint16_t)info.size;
	nvs.sector_count = (uint16_t)(fa->fa_size / info.size);
	flash_area_close(fa);
	rc = nvs_mount(&nvs);
	if (rc != 0) {
		LOG_ERR("nvs mount: %d", rc);
		return rc;
	}
	nvs_ok = true;

	rc = flash_area_open(PM_OL_RING_ID, &ring_fa);
	if (rc != 0) {
		LOG_ERR("ring partition: %d", rc);
		return rc;
	}
	rc = flash_get_page_info_by_offs(flash_area_get_device(ring_fa), ring_fa->fa_off, &info);
	if (rc != 0) {
		return rc;
	}
	ring_ops.read = ring_read;
	ring_ops.write = ring_write;
	ring_ops.erase = ring_erase;
	ring_ops.ctx = (void *)ring_fa;
	ring_ops.size = (uint32_t)ring_fa->fa_size;
	ring_ops.page_size = (uint32_t)info.size;
	LOG_INF("ring: %u bytes, %u-byte pages", ring_ops.size, ring_ops.page_size);
	return 0;
}

int store_read(uint16_t id, void *data, size_t len)
{
	if (!nvs_ok) {
		return -ENODEV;
	}
	return (int)nvs_read(&nvs, id, data, len);
}

int store_write(uint16_t id, const void *data, size_t len)
{
	ssize_t rc;

	if (!nvs_ok) {
		return -ENODEV;
	}
	rc = nvs_write(&nvs, id, data, len);
	/* nvs_write returns the length written, or 0 when the stored value was already identical. */
	return rc < 0 ? (int)rc : 0;
}

int store_delete(uint16_t id)
{
	if (!nvs_ok) {
		return -ENODEV;
	}
	return nvs_delete(&nvs, id);
}

const ol_flash_t *store_ring_flash(void)
{
	return ring_fa != NULL ? &ring_ops : NULL;
}
