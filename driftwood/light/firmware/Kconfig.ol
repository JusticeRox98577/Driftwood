# The Ocean Live device options, also used by the Nova firmware's Light build (fw/nrf).
menu "Ocean Live"

config OL_VARIANT_CAN
	bool "4-channel CAN section fitted (listen only)"
	default y
	help
	  The 4-channel CAN build (hello variant 2). Off for the 12V-only build:
	  the CAN domain is then never powered at all.

config OL_DISCOVERY_LOG
	bool "Log raw CAN frames to the 8 MB SPI flash (discovery)"
	depends on OL_VARIANT_CAN
	default n
	help
	  OFF by default. Records raw frames from the owner's own car while the
	  signals are worked out (design 7.5). Only while the CAN domain is on.
	  Never uploaded: read it out over SWD. Erased after a release.

config OL_RESEARCH
	bool "Research hooks (the Nova firmware's Light research build)"
	depends on OL_DISCOVERY_LOG
	default n
	help
	  For the owner's own research board only (driftwood/docs/light-research.md): a frame
	  filter in front of the discovery log, per-channel bit rates that can change at run time, and
	  read access to the log for uploading it. Listen-only is unchanged: nothing here transmits.

config OL_LIGHT_TX
	bool "Owner-only DEV TX build: signed CAN transmit on CH1-3 (Nova firmware Light build)"
	depends on OL_VARIANT_CAN
	default n
	help
	  For the owner's own test board only (driftwood/docs/light-tx-dev.md, fw/nrf/light_tx.conf),
	  with the TX links R105/R205/R305 fitted. Commands signed with the owner's dev command key
	  (public key in OL_LIGHT_TX_PUBKEY) can transmit on CAN channels 1-3 while the car is awake;
	  CH4 never transmits. The channels stay in Listen Only and leave it only for one command.
	  Never in a customer build: with this off, no transmit code is compiled at all.

config OL_LIGHT_TX_PUBKEY
	string "Dev command public key (64 hex characters, Ed25519)"
	depends on OL_LIGHT_TX
	default ""
	help
	  The raw 32-byte Ed25519 public key of the owner's dev command key, as 64 hex characters (the
	  /admin Transmit panel's "Make a dev key" shows it). Never commit it: set it on the west command
	  line (-DCONFIG_OL_LIGHT_TX_PUBKEY=\"<hex>\") or in a local fw/nrf/light_tx_key.conf (ignored by git).
	  The build fails if OL_LIGHT_TX is on and this is not 64 hex characters.

config OL_LIGHT_TX_LIVE_POLL_S
	int "Dev TX live session: default poll interval, seconds"
	depends on OL_LIGHT_TX
	range 10 60
	default 10
	help
	  How often the board checks in while a live session from /admin runs, unless the server's
	  answer gives its own interval (clamped to 10..60 s).

config OL_FACTORY_SHELL
	bool "Factory provisioning shell over RTT"
	default n
	select SHELL
	help
	  Only for the factory image: imports the device key, ID and
	  calibration, and clears bench readings. Never in production builds.

config OL_FW_BUILD_ID
	hex "Firmware build ID (first 32 bits of the git commit)"
	default 0x0

config OL_API_HOST
	string "Server host name"
	default "api.oceanlive.org"

config OL_SEC_TAG_BASE
	int "First modem security tag for the root CA certificates"
	default 4200

config OL_KEY_ID
	hex "PSA persistent key ID of the device key"
	default 0x4F4C
	help
	  Must be in the PSA user range (0x1 - 0x3FFFFFFF).

config OL_SPI_HZ
	int "CAN-domain SPI clock, Hz"
	default 8000000

config OL_CAN1_BITRATE
	int "CH1 (EV / OBD) nominal bit rate"
	default 500000
config OL_CAN1_DATA_BITRATE
	int "CH1 CAN FD data bit rate"
	default 2000000
config OL_CAN2_BITRATE
	int "CH2 (Thermal) nominal bit rate"
	default 500000
config OL_CAN2_DATA_BITRATE
	int "CH2 CAN FD data bit rate"
	default 2000000
config OL_CAN3_BITRATE
	int "CH3 (Body) nominal bit rate"
	default 500000
config OL_CAN3_DATA_BITRATE
	int "CH3 CAN FD data bit rate"
	default 2000000
config OL_CAN4_BITRATE
	int "CH4 (Inverter) nominal bit rate"
	default 500000
config OL_CAN4_DATA_BITRATE
	int "CH4 CAN FD data bit rate"
	default 2000000

config OL_APN
	string "APN of the default PDP context (cid 0)"
	default "sensor.net"
	help
	  1NCE: setting the APN is mandatory, there is no automatic APN. SIMs
	  on the 1NCE Platform 2.0 core (1NCE Inc. orders from 2026-10-01,
	  other 1NCE entities from Q4 2026) use "sensor.net"; Platform 1.0
	  SIMs use "iot.1nce.net". No user name or password.

config OL_APN_FALLBACK
	string "Second APN, tried after a failed registration (empty = none)"
	default "iot.1nce.net"
	help
	  The APN that last registered is stored and used first. Until one has
	  registered on this device (or after 4 failed registrations in a row),
	  a check-in without registration tries the other one next, so a SIM
	  batch on the other 1NCE platform still connects.

config OL_PDN_FAMILY
	string "PDP type of the default context (AT+CGDCONT)"
	default "IP"
	help
	  "IP" = IPv4 only. 1NCE's APN page says the core network supports only
	  IPv4 and IPv4 must be used (its No-Harm page asks for IPv4v6; whether
	  an IPV4V6 request is accepted is unverified). The transport resolves
	  and connects over IPv4 either way.

config OL_NBIOT_FALLBACK
	bool "Use NB-IoT where no LTE-M cell is found (LTE-M preferred)"
	default y
	help
	  1NCE's coverage list (Oct 2026) has no LTE-M in IT, PT, GR, SK, BG,
	  HR, MT and CY, which have NB-IoT. HTTPS over NB-IoT is slower and
	  costs more energy per upload; LTE-M is always tried first.

config OL_PSM_TAU_S
	int "Requested PSM periodic TAU, seconds"
	default 86400

config OL_PSM_ACTIVE_S
	int "Requested PSM active time, seconds"
	default 0

config OL_CONNECT_TIMEOUT_S
	int "Network registration timeout per check-in, seconds"
	default 180

config OL_FIRST_CONNECT_TIMEOUT_S
	int "Registration timeout until the first registration since boot, seconds"
	default 600
	help
	  The first search after power-up may need a full scan of the US and EU
	  bands (and NB-IoT after LTE-M). Later check-ins use
	  OL_CONNECT_TIMEOUT_S. Must stay well below OL_CHECKIN_WDT_S.

config OL_LOST_REG_OFF_S
	int "Flight mode after losing registration outside a check-in, seconds"
	default 180
	help
	  With PSM granted the radio stays on between check-ins. If the
	  registration is lost (car parked out of coverage) and does not come
	  back within this time, the radio goes to flight mode (CFUN=4) until
	  the next check-in, so the modem does not keep searching on the 12V
	  battery.

config OL_MAIN_WDT_S
	int "Main watchdog channel, seconds (longer than the longest measure interval)"
	default 4500

config OL_CHECKIN_WDT_S
	int "Check-in watchdog channel, seconds"
	default 900

config OL_WQ_STACK_SIZE
	int "Application work queue stack size"
	default 6144

config OL_WQ_PRIORITY
	int "Application work queue priority"
	default 5

config OL_LOG_LEVEL
	int "Log level for the Ocean Live modules (0 off .. 4 debug)"
	default 3

endmenu
