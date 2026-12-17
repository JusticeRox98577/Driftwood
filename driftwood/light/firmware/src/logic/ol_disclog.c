#include "ol_disclog.h"

#include <string.h>

static void put32(uint8_t *p, uint32_t v)
{
	p[0] = (uint8_t)v;
	p[1] = (uint8_t)(v >> 8);
	p[2] = (uint8_t)(v >> 16);
	p[3] = (uint8_t)(v >> 24);
}

static uint32_t get32(const uint8_t *p)
{
	return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}

static int read_hdr(const ol_dlog_t *d, uint32_t s, uint32_t *seq)
{
	uint8_t h[OL_DLOG_HDR];
	int rc = d->fl->read(d->fl->ctx, s * d->fl->page_size, h, sizeof(h));

	if (rc != 0) {
		return rc;
	}
	if (get32(h) != OL_DLOG_MAGIC || get32(h + 8) != (uint32_t)~get32(h + 4)) {
		return 1; /* no header */
	}
	*seq = get32(h + 4);
	return 0;
}

static int open_sector(ol_dlog_t *d, uint32_t s, uint32_t seq)
{
	uint8_t h[OL_DLOG_HDR];
	int rc = d->fl->erase(d->fl->ctx, s * d->fl->page_size, d->fl->page_size);

	if (rc != 0) {
		return rc;
	}
	put32(h, (uint32_t)OL_DLOG_MAGIC);
	put32(h + 4, seq);
	put32(h + 8, ~seq);
	put32(h + 12, 0);
	rc = d->fl->write(d->fl->ctx, s * d->fl->page_size, h, sizeof(h));
	if (rc != 0) {
		return rc;
	}
	d->cur = s;
	d->seq = seq;
	d->off = OL_DLOG_HDR;
	return 0;
}

void ol_dlog_reset(ol_dlog_t *d)
{
	d->ready = false;
	d->cur = 0;
	d->seq = 0;
	d->off = 0;
}

int ol_dlog_mount(ol_dlog_t *d, const ol_flash_t *fl)
{
	uint32_t s, seq, best_seq = 0;
	bool any = false;
	int rc;

	d->fl = fl;
	d->written = 0;
	d->wraps = 0;
	ol_dlog_reset(d);
	if (fl->page_size < OL_DLOG_HDR + OL_DLOG_REC_MAX || fl->size / fl->page_size < 2u) {
		return -22;
	}
	d->nsect = fl->size / fl->page_size;
	for (s = 0; s < d->nsect; s++) {
		rc = read_hdr(d, s, &seq);
		if (rc < 0) {
			return rc;
		}
		if (rc == 0 && (!any || seq > best_seq)) {
			best_seq = seq;
			d->cur = s;
			any = true;
		}
	}
	if (!any) {
		rc = open_sector(d, 0, 1);
		if (rc != 0) {
			return rc;
		}
	} else {
		/* Walk the records of the newest sector to find its end. */
		uint32_t off = OL_DLOG_HDR;

		d->seq = best_seq;
		while (off + OL_DLOG_REC_HDR <= fl->page_size) {
			uint8_t len;

			rc = fl->read(fl->ctx, d->cur * fl->page_size + off, &len, 1);
			if (rc != 0) {
				return rc;
			}
			if (len == 0xFFu || len < OL_DLOG_REC_HDR || len > OL_DLOG_REC_MAX || off + len > fl->page_size) {
				break;
			}
			off += len;
		}
		d->off = off;
	}
	d->ready = true;
	return 0;
}

int ol_dlog_append(ol_dlog_t *d, uint8_t ch, uint8_t flags, uint8_t dlc, uint32_t ts_us, uint32_t up_s,
		   uint32_t id, const uint8_t *data, uint8_t len)
{
	uint8_t rec[OL_DLOG_REC_MAX];
	uint32_t total;
	int rc;

	if (!d->ready) {
		return -1;
	}
	if (len > 64u) {
		len = 64u;
	}
	total = OL_DLOG_REC_HDR + len;
	if (d->off + total > d->fl->page_size) {
		uint32_t next = (d->cur + 1u) % d->nsect;
		uint32_t seq;

		/* The sector about to be reused may be older log data: it is erased (wrap). */
		if (read_hdr(d, next, &seq) == 0) {
			d->wraps++;
		}
		rc = open_sector(d, next, d->seq + 1u);
		if (rc != 0) {
			d->ready = false;
			return rc;
		}
	}
	rec[0] = (uint8_t)total;
	rec[1] = ch;
	rec[2] = flags;
	rec[3] = dlc;
	put32(rec + 4, ts_us);
	put32(rec + 8, up_s);
	put32(rec + 12, id);
	if (len > 0u) {
		memcpy(rec + OL_DLOG_REC_HDR, data, len);
	}
	rc = d->fl->write(d->fl->ctx, d->cur * d->fl->page_size + d->off, rec, total);
	if (rc != 0) {
		d->ready = false;
		return rc;
	}
	d->off += total;
	d->written++;
	return 0;
}
