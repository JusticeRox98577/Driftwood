/* Nova link: framing and messages between the supervisor and the compute module (docs/software.md).
 *
 * Frame on the wire:  COBS( type u8 | seq u8 | len u16 LE | payload | crc16 u16 LE ) 0x00
 * CRC-16/CCITT-FALSE over type..payload. Pure C, no RTOS calls.
 */
#ifndef NOVALINK_H
#define NOVALINK_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#define NL_PROTOCOL_VERSION 1u
#define NL_MAX_PAYLOAD 512u
#define NL_HEADER_LEN 4u
#define NL_CRC_LEN 2u
/* worst case COBS overhead: one byte per 254, plus the code byte and the 0x00 delimiter */
#define NL_MAX_FRAME (NL_HEADER_LEN + NL_MAX_PAYLOAD + NL_CRC_LEN + \
		      (NL_HEADER_LEN + NL_MAX_PAYLOAD + NL_CRC_LEN) / 254u + 2u)

enum nl_type {
	NL_HELLO = 0x01,
	NL_HEARTBEAT = 0x02,
	NL_STATUS = 0x03,
	NL_CAN_FRAMES = 0x10,
	NL_CAN_FILTER = 0x11,
	NL_VEHICLE = 0x20,
	NL_CARD = 0x21,
	NL_TAP = 0x22,     /* sup->SMARC: tap discovery result (struct nl_tap) */
	NL_TAP_CTL = 0x23, /* SMARC->sup: tap control byte, passed to the card (NL_TAPC_*) */
	NL_SHUTDOWN_REQ = 0x30,
	NL_SHUTDOWN_ACK = 0x31,
	NL_TX_REQ = 0x40,    /* nRF9151 -> sup: a checked remote command: action u8, arg u16 */
	NL_TX_RESULT = 0x41, /* sup -> nRF9151: action u8, result u8 (enum nl_tx_result) */
	/* SuperNova's nRF9151 <-> compute module (its own Nova link on SMARC SER2) */
	NL_NRF_STATUS = 0x24,      /* nRF -> SMARC, every 2 s: struct nl_nrf_status */
	NL_NRF_PAIR = 0x25,        /* SMARC -> nRF: a phone's public key (32 bytes) to pair; empty = unpair all */
	NL_NRF_PAIR_RESULT = 0x26, /* nRF -> SMARC: slot i8 (-1 = full) */
	NL_NRF_COMMAND = 0x27,     /* nRF -> SMARC: a remote command arrived: action u8, result u8 (novacmd / tx) */
};

uint16_t nl_crc16(const uint8_t *data, size_t len, uint16_t crc);

/* COBS. Return the number of bytes written, or -1 if out is too small / the input is malformed.
 * cobs_encode does not append the 0x00 delimiter. */
int nl_cobs_encode(const uint8_t *in, size_t len, uint8_t *out, size_t cap);
int nl_cobs_decode(const uint8_t *in, size_t len, uint8_t *out, size_t cap);

/* Build one complete frame (including the trailing 0x00). Returns its length or -1. */
int nl_frame_encode(uint8_t type, uint8_t seq, const uint8_t *payload, size_t len,
		    uint8_t *out, size_t cap);

/* Streaming receiver: feed bytes as they arrive; a callback gets every valid frame. */
typedef void (*nl_frame_cb)(void *ctx, uint8_t type, uint8_t seq, const uint8_t *payload, size_t len);

struct nl_rx {
	uint8_t buf[NL_MAX_FRAME];
	size_t n;
	bool overflow;
	uint32_t good, bad;
	nl_frame_cb cb;
	void *ctx;
};

void nl_rx_init(struct nl_rx *rx, nl_frame_cb cb, void *ctx);
void nl_rx_push(struct nl_rx *rx, const uint8_t *data, size_t len);

/* ---- messages ---------------------------------------------------------------------------- */

struct nl_heartbeat {
	uint32_t uptime_ms;
	bool wants_nova;
	uint8_t app_state;
};

struct nl_status {
	uint8_t power_state;
	bool vid_sel;
	uint8_t reason;
	uint16_t v12_mv;
	uint8_t card_flags;
	uint8_t can_up; /* bits 0-3: the CAN controllers (buses 0-3) that are listening */
};

struct nl_can_frame {
	uint8_t bus;   /* 0-3 = the car buses, then NL_BUS_TAP_* */
	uint8_t flags; /* bit0 extended id, bit1 CAN FD, bit2 bit-rate switch */
	uint32_t id;
	uint32_t ts_ms;
	uint8_t dlc;
	uint8_t data[64];
};

struct nl_vehicle {
	uint8_t gear;
	uint16_t speed_centikmh;
	uint8_t ignition;
};

struct nl_card {
	uint8_t flags;
	uint8_t dip;
	uint32_t icc_pclk_khz;
	uint8_t icc_mode;
	uint8_t fault; /* the card's FAULT register: bit0 serdes set-up failed or lost, bit1 their I2C bus is stuck */
};

