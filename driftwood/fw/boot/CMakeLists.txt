# Nova bootloader for the supervisor (nova_core) and the video card (nova_card). Built into the boot
# partition (first 32 KB).
#   west build -b nova_core Driftwood/driftwood/fw/boot -- -DNOVA_OWNER_PUB=owner.pub -DNOVA_LEASE_PUB=lease.pub
#   west build -b nova_card Driftwood/driftwood/fw/boot -- (same keys)
# SuperNova's nRF9151 (needs the nRF Connect SDK, docs/updates.md):
#   west build --no-sysbuild -b nrf9151dk/nrf9151 Driftwood/driftwood/fw/boot -- (same keys)
# Without NOVA_OWNER_PUB / NOVA_LEASE_PUB it uses keys/dev-owner.pub and keys/dev-lease.pub, a throwaway development
# key pair you make yourself (no secret key is in this repository; CI makes a fresh pair on every run):
#   python3 fw/tools/novaboot.py keygen fw/boot/keys/dev-owner
#   python3 fw/tools/novaboot.py keygen fw/boot/keys/dev-lease
# Development only.
cmake_minimum_required(VERSION 3.20.0)
set(NOVA_FW ${CMAKE_CURRENT_SOURCE_DIR}/..)
list(APPEND BOARD_ROOT ${NOVA_FW})
list(APPEND DTS_ROOT ${NOVA_FW})
find_package(Zephyr REQUIRED HINTS $ENV{ZEPHYR_BASE})
project(nova_boot)

set(NOVA_OWNER_PUB ${CMAKE_CURRENT_SOURCE_DIR}/keys/dev-owner.pub CACHE FILEPATH "owner public key (hex)")
set(NOVA_LEASE_PUB ${CMAKE_CURRENT_SOURCE_DIR}/keys/dev-lease.pub CACHE FILEPATH "lease public key (hex)")
foreach(k ${NOVA_OWNER_PUB} ${NOVA_LEASE_PUB})
  if(NOT EXISTS ${k})
    message(FATAL_ERROR "${k} not found. Pass -DNOVA_OWNER_PUB=... -DNOVA_LEASE_PUB=..., or make a throwaway "
      "development pair: python3 fw/tools/novaboot.py keygen fw/boot/keys/dev-owner (and dev-lease)")
  endif()
endforeach()
file(READ ${NOVA_OWNER_PUB} pub)
string(STRIP "${pub}" pub)
string(LENGTH "${pub}" publen)
if(NOT publen EQUAL 64)
  message(FATAL_ERROR "${NOVA_OWNER_PUB}: expected 64 hex digits")
endif()
string(REGEX REPLACE "([0-9a-fA-F][0-9a-fA-F])" "0x\\1," pubc "${pub}")
if(NOVA_OWNER_PUB MATCHES "dev-owner")
  message(WARNING "Nova bootloader built with a throwaway DEVELOPMENT owner key: development only.")
endif()
file(WRITE ${CMAKE_CURRENT_BINARY_DIR}/owner_pub.h "static const uint8_t owner_pub[32] = {${pubc}};\n")

# The lease key signs only lease renewals and revocations (it lives on the update server).
file(READ ${NOVA_LEASE_PUB} lpub)
string(STRIP "${lpub}" lpub)
string(REGEX REPLACE "([0-9a-fA-F][0-9a-fA-F])" "0x\\1," lpubc "${lpub}")
file(APPEND ${CMAKE_CURRENT_BINARY_DIR}/owner_pub.h "static const uint8_t lease_pub[32] = {${lpubc}};\n")

# per chip: safe pins and power (board_*), and how updates arrive (link_*)
if(BOARD STREQUAL "nova_card")
  target_sources(app PRIVATE src/stm32.c src/board_card.c src/link_i2c.c)
elseif(BOARD MATCHES "nrf91")
  # SuperNova's nRF9151: the Nova link UART to the compute module (SMARC SER2)
  target_sources(app PRIVATE src/board_nrf.c src/link_uart.c)
else()
  target_sources(app PRIVATE src/stm32.c src/board_core.c src/link_uart.c)
endif()
target_sources(app PRIVATE src/main.c
  ${NOVA_FW}/lib/novaboot/novaboot.c ${NOVA_FW}/lib/monocypher/monocypher.c ${NOVA_FW}/lib/novalink/novalink.c)
# small BLAKE2b (the unrolled one is 16 KB): checking an image takes a little longer, the boot area is 32 KB
target_compile_definitions(app PRIVATE BLAKE2_NO_UNROLLING)
target_include_directories(app PRIVATE ${CMAKE_CURRENT_BINARY_DIR}
  ${NOVA_FW}/lib/novaboot/include ${NOVA_FW}/lib/monocypher ${NOVA_FW}/lib/novalink/include)
