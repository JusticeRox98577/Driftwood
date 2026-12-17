// PC test of the key's MTP code: checks the USB descriptor Android's MTP host must accept (interface FF/FF/00 named
// "MTP"), then walks the sequence Android's MTP host uses (device info, session, storages, handles, object info,
// whole and partial reads) and parses every dataset back.
//   (from tools/nova-key) cc -Ifirmware firmware/mtp_core.c test/test_mtp.c -o t && ./t
#include <assert.h>
#include <stdio.h>
#include <string.h>
#include "mtp_core.h"
#include "usb_desc.h"

static uint8_t file_bytes[5000];
static mtp_file_t f;

static uint32_t rd32(const uint8_t *p) { return p[0] | p[1] << 8 | p[2] << 16 | (uint32_t)p[3] << 24; }
static uint16_t rd16(const uint8_t *p) { return p[0] | p[1] << 8; }

/** Runs one command; returns the payload length, fills data (header removed) and the response code/params. */
static uint32_t run(uint16_t code, uint32_t tid, int np, const uint32_t *p, uint8_t *data, uint16_t *rc, uint32_t *rp) {
    uint8_t c[32] = {0};
    uint32_t L = 12 + 4 * np;
    c[0] = L; c[4] = MTP_CMD; c[6] = code & 0xFF; c[7] = code >> 8; c[8] = tid & 0xFF; c[9] = tid >> 8;
    for (int i = 0; i < np; i++) memcpy(c + 12 + 4 * i, &p[i], 4);
    mtp_cmd_t cmd; mtp_reply_t r;
    assert(mtp_parse_cmd(c, L, &cmd));
    mtp_handle(&f, &cmd, &r);
    uint32_t got = 0;
    if (r.has_data) {
        static uint8_t all[8000];
        uint32_t total = mtp_data_total(&r), off = 0;
        while (off < total) off += (uint32_t)mtp_data_read(&r, &cmd, off, all + off, 300);   // in odd-sized chunks
        assert(rd32(all) == total && rd16(all + 4) == MTP_DATA && rd16(all + 6) == code && rd32(all + 8) == tid);
        got = total - 12;
        memcpy(data, all + 12, got);
    }
    uint8_t resp[32];
    size_t n = mtp_resp_build(&r, &cmd, resp);
    assert(n == rd32(resp) && rd16(resp + 4) == MTP_RESP && rd32(resp + 8) == tid);
    *rc = rd16(resp + 6);
    for (size_t i = 0; i < (n - 12) / 4; i++) rp[i] = rd32(resp + 12 + 4 * i);
    return got;
}

/** Reads a PTP string at p into out; returns bytes used. */
static size_t pstr(const uint8_t *p, char *out) {
    uint8_t n = p[0];
    if (n == 0) { out[0] = 0; return 1; }
    for (int i = 0; i < n; i++) out[i] = (char)rd16(p + 1 + 2 * i);
    assert(out[n - 1] == 0);
    return 1 + 2 * (size_t)n;
}

