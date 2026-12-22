// Driftwood Shell firmware (the Nova Install Key, RP2040-Zero). Shows up as a phone in file-transfer mode (interface
// class FF/FF/00 named "MTP", see usb_desc.h for why) with one read-only file, "Driftwood Setup.apk". Only the car's
// own MTP app answers to that, so Android starts it directly and Files opens on the key, with no chooser.
// Read-only: no command writes anything, on the key or the car.
#include <string.h>
#include "pico/stdlib.h"
#include "pico/unique_id.h"
#include "tusb.h"
#include "device/usbd_pvt.h"
#include "mtp_core.h"
#include "usb_desc.h"

// The APK, built into flash (CMake passes its path).
#define STR2(x) #x
#define STR(x) STR2(x)
__asm__(".section .rodata\n.balign 4\n.global apk_start\napk_start:\n.incbin \"" STR(APK_PATH) "\"\n"
        ".global apk_end\napk_end:\n.balign 4\n.text\n");
extern const uint8_t apk_start[], apk_end[];

static char serial[2 * PICO_UNIQUE_BOARD_ID_SIZE_BYTES + 1];
static mtp_file_t file;

// ---------------------------------------------------------------- the MTP class driver

static uint8_t ep_out, ep_in, ep_evt, itf_num;
static CFG_TUSB_MEM_ALIGN uint8_t rx[64];
static CFG_TUSB_MEM_ALIGN uint8_t tx[2048];
static mtp_cmd_t cmd;
static mtp_reply_t reply;
static enum { IDLE, DATA, ZLP, RESP } phase;
static uint32_t sent;
static uint8_t ctrl[12];
static bool halted;                          // a transfer was cancelled: both bulk pipes stall until the host clears them
static uint32_t moved_ms;                    // when the current transfer last moved on

// An unfinished transfer the host doesn't touch for this long is dropped by a replug (below).
#define STUCK_MS 10000
#define UNPLUGGED_MS 500

static uint32_t now_ms(void) { return to_ms_since_boot(get_absolute_time()); }

static void arm_rx(uint8_t rhport) { phase = IDLE; usbd_edpt_xfer(rhport, ep_out, rx, sizeof rx); }

// Cancel (0x64) or Device Reset (0x66) during a transfer: the IN transfer still queued must not go out (stale file
// bytes), and the next command can't start on a busy endpoint. Stalling both bulk pipes drops the queued buffer
// (PIMA 15740 USB, cancellation); the host clears the halts, which resets the data toggles on both sides, and only
// then is OUT armed again (mtp_control, CLEAR_FEATURE). Until then Get Device Status names the stalled pipes.
static void abort_transfer(uint8_t rhport) {
    if (phase == IDLE || halted) return;     // idle: OUT is armed, nothing is queued
    halted = true;
    phase = IDLE;
    moved_ms = now_ms();
    usbd_edpt_stall(rhport, ep_in);
    usbd_edpt_stall(rhport, ep_out);
}

// Set Interface: both pipes start over with fresh data toggles on both sides (USB 2.0, 9.1.1.5), whatever was going on.
// Stall and clear drops a queued buffer and resets the toggle.
static void restart_pipes(uint8_t rhport) {
    usbd_edpt_stall(rhport, ep_in);
    usbd_edpt_clear_stall(rhport, ep_in);
    usbd_edpt_stall(rhport, ep_out);
    usbd_edpt_clear_stall(rhport, ep_out);
    halted = false;
    arm_rx(rhport);
}

// The host stopped in the middle of a transfer without a cancel, or cancelled and never cleared the pipes (its MTP app
// was killed). A new session's first command would wait for ever: the pipes can't be restarted from this side alone,
// because the host keeps its data toggles. So do what helps by hand: unplug and plug in again. Not while the bus is
// suspended: then the host reads nothing at all.
static void unstick(void) {
    if ((phase == IDLE && !halted) || !tud_ready()) { moved_ms = now_ms(); return; }
    if (now_ms() - moved_ms < STUCK_MS) return;
    tud_disconnect();
    sleep_ms(UNPLUGGED_MS);
    tud_connect();                           // the bus reset that follows clears the state (mtp_reset)
    moved_ms = now_ms();
}

static void send_resp(uint8_t rhport) {
    phase = RESP;
    moved_ms = now_ms();
    size_t n = mtp_resp_build(&reply, &cmd, tx);
    usbd_edpt_xfer(rhport, ep_in, tx, (uint16_t)n);
}

