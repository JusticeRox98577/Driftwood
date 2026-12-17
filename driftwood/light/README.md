# Nova Light (Ocean Live device v0.2)

The Nova Light as designed and ordered: the board (`hw/`, KiCad 10, JLCPCB / PCBWay order files in
`hw/fab/`), its original firmware (`firmware/`, nRF Connect SDK v3.3.5), the enclosure, and the
design, protocol, OTA and 1NCE documents. **The board is ordered: it does not change.**

The Light now runs the Nova nRF9151 firmware (`fw/nrf`, Light build: see docs/nrf.md), so it
checks in to the same server the Ocean Live app and the Nova screens use. That build reuses this
firmware's tested logic and its listen-only CAN driver. `firmware/` stays as the reference: it builds
unchanged (`west build -b nrf9151dk/nrf9151/ns light/firmware`) and its host tests pass
(`python light/firmware/tests/run_tests.py`).

Build outputs (`firmware/release/`) and KiCad's local history are not kept here.
