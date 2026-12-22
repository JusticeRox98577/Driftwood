cmake_minimum_required(VERSION 3.20.0)
set(NOVA_FW ${CMAKE_CURRENT_SOURCE_DIR}/../..)
list(APPEND BOARD_ROOT ${NOVA_FW})
list(APPEND DTS_ROOT ${NOVA_FW})
find_package(Zephyr REQUIRED HINTS $ENV{ZEPHYR_BASE})
project(nova_supervisor)
target_sources(app PRIVATE
  src/main.c src/link.c src/canbus.c src/card.c src/card_bl.c src/nrf_link.c src/power_meas.c src/gear.c
  ${NOVA_FW}/lib/novalink/novalink.c
  ${NOVA_FW}/lib/safety/safety.c
  ${NOVA_FW}/lib/power/power.c
  # the Nova Light's MCP2518FD listen-only driver (its tests: light/firmware/tests/test_mcp.c)
  ${NOVA_FW}/../light/firmware/src/logic/ol_mcp_drv.c
  ${NOVA_FW}/../light/firmware/src/logic/ol_mcp2518fd.c)
target_include_directories(app PRIVATE src
  ${NOVA_FW}/../light/firmware/src/logic
  ${NOVA_FW}/lib/novalink/include ${NOVA_FW}/lib/safety/include ${NOVA_FW}/lib/power/include
  ${NOVA_FW}/lib/novaboot/include)
