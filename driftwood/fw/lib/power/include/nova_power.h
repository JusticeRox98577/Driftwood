/* Supervisor power state machine (docs/software.md, "Power"). Pure C: call nova_power_step()
 * every 10 ms with the current inputs; apply the outputs to the GPIOs. */
#ifndef NOVA_POWER_H
#define NOVA_POWER_H

#include <stdbool.h>
#include <stdint.h>

#define NOVA_WAKE_CAN_MS 1000u        /* CAN activity this recent counts as "car awake" */
#define NOVA_SLEEP_QUIET_MS 10000u    /* switched 12 V off and no CAN this long -> shut down */
#define NOVA_BOOT_TIMEOUT_MS 90000u   /* no heartbeat this long after power-on -> reset the module */
#define NOVA_RUN_LOST_MS 30000u       /* heartbeat lost this long while running -> reset the module */
#define NOVA_SHUTDOWN_GRACE_MS 25000u /* after the module acknowledges, time for the OS to halt */
#define NOVA_SHUTDOWN_MAX_MS 30000u   /* never wait longer than this for the acknowledgement */
#define NOVA_MIN_OFF_MS 2000u         /* after a shutdown the rails stay off at least this long */
#define NOVA_HEALTHY_MS 300000u       /* running with heartbeats this long: the reset count starts again */
#define NOVA_TIME_AHEAD_MS 1000u      /* a time this little ahead of now_ms counts as now (another thread wrote it) */
#define NOVA_PWRBTN_MS 200u           /* SMARC power button pulse */
#define NOVA_RESET_MS 100u            /* SMARC reset pulse */
#define NOVA_MAX_RESETS 3u

enum nova_pstate { NOVA_P_SLEEP = 0, NOVA_P_BOOT, NOVA_P_RUN, NOVA_P_SHUTDOWN };

struct nova_power_in {
	bool sw12_on;          /* switched 12 V present (SW12_DET_N low) */
	uint32_t last_can_ms;  /* time of the last CAN frame on any bus */
	bool can_seen;         /* any CAN frame since boot */
	uint32_t last_hb_ms;   /* time of the last heartbeat from the compute module */
	bool hb_seen;          /* any heartbeat since this power-on */
	bool shutdown_ack;     /* the compute module acknowledged SHUTDOWN_REQ */
};

struct nova_power_out {
	bool rail_5v;          /* SUP_5V_OFF low */
	bool rail_3v3m;        /* EN_3V3M */
	bool smarc_pwrbtn;     /* drive SMARC_PWRBTN_N low while true */
	bool smarc_reset;      /* drive SMARC_RST_N low while true */
	bool smarc_sleep;      /* drive SMARC_SLEEP_N low while true (ask the OS to sleep/shut down) */
	bool card_run;         /* CARD_RST_N high */
	bool vid_active;       /* VID_ACTIVE high */
	bool send_shutdown_req;/* send NL_SHUTDOWN_REQ this step */
};

struct nova_power {
	enum nova_pstate state;
	uint32_t entered_ms;
	uint32_t pulse_start_ms;
	bool pulse_active;
	bool pulse_is_reset;
	bool min_off; /* SLEEP after a shutdown: NOVA_MIN_OFF_MS not over yet */
	uint32_t ack_ms;
	bool acked;
	uint8_t resets;
	uint32_t req_sent_ms;
};

void nova_power_init(struct nova_power *p, uint32_t now_ms);
/* Instead of nova_power_init() when the supervisor restarted with the rails on (watchdog, firmware update): the
 * module kept its power, so wait for its heartbeat without pressing the power button. */
void nova_power_resume(struct nova_power *p, uint32_t now_ms);
void nova_power_step(struct nova_power *p, const struct nova_power_in *in, uint32_t now_ms,
		     struct nova_power_out *out);

#endif
