/*
 * Car-awake detection state machine (D10), with resting detection (D2.1),
 * self-protect (D2.2) and the CAN-domain power decision (D7.4, D7.5).
 *
 * One call per 12V measurement. The machine never decides to power the CAN
 * domain except while the car is AWAKE (pin 16 at or above the car-awake
 * threshold), never on a timer, and never in PARKED or PROTECT.
 *
 *   BOOT --first reading--> PARKED / AWAKE / PROTECT
 *   PARKED  : reading >= awake_mv        -> AWAKE   (awake_start, CAN on)
 *             reading <  protect_mv      -> PROTECT (protect_enter, one last upload)
 *   AWAKE   : 2 readings in a row below awake_mv -> PARKED (awake_end, flush upload)
 *             (or PROTECT if the second one is below protect_mv)
 *             The CAN domain already goes off at the first reading below
 *             awake_mv, stored or from the 60 s CAN watch (OL_CAN_WATCH_S).
 *   PROTECT : reading >= protect_mv + 300 -> PARKED (protect_exit), then the
 *             PARKED rules run on the same reading.
 *
 * Skipped readings (overvoltage guard) carry no voltage and never change state.
 */
#ifndef OL_CARSM_H
#define OL_CARSM_H

#include "ol_common.h"
#include "ol_settings.h"

typedef enum {
	OL_CAR_BOOT = 0,
	OL_CAR_PARKED = 1,
	OL_CAR_AWAKE = 2,
	OL_CAR_PROTECT = 3
} ol_car_state_t;

typedef struct {
	ol_car_state_t state;
	uint8_t below_n;           /* consecutive readings below the awake threshold while AWAKE */
	bool asleep_ref;           /* asleep_since_up is valid */
	uint32_t asleep_since_up;  /* first asleep reading of the current asleep run */
	uint32_t awake_since_up;   /* when AWAKE was entered */
	bool first_after_reset;    /* next reading gets OL_FL_RESET */
	bool ov_skip_next;         /* overvoltage guard: skip the next measurement */
	bool can_on;               /* CAN domain currently requested on */
	bool can_latched_off;      /* bus silent: stay off until the next asleep -> awake */
	uint32_t can_on_since_up;
	uint32_t can_last_activity_up;
	bool can_dip_off;          /* a reading below awake_mv while AWAKE: off until it recovers */
	uint8_t can_dip_ok;        /* stored readings in a row back above awake_mv since the dip */
} ol_carsm_t;

typedef struct {
	uint32_t up;           /* uptime s of this reading */
	int32_t mv;            /* calibrated and trimmed mV; ignored when !measured */
	bool measured;         /* false: skipped by the overvoltage guard */
	bool cal_pending;      /* no factory calibration */
	bool can_fitted;       /* 4-channel CAN variant */
	uint32_t can_activity; /* frames + bus errors seen since the previous step (0 if off) */
} ol_carsm_in_t;

typedef struct {
	uint8_t flags;            /* reading flags to store with this reading */
	bool awake_start;         /* event 1, v1 = mv */
	bool awake_end;           /* event 2, v1 = awake_secs */
	uint32_t awake_secs;
	bool protect_enter;       /* event 5, v1 = mv */
	bool protect_exit;        /* event 6, v1 = mv */
	bool can_on;              /* switch the CAN domain on now (event 9) */
	bool can_off;             /* switch the CAN domain off now (event 10) */
	uint32_t can_on_secs;     /* with can_off */
	bool flush_upload;        /* car went to sleep: one upload */
	bool protect_upload;      /* entered self-protect: one last upload (why 5) */
	uint32_t next_measure_s;  /* delay until the next measurement */
} ol_carsm_out_t;

/* A CAN watch tick: a 12V check that is not stored, and the bus activity. */
typedef struct {
	uint32_t up;
	int32_t mv;            /* calibrated and trimmed mV; ignored when !measured */
	bool measured;         /* false: not sampled (radio connected, or overvoltage guard) */
	uint32_t can_activity; /* frames + bus errors since the previous call */
} ol_carsm_watch_t;

void ol_carsm_init(ol_carsm_t *sm);

/* true if the next measurement should actually sample the divider. */
bool ol_carsm_should_measure(const ol_carsm_t *sm);

void ol_carsm_step(ol_carsm_t *sm, const ol_settings_t *s, const ol_carsm_in_t *in, ol_carsm_out_t *out);

/*
 * Every OL_CAN_WATCH_S while the CAN domain is on (main.c), whatever the
 * owner's measure interval. Switches the domain off at the first reading
 * below awake_mv, and after OL_CAN_SILENT_OFF_S without bus activity
 * (latched until the next wake). Never switches it on. Returns true if it
 * went off now (the caller logs event 10 with *secs).
 */
bool ol_carsm_can_watch(ol_carsm_t *sm, const ol_settings_t *s, const ol_carsm_watch_t *in, uint32_t *secs);

/*
 * Switch the CAN domain off for a check-in: the work queue is busy for its
 * whole length, so nothing would watch the domain (or drain its FIFOs).
 * Not latched: the next stored reading powers it again if the car is still
 * awake. Returns true if it was on (the caller logs event 10 with *secs).
 */
bool ol_carsm_can_pause(ol_carsm_t *sm, uint32_t up, uint32_t *secs);

/*
 * Force the CAN domain off outside a measurement (for example a controller
 * fault). Latches off until the next asleep -> awake transition.
 * Returns true if it was on (the caller logs event 10 with *secs).
 */
bool ol_carsm_can_force_off(ol_carsm_t *sm, uint32_t up, uint32_t *secs);

#endif /* OL_CARSM_H */
