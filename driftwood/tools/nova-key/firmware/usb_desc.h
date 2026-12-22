// Driftwood Shell (the Nova Install Key): USB names and the configuration descriptor, as plain bytes with no TinyUSB
// dependency, so the PC test (../test/test_mtp.c) and ../check_uf2.py check exactly what main.c sends.
//
// Why class FF/FF/00 with the interface named "MTP" (and not still-image 6/1/1):
// on the Ocean (R9.4.6) two system activities match 6/1/1, com.android.mtp's ReceiverActivity and the gallery's
// IngestActivity. With two matches Android 8.1 starts SystemUI's UsbResolverActivity, which the ICC doesn't have,
// so nothing happens. A phone in file-transfer mode shows FF/FF/00 named "MTP"; only com.android.mtp's device_filter
// lists that, so Android starts ReceiverActivity directly (one system app: default, permission granted) and Files
// opens on the key. Android's MTP host accepts FF/FF/00 when the interface string is exactly "MTP"
// (MtpNotificationManager.isMtpDevice, AOSP MtpDevice::open). Windows has no driver for FF/FF/00 on its own, so like
// a phone the key also answers Microsoft's OS descriptor (string 0xEE, then the compatible ID "MTP"), and Windows
// loads its built-in MTP driver. Android never asks for these, so the car is unaffected. Avoid the other filters on the car: AutoKit 1314:1520/1521 or device class
// EF/02, Nova FF/42/01.
#pragma once
#include <stddef.h>
#include <stdint.h>

#define KEY_MANUFACTURER "Ocean Live"
#define KEY_PRODUCT      "Driftwood Shell"
#define KEY_FILE_NAME    "Driftwood Setup.apk"
#define KEY_ITF_NAME     "MTP"                   // must be exactly "MTP" for Android to treat FF/FF/00 as MTP

#define KEY_ITF_CLASS    0xFF                    // vendor specific
#define KEY_ITF_SUBCLASS 0xFF
#define KEY_ITF_PROTOCOL 0x00

// String indexes, and the table main.c serves them from (index 0 is the language list and 3 the serial, the board
// ID, both filled in by main.c). The PC test checks that entry KEY_STR_ITF is exactly "MTP".
#define KEY_STR_MANUFACTURER 1
#define KEY_STR_PRODUCT      2
#define KEY_STR_SERIAL       3
#define KEY_STR_ITF          4
#define KEY_STRINGS { NULL, KEY_MANUFACTURER, KEY_PRODUCT, NULL, KEY_ITF_NAME }

// Device release. Windows remembers per VID/PID/release whether it already asked for the OS descriptor, so this went
// up from 0x0100 (the keys without it) to make Windows ask again. 1.02: the key whose Driftwood Setup falls back to
// oceanlive.org/latest (same USB interface and descriptors as 1.01).
#define KEY_BCD_DEVICE 0x0102

// Microsoft OS 1.0 descriptors: string 0xEE "MSFT100" names the vendor request code; the vendor request with
// wIndex 4 returns the extended compatible ID, "MTP" for interface 0.
#define KEY_MS_VENDOR_CODE 0x20
#define KEY_MS_OS_STRING_INDEX 0xEE
#define KEY_MS_OS_STRING "MSFT100"
#define KEY_MS_COMPAT_ID_LEN 40
#define KEY_MS_COMPAT_ID                                                                                               \
    40, 0, 0, 0, 0x00, 0x01, 0x04, 0x00, 1, 0, 0, 0, 0, 0, 0, 0,   /* length 40, version 1.00, wIndex 4, 1 function */ \
    0, 1, 'M', 'T', 'P', 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0 /* interface 0: compatible ID MTP */

// Configuration: one interface, bulk OUT 0x01, bulk IN 0x82 (64-byte full-speed packets), interrupt IN 0x83 (events).
#define KEY_CFG_LEN (9 + 9 + 7 + 7 + 7)
#define KEY_CFG_DESC                                                                                                   \
    9, 0x02, KEY_CFG_LEN, 0, 1, 1, 0, 0x80, 50,                                      /* bus powered, 100 mA */        \
    9, 0x04, 0, 0, 3, KEY_ITF_CLASS, KEY_ITF_SUBCLASS, KEY_ITF_PROTOCOL, KEY_STR_ITF, /* FF/FF/00, "MTP" */           \
    7, 0x05, 0x01, 0x02, 64, 0, 0,                                                   /* bulk OUT */                   \
    7, 0x05, 0x82, 0x02, 64, 0, 0,                                                   /* bulk IN */                    \
    7, 0x05, 0x83, 0x03, 28, 0, 6                                                    /* interrupt IN, 28 B, every 6 ms */
