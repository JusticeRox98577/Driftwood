#ifndef NOVA_SHA512_H
#define NOVA_SHA512_H
#include <stddef.h>
#include <stdint.h>
struct sha512 {
	uint64_t h[8];
	uint8_t buf[128];
	size_t n;
	uint64_t total;
};
void sha512_init(struct sha512 *c);
void sha512_update(struct sha512 *c, const uint8_t *p, size_t len);
void sha512_final(struct sha512 *c, uint8_t out[64]);
#endif
