/*
 * Ocean Live device firmware: shared constants for the pure logic layer.
 *
 * Everything under src/logic/ is plain C99: no Zephyr headers, no dynamic
 * memory, no floating point. It builds and runs on a PC (tests/) and on the
 * nRF9151 unchanged.
 *
 * Contract: device/protocol-v1.md (sections in comments as "P3.3" etc.).
 * Design:   device/design-v0.1.md ("D10" = design section 10).
 */
#ifndef OL_COMMON_H
#define OL_COMMON_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

/* C99 compile-time assert (no _Static_assert before C11). */
#define OL_CAT_(a, b) a##b
#define OL_CAT(a, b) OL_CAT_(a, b)
#define OL_STATIC_ASSERT(cond, name) typedef char OL_CAT(ol_static_assert_, name)[(cond) ? 1 : -1]

#define OL_ARRAY_LEN(a) (sizeof(a) / sizeof((a)[0]))

/* ---- Fixed values (P3.5 "Fixed values (not settings)") ---- */
#define OL_HYST_MV 200                       /* alert hysteresis */
#define OL_ALERT_UPLOAD_GAP_S (6u * 3600u)   /* one alert upload per type per 6 h */
#define OL_PROTECT_RESUME_MV 300             /* self-protect resumes at cutoff + 300 mV */

/* ---- Judgement values from the design (D2.1, D2.2, D7.5, D10) ---- */
#define OL_RESTING_AFTER_S 1800u     /* "resting" = car asleep for at least 30 min */
#define OL_AWAKE_EXIT_READINGS 2u    /* AWAKE -> PARKED after 2 readings below threshold */
#define OL_NEAR_AWAKE_MARGIN_MV 100  /* within 100 mV of the awake threshold: measure every 60 s */
#define OL_NEAR_AWAKE_MEASURE_S 60u
#define OL_RETRY_AFTER_FAIL_S 900u   /* one retry 15 min after a network failure */
#define OL_MIN_CHECKIN_GAP_S 60u     /* floor between two check-ins (except an immediate 409/413 retry) */
#define OL_BLOCK_UNAUTH_S 86400u     /* 401: one try per 24 h */
#define OL_BLOCK_REVOKED_S 604800u   /* 403: one try per 7 days */
#define OL_SAVER_AWAKE_MIN_S 3600u   /* data saver: awake upload interval at least 60 min */
#define OL_SAVER_ASLEEP_MIN_S 21600u /* data saver: asleep upload interval at least 6 h */
#define OL_EXHAUSTED_INTERVAL_S 86400u /* budget used up: one check-in a day */
#define OL_SAVER_SLACK_KB 300u       /* P1.6: behind pace if used > budget x fraction + 300 kB */
#define OL_BOOT_CHECKIN_MAX_UNCONFIRMED 3u /* crash-loop guard: skip boot check-ins after 3 unconfirmed boots */
#define OL_BOOT_GUARD_RESET_S 86400u /* ... unless the last boot check-in started >= 24 h of uptime ago */
#define OL_RETRY_AFTER_MAX_S 86400u  /* 429: a Retry-After above 24 h is treated as 24 h */
#define OL_CONN_FAILS_NO_RETRY 2u    /* after 2 failed HTTPS connections in a row: no 15 min retry */

/*
 * No network (registration failed or timed out). 1NCE's No-Harm-to-Network
 * guideline asks for an increasing back-off and no endless retries, and every
 * failed search costs 12V energy while the car sleeps (an underground garage
 * for weeks). After OL_NO_NET_FAILS_NO_RETRY failed registrations in a row the
 * 15 min retry stops and the routine slot doubles with each further failure:
 * at most 24 h while the car sleeps, at most 1 h while it is awake (the car's
 * DC-DC carries it then). Alerts still try at once. When the car wakes (it may
 * have moved) the count starts over. Judgement.
 */
#define OL_NO_NET_FAILS_NO_RETRY 2u
#define OL_NO_NET_MAX_ASLEEP_S 86400u
#define OL_NO_NET_MAX_AWAKE_S 3600u
#define OL_NO_NET_MAX_SHIFT 8u

/*
 * 1NCE No-Harm-to-Network: a device SHALL keep its PDN connection when it will
 * send again within 2 h (suggested limit: 24 attaches a day). If the network
 * refuses PSM, the radio stays registered between check-ins while the car is
 * awake (energy from the car) and the next check-in is at most this far away;
 * while the car sleeps the 12V battery comes first and the radio goes to
 * flight mode as before.
 */
#define OL_KEEP_ATTACHED_MAX_S 7200u
#define OL_PRECLAIM_S (7u * 86400u)  /* readings older than 7 days at claim are freed, not sent (P2.3) */

/*
 * CAN bus-silence cutoff (judgement, firmware-only, more conservative than the
 * design): if the CAN domain is on and none of the four controllers has seen a
 * frame or a bus error for this long, the domain is switched off and stays off
 * until the car next goes from asleep to awake.
 */
#define OL_CAN_SILENT_OFF_S 300u

