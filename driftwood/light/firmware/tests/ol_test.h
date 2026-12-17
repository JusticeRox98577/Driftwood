/* Tiny C99 test harness for the pure logic layer. No dependencies. */
#ifndef OL_TEST_H
#define OL_TEST_H

#include <stdio.h>
#include <string.h>

#include "ol_common.h"
#include "ol_ring.h"

extern int ol_t_pass;
extern int ol_t_fail;

#define CHECK(c)                                                                                 \
	do {                                                                                     \
		if (c) {                                                                         \
			ol_t_pass++;                                                             \
		} else {                                                                         \
			ol_t_fail++;                                                             \
			printf("FAIL %s:%d: %s\n", __FILE__, __LINE__, #c);                      \
		}                                                                                \
	} while (0)

#define CHECK_EQ(a, b)                                                                                   \
	do {                                                                                             \
		long long ol_a_ = (long long)(a), ol_b_ = (long long)(b);                                \
		if (ol_a_ == ol_b_) {                                                                    \
			ol_t_pass++;                                                                     \
		} else {                                                                                 \
			ol_t_fail++;                                                                     \
			printf("FAIL %s:%d: %s == %s (%lld != %lld)\n", __FILE__, __LINE__, #a, #b, ol_a_, \
			       ol_b_);                                                                   \
		}                                                                                        \
	} while (0)

/* Hex helpers */
size_t t_hex2bin(const char *hex, uint8_t *out, size_t cap);
void t_bin2hex(const uint8_t *in, size_t n, char *out);

/* SHA-256 / HMAC-SHA256 reference (tests only; the device uses PSA). */
typedef struct {
	uint32_t h[8];
	uint8_t buf[64];
	uint64_t len;
	size_t used;
} t_sha256_t;
void t_sha256_init(t_sha256_t *c);
void t_sha256_update(t_sha256_t *c, const uint8_t *p, size_t n);
void t_sha256_final(t_sha256_t *c, uint8_t out[32]);

/* MAC callback for ol_proto with a 32-byte key in ctx. */
int t_mac(void *ctx, const uint8_t label[6], const uint8_t did[8], uint32_t seq, const uint8_t *body, size_t len,
	  uint8_t mac[16]);

/* RAM flash with NOR semantics (writes can only clear bits), plus fault injection. */
typedef struct {
	uint8_t *mem;
	uint32_t size;
	uint32_t page;
	int torn_next;      /* next write: only the first 4 bytes land, then it fails */
	int fail_writes;    /* next N writes fail without writing */
	unsigned writes;
	unsigned erases;
} t_flash_t;
void t_flash_init(t_flash_t *f, ol_flash_t *ops, uint8_t *mem, uint32_t size, uint32_t page);

/* Deterministic pseudo-random numbers. */
uint32_t t_rand(uint32_t *state);

void test_settings(void);
void test_carsm(void);
void test_alerts(void);
void test_sched(void);
void test_proto(void);
void test_batch(void);
void test_ring(void);
void test_hw(void);
void test_mcp_drv(void);
void test_fwvector(void);

#endif /* OL_TEST_H */
