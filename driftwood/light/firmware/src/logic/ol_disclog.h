/*
 * Raw-frame discovery log on the 8 MB SPI NOR (D7.5). OFF by default
 * (CONFIG_OL_DISCOVERY_LOG). Used to work out the car's signals from the
 * owner's own car. It is never uploaded (P3.3): read it out over SWD.
 *
 * Circular log of 4 KB sectors. Each sector starts with a 16-byte header
 * {magic, seq, ~seq, 0}; records follow back to back:
 *   [0] total length (16..80)  [1] channel  [2] flags  [3] DLC
 *   [4..7] controller time stamp (us)  [8..11] uptime s  [12..15] CAN ID
 *   [16..] data (0..64 bytes)
 * The oldest sector is erased when the log wraps.
 */
#ifndef OL_DISCLOG_H
#define OL_DISCLOG_H

#include "ol_common.h"
#include "ol_ring.h" /* ol_flash_t */

#define OL_DLOG_MAGIC 0x31474C4FUL /* "OLG1" */
#define OL_DLOG_HDR 16u
#define OL_DLOG_REC_HDR 16u
#define OL_DLOG_REC_MAX (OL_DLOG_REC_HDR + 64u)

#define OL_DLOG_F_EXT 0x01u
#define OL_DLOG_F_FD 0x02u
#define OL_DLOG_F_BRS 0x04u
#define OL_DLOG_F_RTR 0x08u

typedef struct {
	const ol_flash_t *fl;
	uint32_t nsect;
	uint32_t cur;      /* sector being written */
	uint32_t seq;      /* its sequence number */
	uint32_t off;      /* write offset inside it */
	bool ready;
	uint32_t written;  /* records written since mount */
	uint32_t wraps;    /* sectors erased since mount */
} ol_dlog_t;

int ol_dlog_mount(ol_dlog_t *d, const ol_flash_t *fl);
int ol_dlog_append(ol_dlog_t *d, uint8_t ch, uint8_t flags, uint8_t dlc, uint32_t ts_us, uint32_t up_s,
		   uint32_t id, const uint8_t *data, uint8_t len);
/* Forget everything (release / wipe). The caller erases the flash itself (chip erase) first. */
void ol_dlog_reset(ol_dlog_t *d);

#endif /* OL_DISCLOG_H */
