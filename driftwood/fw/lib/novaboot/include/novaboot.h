/* Nova boot: signed firmware images, developer certificates and the update protocol, for the supervisor
 * and card bootloaders. Pure C (Monocypher for EdDSA + BLAKE2b), no Zephyr calls: unit tested on the PC.
 * docs/updates.md explains the scheme. */
#ifndef NOVABOOT_H
#define NOVABOOT_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

/* An app slot starts with a 256-byte header area; the app's vector table follows it. */
#define NB_HDR_AREA 0x100u /* supervisor and video card */
/* The header area before the app's vector table: 0x100 on the STM32G0s; 0x200 on the nRF9151, whose
 * vector table (TF-M's) must sit on a 512-byte boundary. */
#define NB_HDR_AREA_FOR(target) ((target) == 3 ? 0x200u : NB_HDR_AREA)
#define NB_HDR_LEN 64u
#define NB_SIG_LEN 64u
#define NB_KEY_LEN 32u
#define NB_UID_LEN 12u /* STM32 96-bit unique device ID */

#define NB_IMG_MAGIC 0x4D49564Eu  /* "NVIM" */
#define NB_CERT_MAGIC 0x4344564Eu /* "NVDC" */

enum nb_target { NB_T_SUPERVISOR = 1, NB_T_CARD = 2, NB_T_NRF = 3 /* SuperNova's nRF9151 (bootloader not ported yet) */ };
enum nb_signer { NB_SIGNER_ROOT = 0, NB_SIGNER_DEV = 1 };

/* Image header, little-endian, at the start of the slot. The signature (64 bytes) follows at offset 64.
 * Signed message: BLAKE2b-64(header[0..63] || code[0..size)), where code starts at NB_HDR_AREA_FOR(target). */
struct nb_header {
	uint32_t magic;
	uint8_t hdr_version; /* 1 */
	uint8_t target;      /* enum nb_target */
	uint8_t signer;      /* enum nb_signer */
	uint8_t flags;
	uint32_t version;    /* major << 24 | minor << 16 | patch */
	uint32_t size;       /* code bytes after the header area */
	uint32_t cert_serial;/* developer images: the certificate they were signed under; 0 for root */
	char name[24];       /* free text, e.g. "supervisor 0.2.0" */
	uint8_t reserved[20];
};

/* Developer certificate: the owner (root key) allows one developer key to install its own firmware on
 * one device (its UID), for the targets in the mask. Stored in the device's storage partition. */
#define NB_CERT_BODY 96u
#define NB_CERT_LEN (NB_CERT_BODY + NB_SIG_LEN)
struct nb_cert {
	uint32_t magic;
	uint8_t version;    /* 1 */
	uint8_t targets;    /* bit n = enum nb_target n */
	uint16_t lease;     /* starts of developer firmware allowed per renewal; 0 = no lease (never expires) */
	uint32_t serial;    /* chosen by the owner, never 0; lets a certificate be named and revoked */
	uint8_t uid[NB_UID_LEN];
	uint8_t dev_key[NB_KEY_LEN];
	char holder[40];    /* who it was issued to */
	uint8_t sig[NB_SIG_LEN]; /* root signature over the first 96 bytes */
};

enum nb_err {
	NB_OK = 0,
	NB_E_MAGIC,        /* no image / not an image */
	NB_E_TARGET,       /* image for another chip */
	NB_E_SIZE,         /* does not fit the slot */
	NB_E_SIG,          /* signature does not match */
	NB_E_NO_CERT,      /* developer image, but no developer certificate on this device */
	NB_E_CERT,         /* certificate damaged or not signed by the owner */
	NB_E_CERT_DEVICE,  /* certificate is for another device */
	NB_E_CERT_TARGET,  /* certificate does not cover this chip */
	NB_E_CERT_SERIAL,  /* image signed under a different certificate */
	NB_E_SEQUENCE,     /* update messages out of order */
	NB_E_FLASH,        /* erase / write failed */
	NB_E_ARG,          /* bad message */
	NB_E_REVOKED,      /* the developer certificate was revoked */
	NB_E_LEASE,        /* the developer lease ran out: needs a renewal from the server */
	NB_E_TOKEN,        /* renewal / revocation token damaged, unsigned or for another device */
};

