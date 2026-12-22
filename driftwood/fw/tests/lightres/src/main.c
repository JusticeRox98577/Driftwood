/* Nova Light research build: what gets logged, the ID map, bit rate detection. */
#include <zephyr/ztest.h>
#include <string.h>

#include "lightres.h"

static struct lr_map m;

static bool frame(uint8_t ch, uint32_t id, uint8_t b0, uint32_t t)
{
	uint8_t d[8] = {b0, 0x11, 0x22, 0x33, 0, 0, 0, 0};

	return lr_frame(&m, ch, id, false, false, false, 8, d, 8, t);
}

static void before(void *f)
{
	ARG_UNUSED(f);
	lr_init(&m);
}

ZTEST(lightres, test_filter_keeps_changes_and_a_heartbeat)
{
	zassert_true(frame(1, 0x100, 1, 0), "first frame of an ID is always logged");
	zassert_false(frame(1, 0x100, 1, 10), "unchanged, 10 ms later: not logged");
	zassert_false(frame(1, 0x100, 1, 999), "unchanged, under a second");
	zassert_true(frame(1, 0x100, 1, 1000), "unchanged for a second: logged once");
	zassert_false(frame(1, 0x100, 2, 1020), "changed, but within 50 ms of the last logged one");
	zassert_true(frame(1, 0x100, 3, 1060), "changed, 60 ms later: logged");
	zassert_true(frame(2, 0x100, 3, 1061), "the same ID on another channel is another entry");
	zassert_equal(m.ids, 2);
	zassert_equal(m.frames[0], 6);
	zassert_equal(m.frames[1], 1);
}

ZTEST(lightres, test_filter_never_loses_the_last_change)
{
	zassert_true(frame(1, 0x100, 1, 0));
	/* a door opens 20 ms later and the frame then stays the same: too soon to log, but not forgotten */
	zassert_false(frame(1, 0x100, 2, 20));
	zassert_false(frame(1, 0x100, 2, 40));
	zassert_true(frame(1, 0x100, 2, 60), "still different from the last logged frame");
	zassert_false(frame(1, 0x100, 2, 200), "logged: now it is unchanged");
	/* changed and back again within the 50 ms: nothing new */
	zassert_false(frame(1, 0x100, 3, 70));
	zassert_false(frame(1, 0x100, 2, 130));
}

ZTEST(lightres, test_map_records_ranges_and_changing_bytes)
{
	frame(1, 0x200, 10, 0);
	frame(1, 0x200, 40, 100);
	frame(1, 0x200, 25, 200);
	for (uint32_t s = 0; s < LR_SLOTS; s++) {
		const struct lr_entry *e = &m.e[s];

		if (e->ch == 1 && e->id == 0x200) {
			zassert_equal(e->count, 3);
			zassert_equal(e->min[0], 10);
			zassert_equal(e->max[0], 40);
			zassert_equal(e->changed, 0x01, "only byte 0 changed");
			zassert_equal(e->min[1], 0x11);
			return;
		}
	}
	ztest_test_fail();
}

ZTEST(lightres, test_extended_ids_are_kept_apart)
{
	uint8_t d[2] = {1, 2};

	lr_frame(&m, 1, 0x123, false, false, false, 2, d, 2, 0);
	lr_frame(&m, 1, 0x123, true, false, false, 2, d, 2, 0);
	zassert_equal(m.ids, 2);
}

ZTEST(lightres, test_too_many_ids_are_counted_not_lost_silently)
{
	for (uint32_t i = 0; i < LR_MAX_IDS + 10u; i++) {
		frame(1, i, 0, 0);
	}
	zassert_equal(m.ids, LR_MAX_IDS);
	zassert_equal(m.dropped, 10);
	zassert_false(frame(1, LR_MAX_IDS + 5u, 0, 5000), "an ID that didn't fit is never logged");
}

ZTEST(lightres, test_bad_channel_is_ignored)
{
	zassert_false(frame(0, 1, 0, 0));
	zassert_false(frame(5, 1, 0, 0));
	zassert_equal(m.ids, 0);
}

ZTEST(lightres, test_stats_block)
{
	static uint8_t out[LR_STATS_HDR + 2 * LR_STATS_REC];

	frame(3, 0x7AB, 5, 0);
	lr_errors(&m, 3, 4);
	frame(1, 0x18DAF110, 6, 0);
	zassert_equal(lr_stats(&m, out, sizeof(out)), sizeof(out));
	zassert_mem_equal(out, "NLR1", 4);
	zassert_equal(out[4], 2, "two IDs");
	zassert_equal(out[12 + 4 * 2], 1, "one frame on channel 3");
	zassert_equal(out[28 + 4 * 2], 4, "four errors on channel 3");
	zassert_equal(lr_stats(&m, out, sizeof(out) - 1), 0, "too small: nothing");
}

ZTEST(lightres, test_bit_rate_detection)
{
	struct lr_baud b = {0};

	zassert_equal(lr_baud_step(&b, 0, 0), LR_BAUD_KEEP, "idle bus: keep");
	zassert_equal(lr_baud_step(&b, 0, 30), LR_BAUD_NEXT, "only errors: the wrong rate");
	zassert_equal(b.idx, 1);
	zassert_equal(lr_baud_step(&b, 10, 20), LR_BAUD_NEXT, "frames but mostly errors: wrong data rate");
	zassert_equal(b.idx, 2);
	zassert_equal(lr_baud_step(&b, 500, 3), LR_BAUD_KEEP, "clean frames: locked");
	zassert_true(b.locked);
	zassert_equal(b.idx, 2);
	for (int i = 0; i < 20; i++) {
		lr_baud_step(&b, 0, 5);
	}
	zassert_true(b.idx < LR_RATES, "wraps through the list");

	/* one or two bad windows (the car waking) don't lose a rate that worked */
	struct lr_baud held = {.idx = 2, .locked = true};

	zassert_equal(lr_baud_step(&held, 10, 20), LR_BAUD_KEEP);
	zassert_equal(lr_baud_step(&held, 0, 5), LR_BAUD_KEEP);
	zassert_equal(lr_baud_step(&held, 300, 1), LR_BAUD_KEEP, "good again: counted from the start");
	zassert_equal(lr_baud_step(&held, 0, 5), LR_BAUD_KEEP);
	zassert_equal(lr_baud_step(&held, 0, 5), LR_BAUD_KEEP);
	zassert_equal(held.idx, 2);
	zassert_equal(lr_baud_step(&held, 0, 5), LR_BAUD_NEXT, "three in a row: the rate really changed");
	zassert_equal(held.idx, 3);
	zassert_false(held.locked);

	struct lr_baud fixed = {.idx = 3, .fixed = true};

	zassert_equal(lr_baud_step(&fixed, 0, 100), LR_BAUD_KEEP, "a rate set by the owner is never changed");
	zassert_equal(fixed.idx, 3);
}

ZTEST_SUITE(lightres, NULL, NULL, before, NULL, NULL);
