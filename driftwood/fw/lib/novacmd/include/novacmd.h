/* Remote commands for SuperNova (docs/nrf.md): signed on the owner's phone, checked on the nRF9151.
 *
 * The phone's key is paired in the car: the Nova screen sends it to the nRF9151 over the compute
 * module's UART (physical access to the car), never over the network. A command is accepted only if
 * it is signed by a paired phone, is for this device, has a counter above the last one used, and is
 * fresh by the network clock. The cloud only carries commands; it can't make or change one.
 * Signatures are standard Ed25519 (RFC 8032, SHA-512), which Android and iOS make natively.
 * Pure C (Monocypher's curve arithmetic + sha512.c), tested on the PC against RFC 8032. */
#ifndef NOVACMD_H
#define NOVACMD_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#define NC_MAGIC 0x4D43564Eu /* "NVCM" */
#define NC_BODY 40u
#define NC_LEN (NC_BODY + 64u)
#define NC_MAX_PHONES 4
#define NC_MAX_AGE_S 300u    /* a command is good for at most 5 minutes */
#define NC_CLOCK_SLACK_S 60u /* phone clock ahead of the network clock */
/* The phone apps' counters: the larger of the last one + 1 and 4 a second since NC_COUNTER_T0. A counter
 * far above both is refused: one paired phone could otherwise use up the numbers of all the others. */
#define NC_COUNTER_T0 1700000000u
#define NC_COUNTER_STEP 1000u

enum nc_action {
	NC_LOCK = 1,
	NC_UNLOCK = 2,
	NC_CLIMATE_ON = 3,
	NC_CLIMATE_OFF = 4,
	NC_LIGHTS = 5,
	NC_ACTION_MAX = 5,
};

enum nc_err {
	NC_OK = 0,
	NC_E_FORMAT,   /* not a command */
	NC_E_DEVICE,   /* for another car */
	NC_E_ACTION,   /* unknown action */
	NC_E_SIG,      /* not signed by a paired phone */
	NC_E_REPLAY,   /* counter not above the last one */
	NC_E_EXPIRED,  /* too old, not yet valid, valid for too long, or a counter from far in the future */
	NC_E_NO_TIME,  /* no network time yet: can't judge freshness */
	NC_E_STORAGE,  /* the counter couldn't be saved (said by the firmware, not nc_check) */
};

/* layout: magic u32 | version u8 | action u8 | arg u16 | uid[12] | counter u32 | issued u32 (Unix s)
 *         | expires u32 | phone u8 (slot) | pad[7] | signature[64] over the first 40 bytes */
struct nc_cmd {
	uint8_t action;
	uint16_t arg;
	uint8_t uid[12];
	uint32_t counter;
	uint32_t issued;
	uint32_t expires;
	uint8_t phone;
};

struct nc_state {
	uint8_t phones[NC_MAX_PHONES][32]; /* paired phone public keys; all-zero = empty */
	uint32_t last_counter;
};

bool nc_parse(const uint8_t *p, size_t len, struct nc_cmd *out);
void nc_write(const struct nc_cmd *c, uint8_t out[NC_BODY]);

/* now = network time (Unix s), 0 if not known. On NC_OK the counter is used up (state changes). */
int nc_check(struct nc_state *st, const uint8_t *p, size_t len, const uint8_t uid[12], uint32_t now,
	     struct nc_cmd *out);

/* pairing (from the compute module only): returns the slot, or -1 when all are taken */
int nc_pair(struct nc_state *st, const uint8_t pub[32]);
/* now as in nc_check: a stored counter that is too high (nothing would be accepted any more) comes down to
 * the highest one a phone can have used by now. The caller saves the phones and the counter. */
void nc_unpair_all(struct nc_state *st, uint32_t now);

const char *nc_err_text(int e);

/* standard Ed25519 (RFC 8032) */
int nc_ed25519_check(const uint8_t sig[64], const uint8_t pub[32], const uint8_t *msg, size_t len);
/* signing, for tests and tools (seed = the 32-byte private key) */
void nc_ed25519_public(uint8_t pub[32], const uint8_t seed[32]);
void nc_ed25519_sign(uint8_t sig[64], const uint8_t seed[32], const uint8_t *msg, size_t len);

#endif
