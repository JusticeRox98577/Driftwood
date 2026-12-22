/* Nova Light check-ins: the body the server reads, the reply the Light trusts. */
#include <zephyr/ztest.h>
#include <string.h>

#include "light_ci.h"

static const struct light_ci_status st = {
	.uid = {0x7e, 0x57, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1},
	.fw = 0x10000,
	.v12_mv = 12610,
	.awake = false,
	.state = 1,
	.rsrp_dbm = -97,
	.budget_kb = 41,
	.alerts = 0,
};

ZTEST(lightci, test_status_only)
{
	char b[512];
	size_t n = light_ci_build(b, sizeof(b), &st, NULL, NULL, 0);

	zassert_true(n > 0);
	zassert_equal(n, strlen(b));
	zassert_not_null(strstr(b, "\"uid\":\"7e5700000000000000000001\""));
	zassert_not_null(strstr(b, "\"kind\":\"light\""));
	zassert_not_null(strstr(b, "\"v12\":12610,\"ignition\":0,\"state\":1,\"rsrp\":-97"));
	zassert_is_null(strstr(b, "\"r\":"), "no readings, no list");
	zassert_equal(b[n - 1], '}');
}

ZTEST(lightci, test_readings)
{
	char b[512];
	const ol_rec_t r[2] = {{.t = 1795000000u, .mv = 12610, .fl = 2}, {.t = 1795000300u, .mv = 12600, .fl = 2}};
	const uint32_t rn[2] = {41, 42};
	size_t n = light_ci_build(b, sizeof(b), &st, r, rn, 2);

	zassert_true(n > 0);
	zassert_not_null(strstr(b, "\"rn\":[41,42],\"r\":[[1795000000,12610,2],[1795000300,12600,2]]}"));
}

ZTEST(lightci, test_clock_fixes_this_boots_readings)
{
	/* booted 100 s ago as boot 7; the clock is known now */
	ol_rec_t r[4] = {
		{.t = 1795000000u, .mv = 12600, .fl = 2, .boot8 = 7},              /* had the clock */
		{.t = 40, .mv = 12610, .fl = 2 | OL_FL_NOCLOCK, .boot8 = 7},       /* this boot, before the clock */
		{.t = 40, .mv = 12620, .fl = 2 | OL_FL_NOCLOCK, .boot8 = 6},       /* an older boot */
		{.t = 101, .mv = 12630, .fl = 2 | OL_FL_NOCLOCK, .boot8 = 7},      /* later than now: not this boot */
	};

	light_ci_clock(r, 4, 7, 100, (int64_t)1795000900 - 100);
	zassert_equal(r[0].t, 1795000000u);
	zassert_equal(r[0].fl, 2);
	zassert_equal(r[1].t, 1795000840u);
	zassert_equal(r[1].fl, 2);
	zassert_equal(r[2].t, 40u);
	zassert_equal(r[2].fl, 2 | OL_FL_NOCLOCK);
	zassert_equal(r[3].t, 101u);
	zassert_equal(r[3].fl, 2 | OL_FL_NOCLOCK);
}

ZTEST(lightci, test_too_small_is_refused)
{
	char b[64];

	zassert_equal(light_ci_build(b, sizeof(b), &st, NULL, NULL, 0), 0);
}

ZTEST(lightci, test_full_batch_fits)
{
	static char b[LIGHT_CI_BODY_MAX];
	static ol_rec_t r[LIGHT_CI_MAX_READINGS];
	static uint32_t rn[LIGHT_CI_MAX_READINGS];

	for (unsigned int i = 0; i < LIGHT_CI_MAX_READINGS; i++) {
		r[i] = (ol_rec_t){.t = 4000000000u, .mv = 65535, .fl = 127};
		rn[i] = 4000000000u + i;
	}
	zassert_true(light_ci_build(b, sizeof(b), &st, r, rn, LIGHT_CI_MAX_READINGS) > 0,
		     "the largest batch must fit the body buffer");
}

ZTEST(lightci, test_reply)
{
	struct light_ci_reply r;
	const char *ok = " {\"ok\":true,\"commands\":[],\"ack\":42 ,\"t\":1795000400,\"x\":{\"ack\":1}}";

	zassert_true(light_ci_parse(ok, strlen(ok), &r));
	zassert_true(r.has_ack);
	zassert_equal(r.ack, 42);
	zassert_true(r.has_time);
	zassert_equal(r.time, 1795000400u);
}

ZTEST(lightci, test_reply_without_ack)
{
	struct light_ci_reply r;
	const char *s = "{\"commands\":[\"ab\",\"cd\"]}";

	zassert_true(light_ci_parse(s, strlen(s), &r));
	zassert_false(r.has_ack);
	zassert_false(r.has_time);
}

