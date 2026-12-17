/*
 * P25Q64SH 8 MB SPI NOR (U15) on the CAN-domain SPI bus, for the discovery
 * log only (CONFIG_OL_DISCOVERY_LOG, off by default). Plain JEDEC commands,
 * 24-bit addresses, 256-byte program pages, 4 KB erase sectors.
 * Only usable while the CAN domain is powered.
 */
#include <errno.h>

#include <zephyr/kernel.h>
#include <zephyr/logging/log.h>

#include "nor_flash.h"
#include "spi_bus.h"

LOG_MODULE_REGISTER(ol_nor, CONFIG_OL_LOG_LEVEL);

#define NOR_SIZE (8u * 1024u * 1024u)
#define NOR_PAGE 256u
#define NOR_SECTOR 4096u
#define CMD_WREN 0x06u
#define CMD_RDSR 0x05u
#define CMD_READ 0x03u
#define CMD_PP 0x02u
#define CMD_SE 0x20u
#define CMD_CE 0xC7u
#define CMD_RDID 0x9Fu
#define CMD_RDP 0xABu /* release from deep power-down */
#define SR_WIP 0x01u

static const struct gpio_dt_spec *nor_cs;
static ol_flash_t nor_ops;

static int cmd1(uint8_t c)
{
	struct spi_buf tx = {.buf = &c, .len = 1};

	return ol_spi_xfer(nor_cs, &tx, 1, NULL, 0);
}

static int status(uint8_t *sr)
{
	uint8_t c = CMD_RDSR;
	struct spi_buf tx = {.buf = &c, .len = 1};
	struct spi_buf rx[2] = {{.buf = NULL, .len = 1}, {.buf = sr, .len = 1}};

	return ol_spi_xfer(nor_cs, &tx, 1, rx, 2);
}

static int wait_ready(uint32_t timeout_ms)
{
	int64_t end = k_uptime_get() + timeout_ms;
	uint8_t sr = SR_WIP;
	int rc;

	do {
		rc = status(&sr);
		if (rc != 0) {
			return rc;
		}
		if ((sr & SR_WIP) == 0u) {
			return 0;
		}
		k_usleep(200);
	} while (k_uptime_get() < end);
	return -ETIMEDOUT;
}

static void addr3(uint8_t *b, uint32_t a)
{
	b[0] = (uint8_t)(a >> 16);
	b[1] = (uint8_t)(a >> 8);
	b[2] = (uint8_t)a;
}

static int nor_read(void *ctx, uint32_t off, void *dst, size_t len)
{
	uint8_t h[4] = {CMD_READ};
	struct spi_buf tx = {.buf = h, .len = sizeof(h)};
	struct spi_buf rx[2] = {{.buf = NULL, .len = sizeof(h)}, {.buf = dst, .len = len}};

	ARG_UNUSED(ctx);
	if (off >= NOR_SIZE || len > NOR_SIZE - off) {
		return -EINVAL;
	}
	addr3(h + 1, off);
	return ol_spi_xfer(nor_cs, &tx, 1, rx, 2);
}

static int nor_write(void *ctx, uint32_t off, const void *src, size_t len)
{
	const uint8_t *p = src;
	int rc;

	ARG_UNUSED(ctx);
	if (off >= NOR_SIZE || len > NOR_SIZE - off) {
		return -EINVAL;
	}
	while (len > 0u) {
		size_t n = NOR_PAGE - (off % NOR_PAGE); /* never cross a program page */
		uint8_t h[4] = {CMD_PP};
		struct spi_buf tx[2];

		if (n > len) {
			n = len;
		}
		addr3(h + 1, off);
		tx[0].buf = h;
		tx[0].len = sizeof(h);
		tx[1].buf = (void *)p;
		tx[1].len = n;
		rc = cmd1(CMD_WREN);
		rc = rc ? rc : ol_spi_xfer(nor_cs, tx, 2, NULL, 0);
		rc = rc ? rc : wait_ready(10);
		if (rc != 0) {
			return rc;
		}
		off += (uint32_t)n;
		p += n;
		len -= n;
	}
	return 0;
}

static int nor_erase(void *ctx, uint32_t off, size_t len)
{
	int rc;

	ARG_UNUSED(ctx);
	if (off % NOR_SECTOR != 0u || len % NOR_SECTOR != 0u || off >= NOR_SIZE || len > NOR_SIZE - off) {
		return -EINVAL;
	}
	for (; len > 0u; len -= NOR_SECTOR, off += NOR_SECTOR) {
		uint8_t h[4] = {CMD_SE};
		struct spi_buf tx = {.buf = h, .len = sizeof(h)};

		addr3(h + 1, off);
		rc = cmd1(CMD_WREN);
		rc = rc ? rc : ol_spi_xfer(nor_cs, &tx, 1, NULL, 0);
		rc = rc ? rc : wait_ready(500);
		if (rc != 0) {
			return rc;
		}
	}
	return 0;
}

int nor_init(const struct gpio_dt_spec *cs)
{
	uint8_t c = CMD_RDID, id[3] = {0};
	struct spi_buf tx = {.buf = &c, .len = 1};
	struct spi_buf rx[2] = {{.buf = NULL, .len = 1}, {.buf = id, .len = sizeof(id)}};
	int rc;

	nor_cs = cs;
	(void)cmd1(CMD_RDP); /* in case it was left in deep power-down */
	k_usleep(50);
	rc = ol_spi_xfer(nor_cs, &tx, 1, rx, 2);
	if (rc != 0) {
		return rc;
	}
	if ((id[0] == 0x00u && id[1] == 0x00u) || (id[0] == 0xFFu && id[1] == 0xFFu)) {
		LOG_WRN("log flash not found");
		return -ENODEV;
	}
	LOG_INF("log flash JEDEC %02x %02x %02x", id[0], id[1], id[2]);
	nor_ops.read = nor_read;
	nor_ops.write = nor_write;
	nor_ops.erase = nor_erase;
	nor_ops.ctx = NULL;
	nor_ops.size = NOR_SIZE;
	nor_ops.page_size = NOR_SECTOR;
	return 0;
}

const ol_flash_t *nor_flash(void)
{
	return nor_ops.read != NULL ? &nor_ops : NULL;
}

int nor_chip_erase_start(void)
{
	int rc = cmd1(CMD_WREN);

	return rc ? rc : cmd1(CMD_CE);
}

bool nor_busy(void)
{
	uint8_t sr = SR_WIP;

	return status(&sr) != 0 || (sr & SR_WIP) != 0u;
}
