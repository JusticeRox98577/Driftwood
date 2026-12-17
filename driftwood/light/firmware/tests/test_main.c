/* Host unit tests for the pure logic layer (src/logic). Build with any C99 compiler; see README. */
#include "ol_test.h"

typedef void (*suite_fn)(void);

int main(void)
{
	static const struct {
		const char *name;
		suite_fn fn;
	} suites[] = {{"settings", test_settings}, {"carsm", test_carsm}, {"alerts", test_alerts},
		      {"sched", test_sched},       {"proto", test_proto}, {"batch", test_batch},
		      {"ring", test_ring},         {"hw", test_hw},       {"mcp", test_mcp_drv},
		      {"fwvector", test_fwvector}};
	size_t i;

	setvbuf(stdout, NULL, _IONBF, 0);
	for (i = 0; i < sizeof(suites) / sizeof(suites[0]); i++) {
		int before = ol_t_fail;

		printf("%-9s ", suites[i].name);
		suites[i].fn();
		printf("%s\n", ol_t_fail == before ? "ok" : "FAILED");
	}
	printf("%d checks passed, %d failed\n", ol_t_pass, ol_t_fail);
	return ol_t_fail == 0 ? 0 : 1;
}
