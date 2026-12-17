/* Runner for host/zephyr/ztest.h. */
#include <stdio.h>

static struct {
	const char *name;
	void (*fn)(void);
} tests[256];
static int ntests, fails, checks;

void ztest_host_register(const char *name, void (*fn)(void))
{
	if (ntests < 256) {
		tests[ntests].name = name;
		tests[ntests].fn = fn;
		ntests++;
	}
}

void ztest_host_check(int ok, const char *what, const char *file, int line)
{
	checks++;
	if (!ok) {
		fails++;
		printf("FAIL %s:%d: %s\n", file, line, what);
	}
}

int main(void)
{
	for (int i = 0; i < ntests; i++) {
		const int before = fails;

		tests[i].fn();
		printf("%-40s %s\n", tests[i].name, fails == before ? "ok" : "FAILED");
	}
	printf("%d tests, %d checks, %d failed\n", ntests, checks, fails);
	return fails == 0 ? 0 : 1;
}