/* Lease tokens, signed by the lease key (on the server) or the owner key: renew a developer
 * certificate's lease, or revoke it. Bound to one device and one certificate serial. */
#define NB_TOKEN_MAGIC 0x544C564Eu /* "NVLT" */
#define NB_TOKEN_BODY 32u
#define NB_TOKEN_LEN (NB_TOKEN_BODY + NB_SIG_LEN)
enum nb_token_kind { NB_TOKEN_RENEW = 1, NB_TOKEN_REVOKE = 2 };
struct nb_token {
	uint32_t magic;
	uint8_t version;     /* 1 */
	uint8_t kind;        /* enum nb_token_kind */
	uint32_t serial;     /* certificate serial */
	uint8_t uid[NB_UID_LEN];
	uint32_t until;      /* renew: developer starts allowed while the start count is below this */
	uint32_t issued;     /* server time (Unix seconds), for the records */
	uint8_t sig[NB_SIG_LEN];
};
bool nb_token_read(const uint8_t *p, struct nb_token *t);
void nb_token_write(const struct nb_token *t, uint8_t out[NB_TOKEN_LEN]);
int nb_token_check(const struct nb_token *t, const uint8_t lease_pub[NB_KEY_LEN], const uint8_t owner_pub[NB_KEY_LEN],
		   const uint8_t uid[NB_UID_LEN]);

const char *nb_err_text(int e);

/* Parse the header at the start of a slot (no signature check). */
bool nb_header_read(const uint8_t *slot, struct nb_header *h);
void nb_header_write(const struct nb_header *h, uint8_t out[NB_HDR_LEN]);

/* The signed digest of an image. */
void nb_digest(const uint8_t hdr[NB_HDR_LEN], const uint8_t *code, uint32_t size, uint8_t out[64]);

bool nb_cert_read(const uint8_t *p, struct nb_cert *c);
void nb_cert_write(const struct nb_cert *c, uint8_t out[NB_CERT_LEN]);
/* Certificate signed by the owner and issued for this device. */
int nb_cert_check(const struct nb_cert *c, const uint8_t root_pub[NB_KEY_LEN], const uint8_t uid[NB_UID_LEN]);

/* Is the image in this (memory-mapped) slot allowed to run on this device? cert may be NULL. */
int nb_verify(const uint8_t *slot, uint32_t slot_size, uint8_t target, const uint8_t root_pub[NB_KEY_LEN],
	      const struct nb_cert *cert, const uint8_t uid[NB_UID_LEN]);

/* ---- update protocol (runs in the bootloader, over the Nova link framing) ---------------------- */

enum nb_msg {
	NB_BOOT_ENTER = 0x50, /* host -> app: restart into the bootloader. payload: target u8 */
	NB_BL_HELLO = 0x51,   /* bootloader -> host, twice a second while waiting */
	NB_BL_BEGIN = 0x52,   /* host -> bl: header + signature (128 bytes) */
	NB_BL_DATA = 0x53,    /* host -> bl: offset u32 + up to NB_CHUNK bytes of code */
	NB_BL_END = 0x54,     /* host -> bl: check the signature; the slot is valid only if it passes */
	NB_BL_RESULT = 0x55,  /* bl -> host: request type u8, error u8, next offset u32 */
	NB_BL_CERT_SET = 0x56,/* host -> bl: install a developer certificate (160 bytes) */
	NB_BL_CERT_CLEAR = 0x57, /* host -> bl: remove the developer certificate (lock the device again) */
	NB_BL_RUN = 0x58,     /* host -> bl: start the app */
	NB_BL_TOKEN = 0x59,   /* host -> bl: a lease renewal or revocation token (96 bytes) */
};
/* At every start the bootloader sends one HELLO and listens this long for tokens before starting the app,
 * so renewals and revocations reach it whatever firmware runs afterwards. */
#define NB_BOOT_LISTEN_MS 300u
#define NB_CHUNK 256u
#define NB_BL_VERSION 1u