/*
 * CAN watch (design 7.5 and 10: the CAN section is unpowered while the car
 * sleeps). While the domain is on, the firmware checks the 12V and the bus
 * activity every OL_CAN_WATCH_S, whatever the owner's measure interval, and
 * switches the domain off at the first reading below the awake threshold
 * (the 2-reading rule only decides the AWAKE -> PARKED event). After such a
 * cut the domain stays off until OL_CAN_DIP_RESUME_READINGS stored readings
 * in a row are back above the threshold, or the car wakes again.
 */
#define OL_CAN_WATCH_S 60u
#define OL_CAN_DIP_RESUME_READINGS 2u

/*
 * Overvoltage guard (D2.1). The design asks to skip a measurement when the
 * previous reading was above ~28 V. With gain 1/4 and the 0.6 V reference the
 * SAADC saturates at 2.4 V on AIN6 = 21.6 V at pin 16, so 28 V can never be
 * read. The firmware therefore treats a reading at or above 21.0 V (near
 * saturation) as "possibly above 28 V" and skips the next measurement.
 */
#define OL_OV_GUARD_MV 21000

/* ---- Reading flags (P3.3) ---- */
#define OL_FL_AWAKE (1u << 0)
#define OL_FL_RESTING (1u << 1)
#define OL_FL_CALPEND (1u << 2)
#define OL_FL_RESET (1u << 3)
#define OL_FL_SKIPPED (1u << 4)
#define OL_FL_NOCLOCK (1u << 5)
#define OL_FL_PROTECT (1u << 6)

/* ---- status.mode bits (P3.3) ---- */
#define OL_MODE_PSM (1u << 0)
#define OL_MODE_PROTECT (1u << 1)
#define OL_MODE_SAVER (1u << 2)
#define OL_MODE_CAN_ON (1u << 3)
#define OL_MODE_CALPEND (1u << 4)
#define OL_MODE_FULL_TLS (1u << 5)
#define OL_MODE_UNCLAIMED (1u << 6)

/* ---- hello feature bits (P3.3). Bit 4+ unused. CAN TX: never in v1. ---- */
#define OL_FEAT_12V (1u << 0)
#define OL_FEAT_CAN_LISTEN (1u << 1)
#define OL_FEAT_DISCOVERY (1u << 2)
#define OL_FEAT_GOVERNOR (1u << 3)

/* ---- why (P3.3) ---- */
enum {
	OL_WHY_SCHEDULED = 0,
	OL_WHY_ALERT = 1,
	OL_WHY_BOOT = 2,
	OL_WHY_AWAKE = 3,
	OL_WHY_RETRY = 4,
	OL_WHY_PROTECT = 5,
	OL_WHY_BACKLOG = 6
};

/* ---- Event types (P3.3) ---- */
enum {
	OL_EV_AWAKE_START = 1,
	OL_EV_AWAKE_END = 2,
	OL_EV_BOOT = 3,
	OL_EV_BROWNOUT = 4,
	OL_EV_PROTECT_ENTER = 5,
	OL_EV_PROTECT_EXIT = 6,
	OL_EV_SETTINGS_APPLIED = 7,
	OL_EV_ALERT = 8,
	OL_EV_CAN_ON = 9,
	OL_EV_CAN_OFF = 10,
	OL_EV_CLOCK_SET = 11,
	OL_EV_RING_OVERFLOW = 12,
	OL_EV_TRIM_APPLIED = 13,
	OL_EV_SIM = 14,
	OL_EV_CMD_REJECTED = 15,
	OL_EV_WIPED = 16
};

/* can_on reason (event 9, v1). 2 = owner command: reserved, never used in v1. */
#define OL_CAN_ON_REASON_CAR_AWAKE 1

/* ---- Alert codes (P3.6) ---- */
enum {
	OL_ALERT_LOW_WARN = 1,
	OL_ALERT_LOW_CRIT = 2,
	OL_ALERT_PROTECT = 3,
	OL_ALERT_FAST_DROP = 4,
	OL_ALERT_COUNT = 5 /* array size: codes 1..4, index 0 unused */
};

/* ---- Variants (hello key 2) ---- */
#define OL_VARIANT_12V 1u
#define OL_VARIANT_CAN4 2u

/* ---- Small helpers ---- */
static inline int32_t ol_min_i32(int32_t a, int32_t b) { return a < b ? a : b; }
static inline int32_t ol_max_i32(int32_t a, int32_t b) { return a > b ? a : b; }
static inline uint32_t ol_min_u32(uint32_t a, uint32_t b) { return a < b ? a : b; }
static inline uint32_t ol_max_u32(uint32_t a, uint32_t b) { return a > b ? a : b; }

/* Wrap-safe "a is at or after b" for uint32 uptime seconds. */
static inline bool ol_time_reached(uint32_t now, uint32_t at) { return (int32_t)(now - at) >= 0; }

/* Seconds from b to a (0 if a is before b). */
static inline uint32_t ol_elapsed(uint32_t now, uint32_t since)
{
	return ol_time_reached(now, since) ? (uint32_t)(now - since) : 0u;
}

#endif /* OL_COMMON_H */