/* Tap discovery on cable #28 (video card). Live tap traffic arrives as CAN_FRAMES records with
 * bus NL_BUS_TAP_CAN (CAN frames) or NL_BUS_TAP_SERIAL (decoded serial bytes, id = line, flag NL_CANF_SERIAL). */
#define NL_BUS_TAP_CAN 4u
#define NL_BUS_TAP_SERIAL 5u
#define NL_CANF_EXT 0x01u
#define NL_CANF_FD 0x02u
#define NL_CANF_BRS 0x04u
#define NL_CANF_SERIAL 0x08u

#define NL_TAPC_RESCAN 0x01u    /* run discovery again */
#define NL_TAPC_ALL 0x02u       /* stream every frame, not only frames whose data changed */

#define NL_TAP_LEN 27u
struct nl_tap {
	uint8_t state;        /* 0 off, 1 levels, 2 timing, 3 CAN sweep, 4 live, 5 nothing found */
	uint8_t kind;         /* enum tap_kind (fw/lib/tapscan) of the best answer */
	uint8_t line;         /* 0 TAP_A, 1 TAP_B, 2 TAP_C, 3 CAN pair (B = CAN-H, C = CAN-L) */
	uint8_t flags;        /* bit0 idle high, bit1 CAN FD, bit2 LIN break seen, bit3 every frame streamed,
			       * bit4 live data was lost since the result, bit5 a CAN rate could not be set */
	uint32_t rate;        /* bit/s, or Hz for PWM */
	uint16_t mv[3];       /* resting voltage on A, B, C (clamped at about 3.3 V) */
	uint8_t confidence;   /* 0..100 */
	uint8_t line_kind[3]; /* what each line looked like on its own */
	uint32_t data_rate;   /* CAN FD data phase bit/s, 0 if none */
	uint32_t count;       /* frames (CAN) or bytes (serial) seen since the result */
	uint8_t duty_pct;     /* PWM */
};
bool nl_tap_parse(const uint8_t *p, size_t len, struct nl_tap *out);
int nl_tap_put(const struct nl_tap *m, uint8_t *p, size_t cap);

/* remote command results from the supervisor's transmit gate */
enum nl_tx_result {
	NL_TX_SENT = 0,
	NL_TX_NOT_PARKED = 1,      /* gear not P or moving */
	NL_TX_LOW_BATTERY = 2,     /* 12 V below 12.0 V (or not measured) */
	NL_TX_NOT_CONFIGURED = 3,  /* no CAN frames for this action on this car yet */
	NL_TX_NO_GATE = 4,         /* the nRF9151's half of the gate wasn't raised */
	NL_TX_NOT_FITTED = 5,      /* not a SuperNova */
	NL_TX_NO_ANSWER = 6,       /* the supervisor didn't answer (said by the nRF9151) */
};

#define NL_NRF_STATUS_LEN 31u
struct nl_nrf_status {
	uint32_t fw_version;
	uint8_t lte;          /* 0 off, 1 searching, 2 home, 3 roaming, 4 denied */
	int16_t rsrp_dbm;     /* signal; 0 = unknown */
	uint8_t gnss_fix;     /* 0 none, 1 fix */
	int32_t lat_e7, lon_e7;
	uint32_t time;        /* network time (Unix s), 0 = not yet */
	uint32_t last_checkin_age_s; /* 0xFFFFFFFF = never */
	uint32_t cmd_counter; /* last remote command counter used */
	uint8_t phones;       /* paired phones */
	uint8_t last_cmd_action, last_cmd_result;
};
int nl_nrf_status_put(const struct nl_nrf_status *m, uint8_t *p, size_t cap);
bool nl_nrf_status_parse(const uint8_t *p, size_t len, struct nl_nrf_status *out);

uint8_t nl_dlc_to_len(uint8_t dlc);

bool nl_heartbeat_parse(const uint8_t *p, size_t len, struct nl_heartbeat *out);
int nl_heartbeat_put(const struct nl_heartbeat *m, uint8_t *p, size_t cap);
int nl_status_put(const struct nl_status *m, uint8_t *p, size_t cap);
bool nl_status_parse(const uint8_t *p, size_t len, struct nl_status *out);
int nl_vehicle_put(const struct nl_vehicle *m, uint8_t *p, size_t cap);
int nl_card_put(const struct nl_card *m, uint8_t *p, size_t cap);

/* CAN batch: start with nl_can_batch_begin, add frames while they fit, read the final length. */
struct nl_can_batch {
	uint8_t *p;
	size_t cap;
	size_t len;
};
void nl_can_batch_begin(struct nl_can_batch *b, uint8_t *p, size_t cap);
bool nl_can_batch_add(struct nl_can_batch *b, const struct nl_can_frame *f);
/* Iterate a received batch: returns the number of frames decoded into out (up to max), or -1 if malformed. */
int nl_can_batch_parse(const uint8_t *p, size_t len, struct nl_can_frame *out, size_t max);

#endif
