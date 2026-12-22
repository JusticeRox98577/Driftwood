cmake_minimum_required(VERSION 3.20.0)
set(NOVA_FW ${CMAKE_CURRENT_SOURCE_DIR}/../..)
list(APPEND BOARD_ROOT ${NOVA_FW})
list(APPEND DTS_ROOT ${NOVA_FW})
find_package(Zephyr REQUIRED HINTS $ENV{ZEPHYR_BASE})
project(nova_card)
target_sources(app PRIVATE src/main.c src/serdes.c src/target.c src/tap.c
	${NOVA_FW}/lib/tapscan/tapscan.c ${NOVA_FW}/lib/novalink/novalink.c ${NOVA_FW}/lib/wake/wake.c
	${NOVA_FW}/lib/takeover/takeover.c)
target_include_directories(app PRIVATE src ${NOVA_FW}/lib/tapscan/include ${NOVA_FW}/lib/novalink/include
	${NOVA_FW}/lib/wake/include ${NOVA_FW}/lib/takeover/include)
