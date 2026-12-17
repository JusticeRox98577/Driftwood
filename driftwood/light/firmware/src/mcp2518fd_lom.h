/*
 * MCP2518FD in Listen Only mode on the shared CAN-domain SPI bus. The driver
 * (start, service, stop, IOCON / CANn_SCTL handling) is plain C in
 * src/logic/ol_mcp_drv.c and runs in the PC tests; this file only supplies
 * its bus: chip-select transfers, delays and log messages.
 */
#ifndef OL_MCP2518FD_LOM_H
#define OL_MCP2518FD_LOM_H

#include <zephyr/drivers/gpio.h>

#include "ol_mcp_drv.h"

/* Bus for the controller whose chip select is cs (cs must outlive the bus). */
void ol_mcp_bus_init(ol_mcp_bus_t *bus, const struct gpio_dt_spec *cs);

#endif /* OL_MCP2518FD_LOM_H */
