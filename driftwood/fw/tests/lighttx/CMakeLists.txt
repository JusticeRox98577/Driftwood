cmake_minimum_required(VERSION 3.20.0)
find_package(Zephyr REQUIRED HINTS $ENV{ZEPHYR_BASE})
project(test_lighttx)
# The dev TX parts of lightci are compiled in only with CONFIG_OL_LIGHT_TX (the firmware's Kconfig symbol,
# not defined in this test project): set it for these sources.
target_compile_definitions(app PRIVATE CONFIG_OL_LIGHT_TX=1)
target_sources(app PRIVATE src/main.c ../../lib/lighttx/ltx.c ../../lib/lightci/light_ci.c
  ../../lib/novacmd/novacmd.c ../../lib/novacmd/sha512.c ../../lib/monocypher/monocypher.c)
target_include_directories(app PRIVATE ../../lib/lighttx/include ../../lib/lightci/include ../../lib/novacmd/include
  ../../lib/monocypher ../../../light/firmware/src/logic)