static void send_data(uint8_t rhport) {
    uint32_t total = mtp_data_total(&reply);
    moved_ms = now_ms();
    if (sent < total) {
        size_t n = mtp_data_read(&reply, &cmd, sent, tx, sizeof tx);
        sent += (uint32_t)n;
        phase = DATA;
        usbd_edpt_xfer(rhport, ep_in, tx, (uint16_t)n);
    } else if (phase == DATA && total % 64 == 0) {
        phase = ZLP;                         // the data ended on a packet boundary: a short packet ends it
        usbd_edpt_xfer(rhport, ep_in, NULL, 0);
    } else {
        send_resp(rhport);
    }
}

static void mtp_init(void) { phase = IDLE; halted = false; }
static bool mtp_deinit(void) { return true; }
static void mtp_reset(uint8_t rhport) { (void)rhport; phase = IDLE; halted = false; ep_out = ep_in = ep_evt = 0; }

static uint16_t mtp_open(uint8_t rhport, tusb_desc_interface_t const *d, uint16_t max_len) {
    if (d->bInterfaceClass != KEY_ITF_CLASS || d->bInterfaceSubClass != KEY_ITF_SUBCLASS ||
        d->bInterfaceProtocol != KEY_ITF_PROTOCOL) return 0;
    itf_num = d->bInterfaceNumber;
    uint8_t const *p = tu_desc_next(d);
    uint16_t len = sizeof(tusb_desc_interface_t);
    for (int i = 0; i < d->bNumEndpoints && len < max_len; ) {
        if (tu_desc_type(p) == TUSB_DESC_ENDPOINT) {
            tusb_desc_endpoint_t const *e = (tusb_desc_endpoint_t const *)p;
            if (!usbd_edpt_open(rhport, e)) return 0;
            if (e->bmAttributes.xfer == TUSB_XFER_INTERRUPT) ep_evt = e->bEndpointAddress;
            else if (tu_edpt_dir(e->bEndpointAddress) == TUSB_DIR_IN) ep_in = e->bEndpointAddress;
            else ep_out = e->bEndpointAddress;
            i++;
        }
        len += tu_desc_len(p);
        p = tu_desc_next(p);
    }
    arm_rx(rhport);
    return len;
}

// MTP's class requests: cancel (0x64), device reset (0x66), get device status (0x67)
static bool mtp_control(uint8_t rhport, uint8_t stage, tusb_control_request_t const *req) {
    if (req->bmRequestType_bit.type == TUSB_REQ_TYPE_STANDARD) {
        // usbd has already cleared the halt (and answers the request itself): with both pipes clear, wait for a command
        if (stage == CONTROL_STAGE_SETUP && req->bRequest == TUSB_REQ_CLEAR_FEATURE && halted &&
            !usbd_edpt_stalled(rhport, ep_in) && !usbd_edpt_stalled(rhport, ep_out)) {
            halted = false;
            arm_rx(rhport);
        }
        if (stage == CONTROL_STAGE_SETUP && req->bRequest == TUSB_REQ_SET_INTERFACE && req->wValue == 0) restart_pipes(rhport);
        return false;                        // usbd answers
    }
    if (req->bmRequestType_bit.type != TUSB_REQ_TYPE_CLASS) return false;
    switch (req->bRequest) {
    case 0x64:
        if (stage == CONTROL_STAGE_SETUP) return tud_control_xfer(rhport, req, ctrl, 6);
        if (stage == CONTROL_STAGE_DATA) abort_transfer(rhport);
        return true;
    case 0x66:
        if (stage == CONTROL_STAGE_SETUP) { abort_transfer(rhport); return tud_control_status(rhport, req); }
        return true;
    case 0x67:
        if (stage == CONTROL_STAGE_SETUP) {
            size_t n = mtp_device_status(halted, ep_in, ep_out, ctrl);
            return tud_control_xfer(rhport, req, ctrl, (uint16_t)n);
        }
        return true;
    }
    return false;
}

