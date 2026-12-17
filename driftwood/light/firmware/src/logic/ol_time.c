#include "ol_time.h"

/* Howard Hinnant's days_from_civil / civil_from_days, 32-bit safe for 1970..2105. */
int32_t ol_days_from_civil(int32_t y, uint32_t m, uint32_t d)
{
	int32_t era;
	uint32_t yoe, doy, doe;

	y -= (m <= 2u) ? 1 : 0;
	era = (y >= 0 ? y : y - 399) / 400;
	yoe = (uint32_t)(y - era * 400);
	doy = (153u * (m > 2u ? m - 3u : m + 9u) + 2u) / 5u + d - 1u;
	doe = yoe * 365u + yoe / 4u - yoe / 100u + doy;
	return era * 146097 + (int32_t)doe - 719468;
}

void ol_civil_from_days(int32_t days, int32_t *y, uint32_t *m, uint32_t *d)
{
	int32_t z = days + 719468;
	int32_t era = (z >= 0 ? z : z - 146096) / 146097;
	uint32_t doe = (uint32_t)(z - era * 146097);
	uint32_t yoe = (doe - doe / 1460u + doe / 36524u - doe / 146096u) / 365u;
	int32_t yy = (int32_t)yoe + era * 400;
	uint32_t doy = doe - (365u * yoe + yoe / 4u - yoe / 100u);
	uint32_t mp = (5u * doy + 2u) / 153u;
	uint32_t dd = doy - (153u * mp + 2u) / 5u + 1u;
	uint32_t mm = mp < 10u ? mp + 3u : mp - 9u;

	*y = yy + (mm <= 2u ? 1 : 0);
	*m = mm;
	*d = dd;
}

uint32_t ol_month_id(uint32_t unix_s)
{
	int32_t y;
	uint32_t m, d;

	ol_civil_from_days((int32_t)(unix_s / 86400u), &y, &m, &d);
	return (uint32_t)y * 12u + (m - 1u);
}

void ol_month_bounds(uint32_t unix_s, uint32_t *start, uint32_t *len)
{
	int32_t y, ny;
	uint32_t m, d, nm;
	int32_t d0, d1;

	ol_civil_from_days((int32_t)(unix_s / 86400u), &y, &m, &d);
	ny = (m == 12u) ? y + 1 : y;
	nm = (m == 12u) ? 1u : m + 1u;
	d0 = ol_days_from_civil(y, m, 1u);
	d1 = ol_days_from_civil(ny, nm, 1u);
	*start = (uint32_t)d0 * 86400u;
	*len = (uint32_t)(d1 - d0) * 86400u;
}

static bool num2(const char *s, uint32_t *v)
{
	if (s[0] < '0' || s[0] > '9' || s[1] < '0' || s[1] > '9') {
		return false;
	}
	*v = (uint32_t)(s[0] - '0') * 10u + (uint32_t)(s[1] - '0');
	return true;
}

bool ol_parse_cclk(const char *s, uint32_t *unix_s)
{
	const char *q = s;
	uint32_t yy, mo, dd, hh, mi, ss, tz;
	int32_t sign, days;
	int64_t t;

	while (*q != '\0' && *q != '"') {
		q++;
	}
	if (*q != '"') {
		return false;
	}
	q++;
	/* yy/MM/dd,hh:mm:ss+zz */
	if (!num2(q, &yy) || q[2] != '/' || !num2(q + 3, &mo) || q[5] != '/' || !num2(q + 6, &dd) ||
	    q[8] != ',' || !num2(q + 9, &hh) || q[11] != ':' || !num2(q + 12, &mi) || q[14] != ':' ||
	    !num2(q + 15, &ss)) {
		return false;
	}
	if (q[17] == '+' || q[17] == '-') {
		sign = (q[17] == '-') ? -1 : 1;
		if (!num2(q + 18, &tz)) {
			return false;
		}
	} else {
		sign = 1;
		tz = 0;
	}
	/* 2024..2069 only: anything else is the modem's unset clock. */
	if (yy < 24u || yy >= 70u || mo < 1u || mo > 12u || dd < 1u || dd > 31u || hh > 23u || mi > 59u || ss > 60u ||
	    tz > 56u) {
		return false;
	}
	days = ol_days_from_civil((int32_t)(2000u + yy), mo, dd);
	t = (int64_t)days * 86400 + (int64_t)hh * 3600 + (int64_t)mi * 60 + (int64_t)ss;
	t -= (int64_t)sign * (int64_t)tz * 900; /* local -> UTC */
	if (t <= 0 || t > (int64_t)UINT32_MAX) {
		return false;
	}
	*unix_s = (uint32_t)t;
	return true;
}
