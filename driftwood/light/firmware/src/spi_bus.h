/*
 * The shared CAN-domain SPI bus (P0.04 SCK, P0.05 MOSI, P0.08 MISO): four
 * MCP2518FDs and the log flash. Chip selects are plain GPIOs driven by the
 * firmware (not by the SPI driver), so every pin can be disconnected before
 * the domain is powered down (D7.5 back-powering rule).
 */
#ifndef OL_SPI_BUS_H
#define OL_SPI_BUS_H

#include <zephyr/drivers/gpio.h>
#include <zephyr/drivers/spi.h>

int ol_spi_xfer(const struct gpio_dt_spec *cs, const struct spi_buf *tx, size_t ntx, const struct spi_buf *rx,
		size_t nrx);

#endif /* OL_SPI_BUS_H */
