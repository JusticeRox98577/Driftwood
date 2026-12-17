/* A minimal stand-in for Zephyr's ztest, so fw/tests/lighttx runs with a plain C compiler
 * (run_host.py). Only what the fw/tests suites use. Not used by the twister build. */
#ifndef HOST_ZTEST_H
#define HOST_ZTEST_H

#include <stdio.h>
#include <string.h>

void ztest_host_register(const char *name, void (*fn)(void));
void ztest_host_check(int ok, const char *what, const char *file, int line);

#define ZTEST(suite, name)                                                                                     \
	static void name(void);                                                                                \
	__attribute__((constructor)) static void reg_##name(void)                                               \
	{                                                                                                      \
		ztest_host_register(#suite "." #name, name);                                                   \
	}                                                                                                      \
	static void name(void)
#define ZTEST_SUITE(...) extern int ztest_host_unused_
#define zassert_true(c, ...) ztest_host_check(!!(c), #c, __FILE__, __LINE__)
#define zassert_false(c, ...) ztest_host_check(!(c), "!(" #c ")", __FILE__, __LINE__)
#define zassert_equal(a, b, ...) ztest_host_check((a) == (b), #a " == " #b, __FILE__, __LINE__)
#define zassert_not_equal(a, b, ...) ztest_host_check((a) != (b), #a " != " #b, __FILE__, __LINE__)
#ifndef ARRAY_SIZE
#define ARRAY_SIZE(a) (sizeof(a) / sizeof((a)[0]))
#endif
#define zassert_not_null(p, ...) ztest_host_check((p) != NULL, #p " != NULL", __FILE__, __LINE__)
#define zassert_is_null(p, ...) ztest_host_check((p) == NULL, #p " == NULL", __FILE__, __LINE__)
#define zassert_mem_equal(a, b, n, ...) ztest_host_check(memcmp((a), (b), (n)) == 0, "mem " #a " == " #b, __FILE__, __LINE__)

#endif
