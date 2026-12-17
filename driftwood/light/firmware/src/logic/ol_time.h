/* Calendar helpers (UTC) for the monthly data budget and network time. */
#ifndef OL_TIME_H
#define OL_TIME_H

#include "ol_common.h"

/* Days since 1970-01-01 for a proleptic Gregorian date (month 1..12, day 1..31). */
int32_t ol_days_from_civil(int32_t y, uint32_t m, uint32_t d);
void ol_civil_from_days(int32_t days, int32_t *y, uint32_t *m, uint32_t *d);

/* year * 12 + (month - 1) of a Unix time. */
uint32_t ol_month_id(uint32_t unix_s);

/* Start (Unix s) and length (s) of the UTC calendar month containing unix_s. */
void ol_month_bounds(uint32_t unix_s, uint32_t *start, uint32_t *len);

/*
 * Parse the reply to AT+CCLK? : +CCLK: "yy/MM/dd,hh:mm:ss+zz" (zz = quarter
 * hours east of UTC; the time is local). Returns true and the UTC Unix time.
 * Years outside 2024..2069 are rejected (the modem's clock when it has no network time).
 */
bool ol_parse_cclk(const char *s, uint32_t *unix_s);

#endif /* OL_TIME_H */