/** The configuration descriptor main.c sends: one interface, FF/FF/00, named "MTP", bulk in/out + interrupt in. */
static void check_descriptor(void) {
    static const uint8_t cfg[] = { KEY_CFG_DESC };
    assert(sizeof cfg == KEY_CFG_LEN && cfg[0] == 9 && cfg[1] == 2 && rd16(cfg + 2) == sizeof cfg && cfg[4] == 1);
    const uint8_t *itf = cfg + 9;
    assert(itf[0] == 9 && itf[1] == 4 && itf[4] == 3);                   // interface, 3 endpoints
    assert(itf[5] == 0xFF && itf[6] == 0xFF && itf[7] == 0x00);          // vendor FF/FF/00, as a phone in file transfer
    assert(itf[8] == KEY_STR_ITF && !strcmp(KEY_ITF_NAME, "MTP"));       // iInterface: exactly "MTP"
    const uint8_t *e = itf + 9;
    int bulk_in = 0, bulk_out = 0, intr_in = 0;
    for (int i = 0; i < 3; i++, e += 7) {
        assert(e[0] == 7 && e[1] == 5);
        uint16_t mps = rd16(e + 4);
        if (e[3] == 2) { assert(mps == 64); if (e[2] & 0x80) bulk_in++; else bulk_out++; }   // full-speed bulk: 64
        else { assert(e[3] == 3 && (e[2] & 0x80) && mps <= 64 && e[6] >= 1); intr_in++; }
    }
    assert(bulk_in == 1 && bulk_out == 1 && intr_in == 1 && e == cfg + sizeof cfg);
    // none of the car's other USB filters: not still image 6/1/1 (two activities: a chooser the ICC can't show),
    // not Nova's FF/42/01
    assert(!(itf[5] == 6 && itf[6] == 1 && itf[7] == 1) && !(itf[5] == 0xFF && itf[6] == 0x42));
    assert(!strcmp(KEY_PRODUCT, "Driftwood Shell") && !strcmp(KEY_MANUFACTURER, "Ocean Live"));
    assert(!strcmp(KEY_FILE_NAME, "Driftwood Setup.apk"));
    assert(cfg[7] == 0x80 && cfg[8] == 50);                                // bus powered, 100 mA
    // the string table main.c serves: iInterface must resolve to exactly "MTP", the names to theirs
    static const char *const strs[] = KEY_STRINGS;
    assert(sizeof strs / sizeof strs[0] == KEY_STR_ITF + 1);
    assert(strs[0] == NULL && strs[KEY_STR_SERIAL] == NULL);               // language list and serial: main.c
    assert(!strcmp(strs[KEY_STR_ITF], "MTP"));
    assert(!strcmp(strs[KEY_STR_MANUFACTURER], "Ocean Live") && !strcmp(strs[KEY_STR_PRODUCT], "Driftwood Shell"));
    // Windows: OS string 0xEE names the vendor code; the compatible ID gives interface 0 the MTP driver
    static const uint8_t compat[] = { KEY_MS_COMPAT_ID };
    assert(sizeof compat == KEY_MS_COMPAT_ID_LEN && rd32(compat) == sizeof compat && rd16(compat + 4) == 0x0100);
    assert(rd16(compat + 6) == 4 && compat[8] == 1 && compat[16] == 0 && !memcmp(compat + 18, "MTP\0\0\0\0\0", 8));
    assert(!strcmp(KEY_MS_OS_STRING, "MSFT100") && KEY_MS_VENDOR_CODE != 0 && KEY_BCD_DEVICE > 0x0100);
    puts("descriptor: interface ff/ff/00, string 4 \"MTP\", bulk 0x01/0x82 (64), interrupt 0x83");
}

