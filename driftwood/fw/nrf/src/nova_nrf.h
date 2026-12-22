/* New Nova firmware for SuperNova's nRF9151 (docs/nrf.md): shared state between the parts. */
#ifndef NOVA_NRF_H
#define NOVA_NRF_H

#include <zephyr/kernel.h>
#include <stdbool.h>
#include <stdint.h>

#include "novalink.h"

/* link.c: a Nova link on one UART (the same framing as everywhere else) */
struct nlink {
	const struct device *uart;
	struct ring_buf rb;
	uint8_t rbuf[1024];
	struct nl_rx rx;
	uint8_t seq;
	struct k_mutex tx;
	uint8_t out[NL_MAX_FRAME]; /* the frame being sent, under tx */
	bool off;                  /* suspended: the other end is switched off */
};
/* Given by the receive interrupts: the main loop sleeps on it. */
extern struct k_sem link_rx;
void link_suspend(struct nlink *l, bool off);
void link_init(struct nlink *l, const struct device *uart, nl_frame_cb cb);
void link_poll(struct nlink *l);
void link_send(struct nlink *l, uint8_t type, const uint8_t *p, size_t len);
extern struct nlink to_smarc, to_sup;

/* what the car and the modem say, for status and check-ins */
struct nova_state {
	/* from the supervisor */
	uint8_t gear;          /* enum nova_gear values: 0 unknown, 1 P, 2 R, 3 N, 4 D */
	uint16_t speed_centikmh;
	bool ignition;
	uint16_t v12_mv;
	uint8_t power_state;
	bool sup_seen;
	uint32_t sup_s;        /* uptime (s) of its last car state */
	/* modem */
	uint8_t lte;           /* 0 off, 1 searching, 2 home, 3 roaming, 4 denied */
	int16_t rsrp_dbm;
	bool fix;              /* a fix since start-up; whether it still counts: gnss_fix() */
	int32_t lat_e7, lon_e7;
	uint32_t fix_s;        /* uptime (s) of the last valid fix */
	uint32_t last_checkin_ms;
	bool checked_in;
	/* remote commands */
	uint8_t last_cmd_action, last_cmd_result;
};
extern struct nova_state nova;
uint32_t nova_up_s(void);
/* The supervisor's car state is recent (it reports every 100 ms, once a minute while the car sleeps). An
 * older one says nothing about the car now: unknown gear and speed, ignition off. */
bool nova_sup_fresh(void);
bool nova_ignition(void);
extern uint8_t nova_uid[12];

/* lte.c */
int lte_start(void);
uint32_t nova_time(void);  /* network time (Unix s), 0 until known */
int16_t lte_rsrp(void);
bool lte_registered(void);
/* From the modem thread: switches LTE off while the car is off and there is no network, and on again
 * (with growing pauses, or with the ignition). Returns the seconds until it wants to be called again. */
uint32_t lte_update(bool ignition);

/* gnss.c */
int gnss_start(void);
void gnss_update(bool ignition); /* from the modem thread: periodic fixes / one last fix */
bool gnss_fix(void);             /* the stored position is where the car is */

/* cloud.c: the modem thread. Check-ins with telemetry; the reply may carry remote commands */
void cloud_start(void);
void cloud_wake(void); /* something changed (registration, ignition, modem crash): look now. Any context */

/* remote.c */
int remote_init(void);
void remote_command(const uint8_t *p, size_t len);
void remote_tx_result(const uint8_t *p, size_t len);
int remote_pair(const uint8_t *pub, size_t len); /* slot, or -1 */
uint32_t remote_counter(void);
uint8_t remote_phones(void);

#endif
