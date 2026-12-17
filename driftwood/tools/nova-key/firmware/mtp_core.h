// Driftwood Shell (Nova Install Key): a read-only MTP (PTP) responder with one storage holding one file.
// Pure protocol code (no USB), so it is unit-tested on a PC (../test/test_mtp.c).
#pragma once
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

// Container types and the few codes used here (PTP 1.1 / MTP 1.1).
enum { MTP_CMD = 1, MTP_DATA = 2, MTP_RESP = 3 };
enum {
    OP_GET_DEVICE_INFO = 0x1001, OP_OPEN_SESSION = 0x1002, OP_CLOSE_SESSION = 0x1003,
    OP_GET_STORAGE_IDS = 0x1004, OP_GET_STORAGE_INFO = 0x1005, OP_GET_NUM_OBJECTS = 0x1006,
    OP_GET_OBJECT_HANDLES = 0x1007, OP_GET_OBJECT_INFO = 0x1008, OP_GET_OBJECT = 0x1009,
    OP_GET_PARTIAL_OBJECT = 0x101B,
};
enum {
    RC_OK = 0x2001, RC_GENERAL_ERROR = 0x2002, RC_OPERATION_NOT_SUPPORTED = 0x2005,
    RC_INVALID_OBJECT_HANDLE = 0x2009, RC_INVALID_STORAGE_ID = 0x2008, RC_STORE_READ_ONLY = 0x200E,
    RC_INVALID_PARAMETER = 0x201D, RC_TRANSACTION_CANCELLED = 0x201F,
};
#define MTP_STORAGE_ID 0x00010001u
#define MTP_FILE_HANDLE 1u

typedef struct {
    const char *name;       // "Driftwood Setup.apk"
    const uint8_t *data;    // in flash
    uint32_t size;
    const char *date;       // "20261212T000000"
    const char *serial;     // the board's unique ID as hex
} mtp_file_t;

typedef struct {
    uint16_t code;
    uint32_t tid;
    uint32_t p[5];
    int np;
} mtp_cmd_t;

typedef struct {
    // data phase (to the host): the payload is ram[0..ram_len) or file bytes [src_off, src_off + data_len)
    bool has_data;
    uint32_t data_len;
    const uint8_t *src;
    uint8_t ram[512];
    // response phase
    uint16_t resp;
    uint32_t rp[3];
    int nrp;
} mtp_reply_t;

/** Parses a command container. False if it isn't one. */
bool mtp_parse_cmd(const uint8_t *buf, size_t len, mtp_cmd_t *out);
/** What to send back for [cmd]. */
void mtp_handle(const mtp_file_t *f, const mtp_cmd_t *cmd, mtp_reply_t *r);
/** Bytes [off, off + n) of the data container (12-byte header, then the payload). Returns how many. */
size_t mtp_data_read(const mtp_reply_t *r, const mtp_cmd_t *cmd, uint32_t off, uint8_t *dst, size_t n);
/** Total length of the data container. */
static inline uint32_t mtp_data_total(const mtp_reply_t *r) { return 12 + r->data_len; }
/** The response container. Returns its length. */
size_t mtp_resp_build(const mtp_reply_t *r, const mtp_cmd_t *cmd, uint8_t *dst);
/**
 * The Get Device Status (class request 0x67) answer, at most 12 bytes: OK, or while a cancelled transfer's bulk pipes
 * are [halted], Transaction Cancelled with the two stalled endpoints (4 bytes each) for the host to clear.
 */
size_t mtp_device_status(bool halted, uint8_t ep_in, uint8_t ep_out, uint8_t *dst);