ZTEST(lightci, test_bad_replies_ack_nothing)
{
	struct light_ci_reply r;
	const char *bad[] = {"", "[]", "{\"ack\":", "{\"ack\":-1}", "{\"ack\":1.5}", "{\"ack\":99999999999}",
			     "{\"ack\":\"42\"}", "<html>"};

	for (size_t i = 0; i < ARRAY_SIZE(bad); i++) {
		bool ok = light_ci_parse(bad[i], strlen(bad[i]), &r);

		zassert_false(ok && r.has_ack, "%s", bad[i]);
	}
}

ZTEST(lightci, test_update_offer)
{
	struct light_ci_reply r;
	const char *s1 = "{\"commands\":[],\"t\":1795000400,\"update\":{\"id\":12,\"v\":65537,\"size\":180408}}";
	const char *s2 = "{\"update\":{\"id\":12,\"v\":65537}}";      /* no size: not an offer */
	const char *s3 = "{\"update\":{\"id\":12,\"v\":65537,\"size\":0}}";
	const char *s4 = "{\"update\":null,\"ack\":3}";

	zassert_true(light_ci_parse(s1, strlen(s1), &r));
	zassert_true(r.has_update);
	zassert_equal(r.update_id, 12);
	zassert_equal(r.update_version, 65537);
	zassert_equal(r.update_size, 180408);
	zassert_true(r.has_time);
	zassert_true(light_ci_parse(s2, strlen(s2), &r));
	zassert_false(r.has_update);
	zassert_true(light_ci_parse(s3, strlen(s3), &r));
	zassert_false(r.has_update);
	zassert_true(light_ci_parse(s4, strlen(s4), &r));
	zassert_false(r.has_update);
	zassert_equal(r.ack, 3);
}

ZTEST(lightci, test_download_request)
{
	char b[256];
	size_t n = light_ci_get_head(b, sizeof(b), "hardware.oceanlive.org", 12, 8192, 8192, "0.1.0", false);

	zassert_true(n > 0);
	zassert_equal(n, strlen(b));
	zassert_mem_equal(b, "GET /api/updates/file/12 HTTP/1.1\r\n", 35);
	zassert_not_null(strstr(b, "\r\nRange: bytes=8192-16383\r\n"));
	zassert_is_null(strstr(b, "Connection: close"));
	zassert_true(n >= 4 && memcmp(b + n - 4, "\r\n\r\n", 4) == 0, "ends the head");
	n = light_ci_get_head(b, sizeof(b), "hardware.oceanlive.org", 12, 0, 100, "0.1.0", true);
	zassert_not_null(strstr(b, "Range: bytes=0-99\r\nConnection: close\r\n\r\n"));
	zassert_equal(light_ci_get_head(b, 20, "hardware.oceanlive.org", 12, 0, 100, "0.1.0", true), 0);
	zassert_equal(light_ci_get_head(b, sizeof(b), "h", 12, 0, 0, "0.1.0", true), 0, "nothing to fetch");
}

ZTEST(lightci, test_research_block)
{
	struct light_ci_reply r;
	const char *s1 = "{\"ack\":1,\"research\":{\"capture\":7,\"rates\":[0,-1,3,-1]}}";
	const char *s2 = "{\"ack\":1}";
	const char *s3 = "{\"research\":{\"capture\":2,\"rates\":[0,1]}}"; /* short list: ignored */

	zassert_true(light_ci_parse(s1, strlen(s1), &r));
	zassert_true(r.research);
	zassert_equal(r.capture, 7);
	zassert_equal(r.rates[0], 0);
	zassert_equal(r.rates[1], -1);
	zassert_equal(r.rates[2], 3);
	zassert_true(light_ci_parse(s2, strlen(s2), &r));
	zassert_false(r.research);
	zassert_equal(r.rates[0], -1, "no research block: detect everywhere");
	zassert_true(light_ci_parse(s3, strlen(s3), &r));
	zassert_equal(r.capture, 2);
	zassert_equal(r.rates[0], -1, "a short rates list changes nothing");
}

ZTEST(lightci, test_upload_head)
{
	char b[300];
	size_t n = light_ci_post_head(b, sizeof(b), "hardware.oceanlive.org", "/api/box/research?uid=7e57&kind=log&capture=7&seq=12",
				      "0.1.0", 32768, true);

	zassert_true(n > 0);
	const char *line = "POST /api/box/research?uid=7e57&kind=log&capture=7&seq=12 HTTP/1.1\r\n";

	zassert_equal(strncmp(b, line, strlen(line)), 0, "%s", b);
	zassert_not_null(strstr(b, "Content-Type: application/octet-stream\r\nContent-Length: 32768\r\nConnection: close\r\n\r\n"));
}

ZTEST_SUITE(lightci, NULL, NULL, NULL, NULL, NULL);