int main(void) {
    check_descriptor();
    for (size_t i = 0; i < sizeof file_bytes; i++) file_bytes[i] = (uint8_t)(i * 7 + 3);
    f = (mtp_file_t){ KEY_FILE_NAME, file_bytes, sizeof file_bytes, "20261212T000000", "E66138935F1B2A2C" };
    uint8_t d[8000]; uint16_t rc; uint32_t rp[3] = {0}, p[5] = {0}; char s[300];

    // device info
    uint32_t n = run(OP_GET_DEVICE_INFO, 0, 0, p, d, &rc, rp);
    assert(rc == RC_OK && n > 40);
    assert(rd16(d) == 100 && rd32(d + 2) == 6);
    size_t o = 8; o += pstr(d + o, s); assert(strcmp(s, "microsoft.com: 1.0;") == 0);
    o += 2;
    uint32_t nops = rd32(d + o); o += 4;
    int has_get = 0;
    for (uint32_t i = 0; i < nops; i++) if (rd16(d + o + 2 * i) == OP_GET_OBJECT) has_get = 1;
    assert(has_get); o += 2 * nops;
    for (int k = 0; k < 3; k++) { uint32_t m = rd32(d + o); o += 4 + 2 * m; }
    assert(rd32(d + o) == 1 && rd16(d + o + 4) == 0x3000); o += 6;
    o += pstr(d + o, s); assert(!strcmp(s, "Ocean Live"));
    o += pstr(d + o, s); assert(!strcmp(s, "Driftwood Shell"));
    o += pstr(d + o, s); o += pstr(d + o, s); assert(!strcmp(s, "E66138935F1B2A2C"));
    assert(o == n);

    p[0] = 1; run(OP_OPEN_SESSION, 1, 1, p, d, &rc, rp); assert(rc == RC_OK);

    n = run(OP_GET_STORAGE_IDS, 2, 0, p, d, &rc, rp);
    assert(rc == RC_OK && n == 8 && rd32(d) == 1 && rd32(d + 4) == MTP_STORAGE_ID);

    p[0] = MTP_STORAGE_ID; n = run(OP_GET_STORAGE_INFO, 3, 1, p, d, &rc, rp);
    assert(rc == RC_OK && rd16(d + 4) == 1);
    o = 26; o += pstr(d + o, s); assert(!strcmp(s, "Driftwood Shell")); o += pstr(d + o, s); assert(o == n);
    p[0] = 0x12345; run(OP_GET_STORAGE_INFO, 4, 1, p, d, &rc, rp); assert(rc == RC_INVALID_STORAGE_ID);

    // root listing, both ways hosts ask for it; a folder that isn't there is empty
    p[0] = MTP_STORAGE_ID; p[1] = 0; p[2] = 0xFFFFFFFF;
    n = run(OP_GET_OBJECT_HANDLES, 5, 3, p, d, &rc, rp); assert(rc == RC_OK && n == 8 && rd32(d) == 1 && rd32(d + 4) == 1);
    p[0] = 0xFFFFFFFF; p[2] = 0;
    n = run(OP_GET_OBJECT_HANDLES, 6, 3, p, d, &rc, rp); assert(rc == RC_OK && rd32(d) == 1);
    p[0] = MTP_STORAGE_ID; p[2] = 1;
    n = run(OP_GET_OBJECT_HANDLES, 7, 3, p, d, &rc, rp); assert(rc == RC_OK && n == 4 && rd32(d) == 0);
    p[2] = 0xFFFFFFFF; run(OP_GET_NUM_OBJECTS, 8, 3, p, d, &rc, rp); assert(rc == RC_OK && rp[0] == 1);

    // object info
    p[0] = 1; n = run(OP_GET_OBJECT_INFO, 9, 1, p, d, &rc, rp);
    assert(rc == RC_OK && rd32(d) == MTP_STORAGE_ID && rd16(d + 4) == 0x3000 && rd32(d + 8) == sizeof file_bytes);
    assert(rd32(d + 38) == 0);                                   // parent: root
    o = 52; o += pstr(d + o, s); assert(!strcmp(s, "Driftwood Setup.apk"));
    o += pstr(d + o, s); assert(!strcmp(s, "20261212T000000")); o += pstr(d + o, s); o += pstr(d + o, s); assert(o == n);
    p[0] = 2; run(OP_GET_OBJECT_INFO, 10, 1, p, d, &rc, rp); assert(rc == RC_INVALID_OBJECT_HANDLE);

    // whole file, then a partial read and one past the end
    p[0] = 1; n = run(OP_GET_OBJECT, 11, 1, p, d, &rc, rp);
    assert(rc == RC_OK && n == sizeof file_bytes && memcmp(d, file_bytes, n) == 0);
    p[0] = 1; p[1] = 4000; p[2] = 2000; n = run(OP_GET_PARTIAL_OBJECT, 12, 3, p, d, &rc, rp);
    assert(rc == RC_OK && n == 1000 && rp[0] == 1000 && memcmp(d, file_bytes + 4000, 1000) == 0);
    p[1] = 6000; run(OP_GET_PARTIAL_OBJECT, 13, 3, p, d, &rc, rp); assert(rc == RC_INVALID_PARAMETER);

    // anything that would write, or that isn't offered, is refused
    run(0x100C /* SendObjectInfo */, 14, 0, p, d, &rc, rp); assert(rc == RC_OPERATION_NOT_SUPPORTED);
    run(0x100B /* DeleteObject */, 15, 0, p, d, &rc, rp); assert(rc == RC_OPERATION_NOT_SUPPORTED);

    // junk is not a command
    mtp_cmd_t c; uint8_t junk[12] = { 12, 0, 0, 0, 2, 0 };
    assert(!mtp_parse_cmd(junk, 12, &c));
    // Get Device Status: OK, or the stalled pipes after a cancelled transfer
    n = mtp_device_status(false, 0x82, 0x01, d);
    assert(n == 4 && rd16(d) == 4 && rd16(d + 2) == RC_OK);
    n = mtp_device_status(true, 0x82, 0x01, d);
    assert(n == 12 && rd16(d) == 12 && rd16(d + 2) == RC_TRANSACTION_CANCELLED && rd32(d + 4) == 0x82 && rd32(d + 8) == 0x01);
    puts("mtp: all checks passed");
    return 0;
}
