#include "ol_test.h"

int ol_t_pass;
int ol_t_fail;

size_t t_hex2bin(const char *hex, uint8_t *out, size_t cap)
{
	size_t n = 0;

	while (hex[0] != '\0' && hex[1] != '\0' && n < cap) {
		unsigned v = 0;
		int i;

		for (i = 0; i < 2; i++) {
			char c = hex[i];

			v <<= 4;
			if (c >= '0' && c <= '9') {
				v |= (unsigned)(c - '0');
			} else if (c >= 'a' && c <= 'f') {
				v |= (unsigned)(c - 'a' + 10);
			} else if (c >= 'A' && c <= 'F') {
				v |= (unsigned)(c - 'A' + 10);
			}
		}
		out[n++] = (uint8_t)v;
		hex += 2;
	}
	return n;
}

void t_bin2hex(const uint8_t *in, size_t n, char *out)
{
	static const char d[] = "0123456789abcdef";
	size_t i;

	for (i = 0; i < n; i++) {
		out[2 * i] = d[in[i] >> 4];
		out[2 * i + 1] = d[in[i] & 15u];
	}
	out[2 * n] = '\0';
}

/* ---- SHA-256 (FIPS 180-4) ---- */

static const uint32_t K[64] = {
	0x428a2f98u, 0x71374491u, 0xb5c0fbcfu, 0xe9b5dba5u, 0x3956c25bu, 0x59f111f1u, 0x923f82a4u, 0xab1c5ed5u,
	0xd807aa98u, 0x12835b01u, 0x243185beu, 0x550c7dc3u, 0x72be5d74u, 0x80deb1feu, 0x9bdc06a7u, 0xc19bf174u,
	0xe49b69c1u, 0xefbe4786u, 0x0fc19dc6u, 0x240ca1ccu, 0x2de92c6fu, 0x4a7484aau, 0x5cb0a9dcu, 0x76f988dau,
	0x983e5152u, 0xa831c66du, 0xb00327c8u, 0xbf597fc7u, 0xc6e00bf3u, 0xd5a79147u, 0x06ca6351u, 0x14292967u,
	0x27b70a85u, 0x2e1b2138u, 0x4d2c6dfcu, 0x53380d13u, 0x650a7354u, 0x766a0abbu, 0x81c2c92eu, 0x92722c85u,
	0xa2bfe8a1u, 0xa81a664bu, 0xc24b8b70u, 0xc76c51a3u, 0xd192e819u, 0xd6990624u, 0xf40e3585u, 0x106aa070u,
	0x19a4c116u, 0x1e376c08u, 0x2748774cu, 0x34b0bcb5u, 0x391c0cb3u, 0x4ed8aa4au, 0x5b9cca4fu, 0x682e6ff3u,
	0x748f82eeu, 0x78a5636fu, 0x84c87814u, 0x8cc70208u, 0x90befffau, 0xa4506cebu, 0xbef9a3f7u, 0xc67178f2u};

#define ROR(x, n) (((x) >> (n)) | ((x) << (32u - (n))))

static void sha_block(t_sha256_t *c, const uint8_t *p)
{
	uint32_t w[64], a, b, cc, d, e, f, g, h, t1, t2;
	int i;

	for (i = 0; i < 16; i++) {
		w[i] = ((uint32_t)p[4 * i] << 24) | ((uint32_t)p[4 * i + 1] << 16) | ((uint32_t)p[4 * i + 2] << 8) |
		       p[4 * i + 3];
	}
	for (i = 16; i < 64; i++) {
		uint32_t s0 = ROR(w[i - 15], 7) ^ ROR(w[i - 15], 18) ^ (w[i - 15] >> 3);
		uint32_t s1 = ROR(w[i - 2], 17) ^ ROR(w[i - 2], 19) ^ (w[i - 2] >> 10);

		w[i] = w[i - 16] + s0 + w[i - 7] + s1;
	}
	a = c->h[0];
	b = c->h[1];
	cc = c->h[2];
	d = c->h[3];
	e = c->h[4];
	f = c->h[5];
	g = c->h[6];
	h = c->h[7];
	for (i = 0; i < 64; i++) {
		t1 = h + (ROR(e, 6) ^ ROR(e, 11) ^ ROR(e, 25)) + ((e & f) ^ (~e & g)) + K[i] + w[i];
		t2 = (ROR(a, 2) ^ ROR(a, 13) ^ ROR(a, 22)) + ((a & b) ^ (a & cc) ^ (b & cc));
		h = g;
		g = f;
		f = e;
		e = d + t1;
		d = cc;
		cc = b;
		b = a;
		a = t1 + t2;
	}
	c->h[0] += a;
	c->h[1] += b;
	c->h[2] += cc;
	c->h[3] += d;
	c->h[4] += e;
	c->h[5] += f;
	c->h[6] += g;
	c->h[7] += h;
}

