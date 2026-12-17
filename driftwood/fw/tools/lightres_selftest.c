/* Host program for "python3 fw/tools/lightres.py selftest": runs made-up CAN frames through the
 * firmware's own code, so the script is checked against real bytes and not against its own idea of them.
 *
 *   log filter + ID map   fw/lib/lightres/lightres.c (lr_frame, lr_stats)
 *   log sectors           light/firmware/src/logic/ol_disclog.c (ol_dlog_append), on a flash kept in RAM
 *
 * Usage: lightres_selftest <sectors> <sectors-out> <idmap-out> <logged-out>, frames on stdin, one a line:
 *   now_ms channel flags dlc controller_us uptime_s id datahex ("-" for no data)
 * with the log's flag bits (OL_DLOG_F_*). Writes each written sector as seq u32 + 4096 bytes, oldest
 * first, the NLR1 block, and the line numbers (from 0) of the frames the filter let into the log. */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "lightres.h"
#include "ol_disclog.h"

#define SECTOR 4096u

static uint8_t *mem;
static uint32_t mem_size;

static int f_read(void *ctx, uint32_t off, void *dst, size_t len)
{
	(void)ctx;
	if (off + len > mem_size) {
		return -1;
	}
	memcpy(dst, mem + off, len);
	return 0;
}

static int f_write(void *ctx, uint32_t off, const void *src, size_t len)
{
	(void)ctx;
	if (off + len > mem_size) {
		return -1;
	}
	for (size_t i = 0; i < len; i++) {
		mem[off + i] &= ((const uint8_t *)src)[i]; /* NOR flash: a write only clears bits */
	}
	return 0;
}

static int f_erase(void *ctx, uint32_t off, size_t len)
{
	(void)ctx;
	if (off + len > mem_size) {
		return -1;
	}
	memset(mem + off, 0xFF, len);
	return 0;
}

static uint32_t get32(const uint8_t *p)
{
	return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}

static struct lr_map map;
static uint8_t stats[LR_STATS_HDR + LR_MAX_IDS * LR_STATS_REC];

int main(int argc, char **argv)
{
	ol_flash_t fl = {f_read, f_write, f_erase, NULL, 0, SECTOR};
	ol_dlog_t d;
	char hex[160];
	unsigned long now, ch, flags, dlc, ts, up, id;
	uint32_t nsect, line = 0;
	FILE *fs, *fm, *fg;
	size_t n;

	if (argc != 5 || (nsect = (uint32_t)strtoul(argv[1], NULL, 10)) < 2u) {
		fprintf(stderr, "usage: lightres_selftest <sectors> <sectors-out> <idmap-out> <logged-out>\n");
		return 2;
	}
	mem_size = nsect * SECTOR;
	mem = malloc(mem_size);
	fs = fopen(argv[2], "wb");
	fm = fopen(argv[3], "wb");
	fg = fopen(argv[4], "w");
	if (mem == NULL || fs == NULL || fm == NULL || fg == NULL) {
		fprintf(stderr, "cannot open the output files\n");
		return 1;
	}
	memset(mem, 0xFF, mem_size);
	fl.size = mem_size;
	lr_init(&map);
	if (ol_dlog_mount(&d, &fl) != 0) {
		fprintf(stderr, "mount failed\n");
		return 1;
	}
	while (scanf("%lu %lu %lu %lu %lu %lu %lu %159s", &now, &ch, &flags, &dlc, &ts, &up, &id, hex) == 8) {
		uint8_t data[64];
		uint8_t len = 0;

		if (hex[0] != '-') {
			for (size_t i = 0; hex[i] != '\0' && hex[i + 1] != '\0' && len < 64u; i += 2) {
				unsigned int b = 0;

				sscanf(hex + i, "%2x", &b);
				data[len++] = (uint8_t)b;
			}
		}
		/* as on_frame() in research.c, then on_frame() in can_domain.c */
		if (lr_frame(&map, (uint8_t)ch, (uint32_t)id, (flags & OL_DLOG_F_EXT) != 0u, (flags & OL_DLOG_F_FD) != 0u,
			     (flags & OL_DLOG_F_BRS) != 0u, (uint8_t)dlc, data, len, (uint32_t)now)) {
			if (ol_dlog_append(&d, (uint8_t)ch, (uint8_t)flags, (uint8_t)dlc, (uint32_t)ts, (uint32_t)up,
					   (uint32_t)id, data, len) != 0) {
				fprintf(stderr, "append failed at line %u\n", (unsigned)line);
				return 1;
			}
			fprintf(fg, "%u\n", (unsigned)line);
		}
		line++;
	}
	/* the written sectors, oldest first: the sector after the current one is the oldest */
	for (uint32_t k = 1; k <= nsect; k++) {
		const uint8_t *s = mem + ((d.cur + k) % nsect) * SECTOR;

		if (get32(s) == OL_DLOG_MAGIC && get32(s + 8) == (uint32_t)~get32(s + 4)) {
			fwrite(s + 4, 1, 4, fs);
			fwrite(s, 1, SECTOR, fs);
		}
	}
	n = lr_stats(&map, stats, sizeof(stats));
	fwrite(stats, 1, n, fm);
	if (fclose(fs) != 0 || fclose(fm) != 0 || fclose(fg) != 0) {
		return 1;
	}
	free(mem);
	return 0;
}
