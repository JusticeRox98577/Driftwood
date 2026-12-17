#include "mtp_core.h"
#include "usb_desc.h"
#include <string.h>

static const uint16_t OPS[] = {
    OP_GET_DEVICE_INFO, OP_OPEN_SESSION, OP_CLOSE_SESSION, OP_GET_STORAGE_IDS, OP_GET_STORAGE_INFO,
    OP_GET_NUM_OBJECTS, OP_GET_OBJECT_HANDLES, OP_GET_OBJECT_INFO, OP_GET_OBJECT, OP_GET_PARTIAL_OBJECT,
};

typedef struct { uint8_t *b; size_t n, cap; } w_t;
static void u8(w_t *w, uint8_t v) { if (w->n < w->cap) w->b[w->n] = v; w->n++; }
static void u16(w_t *w, uint16_t v) { u8(w, v & 0xFF); u8(w, v >> 8); }
static void u32(w_t *w, uint32_t v) { u16(w, v & 0xFFFF); u16(w, v >> 16); }
static void u64(w_t *w, uint64_t v) { u32(w, (uint32_t)v); u32(w, (uint32_t)(v >> 32)); }
/** PTP string: count of UTF-16 units including the terminator, then UTF-16LE; "" is a single 0. ASCII only. */
static void str(w_t *w, const char *s) {
    size_t len = s ? strlen(s) : 0;
    if (len == 0) { u8(w, 0); return; }
    if (len > 254) len = 254;
    u8(w, (uint8_t)(len + 1));
    for (size_t i = 0; i < len; i++) u16(w, (uint8_t)s[i]);
    u16(w, 0);
}
static void arr16(w_t *w, const uint16_t *a, uint32_t n) { u32(w, n); for (uint32_t i = 0; i < n; i++) u16(w, a[i]); }

bool mtp_parse_cmd(const uint8_t *b, size_t len, mtp_cmd_t *c) {
    if (len < 12) return false;
    uint32_t L = b[0] | b[1] << 8 | b[2] << 16 | (uint32_t)b[3] << 24;
    uint16_t type = b[4] | b[5] << 8;
    if (type != MTP_CMD || L < 12 || L > len || (L - 12) % 4 != 0 || L > 12 + 20) return false;
    c->code = b[6] | b[7] << 8;
    c->tid = b[8] | b[9] << 8 | b[10] << 16 | (uint32_t)b[11] << 24;
    c->np = (int)((L - 12) / 4);
    for (int i = 0; i < 5; i++) {
        const uint8_t *p = b + 12 + 4 * i;
        c->p[i] = i < c->np ? (p[0] | p[1] << 8 | p[2] << 16 | (uint32_t)p[3] << 24) : 0;
    }
    return true;
}

static void ok(mtp_reply_t *r) { r->resp = RC_OK; }