void t_sha256_init(t_sha256_t *c)
{
	static const uint32_t h0[8] = {0x6a09e667u, 0xbb67ae85u, 0x3c6ef372u, 0xa54ff53au,
				       0x510e527fu, 0x9b05688cu, 0x1f83d9abu, 0x5be0cd19u};

	memcpy(c->h, h0, sizeof(h0));
	c->len = 0;
	c->used = 0;
}

void t_sha256_update(t_sha256_t *c, const uint8_t *p, size_t n)
{
	c->len += n;
	while (n > 0u) {
		size_t k = 64u - c->used;

		if (k > n) {
			k = n;
		}
		memcpy(c->buf + c->used, p, k);
		c->used += k;
		p += k;
		n -= k;
		if (c->used == 64u) {
			sha_block(c, c->buf);
			c->used = 0;
		}
	}
}

void t_sha256_final(t_sha256_t *c, uint8_t out[32])
{
	uint64_t bits = c->len * 8u;
	uint8_t pad = 0x80u, z = 0, lb[8];
	int i;

	t_sha256_update(c, &pad, 1);
	while (c->used != 56u) {
		t_sha256_update(c, &z, 1);
	}
	for (i = 0; i < 8; i++) {
		lb[i] = (uint8_t)(bits >> (56 - 8 * i));
	}
	t_sha256_update(c, lb, 8);
	for (i = 0; i < 8; i++) {
		out[4 * i] = (uint8_t)(c->h[i] >> 24);
		out[4 * i + 1] = (uint8_t)(c->h[i] >> 16);
		out[4 * i + 2] = (uint8_t)(c->h[i] >> 8);
		out[4 * i + 3] = (uint8_t)c->h[i];
	}
}

int t_mac(void *ctx, const uint8_t label[6], const uint8_t did[8], uint32_t seq, const uint8_t *body, size_t len,
	  uint8_t mac[16])
{
	const uint8_t *key = (const uint8_t *)ctx;
	uint8_t k[64], inner[32], outer[32], sb[4];
	t_sha256_t c;
	int i;

	memset(k, 0, sizeof(k));
	memcpy(k, key, 32);
	for (i = 0; i < 64; i++) {
		k[i] ^= 0x36u;
	}
	sb[0] = (uint8_t)(seq >> 24);
	sb[1] = (uint8_t)(seq >> 16);
	sb[2] = (uint8_t)(seq >> 8);
	sb[3] = (uint8_t)seq;
	t_sha256_init(&c);
	t_sha256_update(&c, k, 64);
	t_sha256_update(&c, label, 6);
	t_sha256_update(&c, did, 8);
	t_sha256_update(&c, sb, 4);
	t_sha256_update(&c, body, len);
	t_sha256_final(&c, inner);
	for (i = 0; i < 64; i++) {
		k[i] ^= 0x36u ^ 0x5cu;
	}
	t_sha256_init(&c);
	t_sha256_update(&c, k, 64);
	t_sha256_update(&c, inner, 32);
	t_sha256_final(&c, outer);
	memcpy(mac, outer, 16);
	return 0;
}

/* ---- RAM flash ---- */

static int fl_read(void *ctx, uint32_t off, void *dst, size_t len)
{
	t_flash_t *f = (t_flash_t *)ctx;

	if (off > f->size || len > f->size - off) {
		return -5;
	}
	memcpy(dst, f->mem + off, len);
	return 0;
}

static int fl_write(void *ctx, uint32_t off, const void *src, size_t len)
{
	t_flash_t *f = (t_flash_t *)ctx;
	const uint8_t *s = (const uint8_t *)src;
	size_t i, n = len;

	if (off > f->size || len > f->size - off) {
		return -5;
	}
	if (f->fail_writes > 0) {
		f->fail_writes--;
		return -5;
	}
	if (f->torn_next) {
		f->torn_next = 0;
		n = len < 4u ? len : 4u;
	}
	for (i = 0; i < n; i++) {
		f->mem[off + i] &= s[i]; /* NOR: program can only clear bits */
	}
	f->writes++;
	return n == len ? 0 : -5;
}

static int fl_erase(void *ctx, uint32_t off, size_t len)
{
	t_flash_t *f = (t_flash_t *)ctx;

	if (off % f->page != 0u || len % f->page != 0u || off > f->size || len > f->size - off) {
		return -22;
	}
	memset(f->mem + off, 0xff, len);
	f->erases++;
	return 0;
}

void t_flash_init(t_flash_t *f, ol_flash_t *ops, uint8_t *mem, uint32_t size, uint32_t page)
{
	f->mem = mem;
	f->size = size;
	f->page = page;
	f->torn_next = 0;
	f->fail_writes = 0;
	f->writes = 0;
	f->erases = 0;
	memset(mem, 0xff, size);
	ops->read = fl_read;
	ops->write = fl_write;
	ops->erase = fl_erase;
	ops->ctx = f;
	ops->size = size;
	ops->page_size = page;
}

uint32_t t_rand(uint32_t *s)
{
	/* xorshift32 */
	uint32_t x = *s;

	x ^= x << 13;
	x ^= x >> 17;
	x ^= x << 5;
	*s = x;
	return x;
}