static bool mtp_xfer(uint8_t rhport, uint8_t ep, xfer_result_t result, uint32_t n) {
    if (halted) return true;                 // a completion from before the abort: dropped
    if (ep == ep_out) {
        if (result != XFER_RESULT_SUCCESS || !mtp_parse_cmd(rx, n, &cmd)) { arm_rx(rhport); return true; }
        mtp_handle(&file, &cmd, &reply);
        sent = 0;
        if (reply.has_data) send_data(rhport); else send_resp(rhport);
    } else if (ep == ep_in) {
        if (phase == DATA || phase == ZLP) send_data(rhport);
        else if (phase == RESP) arm_rx(rhport);   // the response went out: wait for the next command
        // (IDLE: OUT is armed already; a late completion must not arm it twice)
    }
    return true;
}

static usbd_class_driver_t const driver = {
    .name = "MTP", .init = mtp_init, .deinit = mtp_deinit, .reset = mtp_reset, .open = mtp_open,
    .control_xfer_cb = mtp_control, .xfer_cb = mtp_xfer, .sof = NULL,
};
usbd_class_driver_t const *usbd_app_driver_get_cb(uint8_t *count) { *count = 1; return &driver; }

// ---------------------------------------------------------------- descriptors

static tusb_desc_device_t const dev = {
    .bLength = sizeof(tusb_desc_device_t), .bDescriptorType = TUSB_DESC_DEVICE, .bcdUSB = 0x0200,
    .bDeviceClass = 0, .bDeviceSubClass = 0, .bDeviceProtocol = 0, .bMaxPacketSize0 = CFG_TUD_ENDPOINT0_SIZE,
    .idVendor = KEY_VID, .idProduct = KEY_PID, .bcdDevice = KEY_BCD_DEVICE,
    .iManufacturer = KEY_STR_MANUFACTURER, .iProduct = KEY_STR_PRODUCT, .iSerialNumber = KEY_STR_SERIAL,
    .bNumConfigurations = 1,
};
uint8_t const *tud_descriptor_device_cb(void) { return (uint8_t const *)&dev; }

static uint8_t const cfg[KEY_CFG_LEN] = { KEY_CFG_DESC };
uint8_t const *tud_descriptor_configuration_cb(uint8_t index) { (void)index; return cfg; }

static uint16_t desc_str[40];
static uint16_t const ms_os_str[9] = { (TUSB_DESC_STRING << 8) | 18, 'M', 'S', 'F', 'T', '1', '0', '0', KEY_MS_VENDOR_CODE };
uint16_t const *tud_descriptor_string_cb(uint8_t index, uint16_t langid) {
    (void)langid;
    static const char *const strs[] = KEY_STRINGS;
    const char *s;
    if (index == 0) { desc_str[1] = 0x0409; desc_str[0] = (TUSB_DESC_STRING << 8) | 4; return desc_str; }
    if (index == KEY_MS_OS_STRING_INDEX) return ms_os_str;  // Windows asks for this once per VID/PID/release
    if (index == KEY_STR_SERIAL) s = serial;
    else if (index < sizeof strs / sizeof strs[0]) s = strs[index];
    else return NULL;
    size_t n = strlen(s);
    if (n > 39) n = 39;
    for (size_t i = 0; i < n; i++) desc_str[1 + i] = (uint8_t)s[i];
    desc_str[0] = (uint16_t)((TUSB_DESC_STRING << 8) | (2 * n + 2));
    return desc_str;
}

// Windows: the extended compatible ID (vendor request, device recipient, wIndex 4) says "use the MTP driver".
// Anything else vendor-specific (e.g. extended properties, wIndex 5) is stalled, which Windows accepts.
static uint8_t const ms_compat[KEY_MS_COMPAT_ID_LEN] = { KEY_MS_COMPAT_ID };
bool tud_vendor_control_xfer_cb(uint8_t rhport, uint8_t stage, tusb_control_request_t const *req) {
    if (stage != CONTROL_STAGE_SETUP) return true;
    if (req->bRequest == KEY_MS_VENDOR_CODE && req->bmRequestType_bit.direction == TUSB_DIR_IN && req->wIndex == 4)
        return tud_control_xfer(rhport, req, (void *)(uintptr_t)ms_compat,
                                req->wLength < sizeof ms_compat ? req->wLength : sizeof ms_compat);
    return false;
}

int main(void) {
    pico_get_unique_board_id_string(serial, sizeof serial);
    file = (mtp_file_t){ .name = KEY_FILE_NAME, .data = apk_start, .size = (uint32_t)(apk_end - apk_start),
                         .date = BUILD_DATE, .serial = serial };
    tud_init(0);
    while (true) { tud_task(); unstick(); }
}