/* Flash the protocol writes to: a slot and the certificate page, both memory-mapped for reading. */
struct nb_flash {
	const uint8_t *slot;   /* mapped slot */
	uint32_t slot_size;
	const uint8_t *cert;   /* mapped certificate page */
	uint32_t page;         /* erase granularity */
	uint32_t align;        /* write granularity (8 on STM32G0) */
	int (*erase_slot)(void *ctx, uint32_t off, uint32_t len);
	int (*write_slot)(void *ctx, uint32_t off, const uint8_t *data, uint32_t len);
	int (*erase_cert)(void *ctx);
	int (*write_cert)(void *ctx, const uint8_t *data, uint32_t len);
	/* three state pages: 0 the lease token (and the count while page 1 is renewed), 1 the developer start
	 * counter, 2 revoked serials */
	const uint8_t *state;
	int (*erase_state)(void *ctx, uint32_t page);
	int (*write_state)(void *ctx, uint32_t off, const uint8_t *data, uint32_t len);
	void *ctx;
};

struct nb_session {
	const struct nb_flash *f;
	uint8_t target;
	const uint8_t *root_pub;
	const uint8_t *lease_pub; /* may be NULL: then only owner-signed tokens are accepted */
	const uint8_t *uid;
	bool active;          /* between BEGIN and END */
	bool ended;           /* END was handled; end_err answers a repeated END until the next BEGIN */
	uint8_t end_err;
	uint8_t area[NB_HDR_LEN + NB_SIG_LEN]; /* header + signature, written to the slot at END */
	uint32_t size;        /* code size from the header */
	uint32_t next;        /* next code offset expected */
	uint8_t pend[16];     /* bytes waiting for a full write unit */
	uint32_t npend;
	bool run_req;         /* RUN accepted: the bootloader should start the app */
	int8_t valid;         /* slot check result cache: -1 unknown, else enum nb_err (checking takes ~1 s on an M0+) */
};

void nb_session_init(struct nb_session *s, const struct nb_flash *f, uint8_t target, const uint8_t *root_pub,
		     const uint8_t *lease_pub, const uint8_t *uid);
/* The developer certificate stored on the device, if any and valid. */
bool nb_session_cert(const struct nb_session *s, struct nb_cert *out);
/* Handle one message; writes the reply payload (BL_RESULT) to out and returns its length (0 = none). */
size_t nb_session_handle(struct nb_session *s, uint8_t type, const uint8_t *p, size_t len, uint8_t *out, size_t cap);
/* HELLO payload (35 bytes): bl version, target, uid[12], slot valid, cert serial u32, app version u32,
 * signer u8 (0 owner, 1 developer), developer starts u32, lease until u32, cert lease u16, start check u8
 * (enum nb_err: may the app start). */
size_t nb_hello(struct nb_session *s, uint8_t *out, size_t cap);

/* May the image in the slot start? Applies the signature, revocation and lease rules. When count is
 * true and the image is a developer's, one start is counted. */
int nb_may_start(struct nb_session *s, bool count);
uint32_t nb_dev_starts(const struct nb_flash *f);
uint32_t nb_lease_until(const struct nb_session *s, uint32_t serial);
bool nb_revoked(const struct nb_flash *f, uint32_t serial);

/* ---- staged updates (a Nova Light fetches its own update over LTE) ------------------------------
 * The firmware downloads a signed .nova file, exactly as published, into a staging area of the chip's
 * own flash. At every start, before anything else, the bootloader calls nb_stage_install: if the staged
 * image is owner-signed for this chip and newer than the installed one, it is copied over the slot and
 * checked again; only then is the staging area cleared. Power lost half way: the staged image is still
 * there and newer, so the next start copies it again. A developer's own build is never replaced. */
enum nb_stage_result {
	NB_STAGE_NONE = 0,      /* nothing staged */
	NB_STAGE_INSTALLED = 1, /* copied, checked, staging cleared */
	NB_STAGE_REFUSED = 2,   /* not signed by the owner, for another chip, not newer, or a developer build is
				 * installed: staging cleared, slot untouched */
	NB_STAGE_FAILED = 3,    /* a flash error while copying: staging kept, tried again at the next start */
};
/* staging: the mapped staging area; erase_stage clears its first page. buf: scratch for one copy step
 * (a multiple of f->align). */
int nb_stage_install(const struct nb_flash *f, const uint8_t *staging, uint32_t staging_size, uint8_t target,
		     const uint8_t root_pub[NB_KEY_LEN], const uint8_t uid[NB_UID_LEN],
		     int (*erase_stage)(void *ctx), uint8_t *buf, uint32_t buf_len);

#endif