void mtp_handle(const mtp_file_t *f, const mtp_cmd_t *c, mtp_reply_t *r) {
    memset(r, 0, sizeof *r);
    w_t w = { r->ram, 0, sizeof r->ram };
    switch (c->code) {
    case OP_GET_DEVICE_INFO:
        u16(&w, 100);                       // standard version
        u32(&w, 6);                         // vendor extension: Microsoft (MTP)
        u16(&w, 100);
        str(&w, "microsoft.com: 1.0;");
        u16(&w, 0);                         // functional mode
        arr16(&w, OPS, sizeof OPS / sizeof OPS[0]);
        arr16(&w, NULL, 0);                 // events
        arr16(&w, NULL, 0);                 // device properties
        arr16(&w, NULL, 0);                 // capture formats
        { static const uint16_t fmts[] = { 0x3000 }; arr16(&w, fmts, 1); }   // playback formats: undefined (any file)
        str(&w, KEY_MANUFACTURER);
        str(&w, KEY_PRODUCT);
        str(&w, "1.0");
        str(&w, f->serial);
        r->has_data = true; ok(r);
        break;
    case OP_OPEN_SESSION:
    case OP_CLOSE_SESSION:
        ok(r);                              // one host, read-only: a new session just starts over
        break;
    case OP_GET_STORAGE_IDS:
        u32(&w, 1); u32(&w, MTP_STORAGE_ID);
        r->has_data = true; ok(r);
        break;
    case OP_GET_STORAGE_INFO:
        if (c->p[0] != MTP_STORAGE_ID) { r->resp = RC_INVALID_STORAGE_ID; break; }
        u16(&w, 0x0001);                    // fixed ROM
        u16(&w, 0x0002);                    // generic hierarchical
        u16(&w, 0x0001);                    // read-only, no deletion
        u64(&w, f->size);                   // capacity
        u64(&w, 0);                         // free bytes
        u32(&w, 0);                         // free objects
        str(&w, KEY_PRODUCT);
        str(&w, "");
        r->has_data = true; ok(r);
        break;
    case OP_GET_NUM_OBJECTS:
    case OP_GET_OBJECT_HANDLES: {
        uint32_t storage = c->p[0], format = c->p[1], parent = c->np >= 3 ? c->p[2] : 0;
        bool here = (storage == MTP_STORAGE_ID || storage == 0xFFFFFFFFu) &&
                    (format == 0 || format == 0x3000) && (parent == 0 || parent == 0xFFFFFFFFu);
        if (storage != MTP_STORAGE_ID && storage != 0xFFFFFFFFu) { r->resp = RC_INVALID_STORAGE_ID; break; }
        if (c->code == OP_GET_NUM_OBJECTS) { ok(r); r->rp[0] = here ? 1 : 0; r->nrp = 1; break; }
        u32(&w, here ? 1 : 0);
        if (here) u32(&w, MTP_FILE_HANDLE);
        r->has_data = true; ok(r);
        break;
    }
    case OP_GET_OBJECT_INFO:
        if (c->p[0] != MTP_FILE_HANDLE) { r->resp = RC_INVALID_OBJECT_HANDLE; break; }
        u32(&w, MTP_STORAGE_ID);
        u16(&w, 0x3000);                    // undefined format, as phones report .apk files
        u16(&w, 0x0001);                    // read-only
        u32(&w, f->size);
        u16(&w, 0); u32(&w, 0); u32(&w, 0); u32(&w, 0);     // no thumbnail
        u32(&w, 0); u32(&w, 0); u32(&w, 0);                 // not an image
        u32(&w, 0);                         // parent: root
        u16(&w, 0); u32(&w, 0);             // not an association
        u32(&w, 0);                         // sequence
        str(&w, f->name);
        str(&w, f->date);
        str(&w, f->date);
        str(&w, "");
        r->has_data = true; ok(r);
        break;
    case OP_GET_OBJECT:
        if (c->p[0] != MTP_FILE_HANDLE) { r->resp = RC_INVALID_OBJECT_HANDLE; break; }
        r->has_data = true; r->src = f->data; r->data_len = f->size; ok(r);
        return;
    case OP_GET_PARTIAL_OBJECT: {
        if (c->p[0] != MTP_FILE_HANDLE) { r->resp = RC_INVALID_OBJECT_HANDLE; break; }
        uint32_t off = c->p[1], max = c->p[2];
        if (off > f->size) { r->resp = RC_INVALID_PARAMETER; break; }
        uint32_t n = f->size - off;
        if (max != 0xFFFFFFFFu && max < n) n = max;
        r->has_data = true; r->src = f->data + off; r->data_len = n; ok(r);
        r->rp[0] = n; r->nrp = 1;
        return;
    }
    default:
        r->resp = RC_OPERATION_NOT_SUPPORTED;
        break;
    }
    if (r->has_data && !r->src) r->data_len = (uint32_t)(w.n <= w.cap ? w.n : w.cap);
}

size_t mtp_data_read(const mtp_reply_t *r, const mtp_cmd_t *c, uint32_t off, uint8_t *dst, size_t n) {
    uint32_t total = mtp_data_total(r);
    if (off >= total) return 0;
    if (n > total - off) n = total - off;
    uint8_t h[12] = {
        (uint8_t)total, (uint8_t)(total >> 8), (uint8_t)(total >> 16), (uint8_t)(total >> 24),
        MTP_DATA, 0, (uint8_t)c->code, (uint8_t)(c->code >> 8),
        (uint8_t)c->tid, (uint8_t)(c->tid >> 8), (uint8_t)(c->tid >> 16), (uint8_t)(c->tid >> 24),
    };
    const uint8_t *payload = r->src ? r->src : r->ram;
    for (size_t i = 0; i < n; i++) {
        uint32_t o = off + (uint32_t)i;
        dst[i] = o < 12 ? h[o] : payload[o - 12];
    }
    return n;
}

size_t mtp_device_status(bool halted, uint8_t ep_in, uint8_t ep_out, uint8_t *dst) {
    w_t w = { dst, 0, 12 };
    u16(&w, halted ? 12 : 4);
    u16(&w, halted ? RC_TRANSACTION_CANCELLED : RC_OK);
    if (halted) { u32(&w, ep_in); u32(&w, ep_out); }
    return w.n;
}

size_t mtp_resp_build(const mtp_reply_t *r, const mtp_cmd_t *c, uint8_t *dst) {
    w_t w = { dst, 0, 12 + 4 * 3 };
    u32(&w, 12 + 4 * (uint32_t)r->nrp);
    u16(&w, MTP_RESP);
    u16(&w, r->resp);
    u32(&w, c->tid);
    for (int i = 0; i < r->nrp; i++) u32(&w, r->rp[i]);
    return w.n;
}
