#!/usr/bin/env python3
"""1NCE data budget: bytes per check-in, MB per year and the SIM's lifetime share.

    python tests/test_data_budget.py            # checks (also run by tests/run_tests.py)
    python tests/test_data_budget.py --table    # print the tables used in README "1NCE data budget"

The 1NCE Lifetime Flat is 500 MB (and 250 SMS) for 10 years. The 10 years start
3 months after 1NCE ships the SIM (grace period, usable, same quota), so one SIM
may have to last 123 months. When the quota runs out the SIM is deactivated
until a top-up is bought (1NCE Connect terms 1.4), and with no top-up within
18 months its Lifetime ends. The firmware's budget governor (ol_sched, settings
key 12, default 3,000 kB a month) is what keeps a device inside that.

Per-check-in figures (kB = 1000 B, on the air, both directions):
  - HTTPS resumed 2.8 kB, full handshake 6.7 kB: protocol-v1.md 1.2 (estimates, UNVERIFIED, test 8).
  - DNS 0.134 kB per lookup: 1NCE's data-volume example. Cloudflare's TTL (300 s) is shorter than any
    upload interval, so every check-in resolves again.
  - CoAP/DTLS via 1NCE OS: CON with the 148 B frame over DTLS 1.2 + CID (~0.23 kB), its ACK (~0.08),
    the 43 B reply sent back through the Device Controller as plain CoAP (~0.09) and the device's ACK
    (~0.03) = 0.43 kB; a new DTLS-PSK handshake ~0.8 kB. Whether coap.os.1nce.com supports DTLS CID is
    UNVERIFIED; 1NCE's UDP NAT timeout is 120 s, so without CID every upload needs a new handshake.
  - Retries: 3 % of check-ins have one failed attempt that costs a whole attempt (judgement).
  - Full TLS handshakes when resumption works: one a day (boot, cache loss, Cloudflare ticket key
    rotation at <= 18 h; judgement). New DTLS session with CID: one a day (judgement).
  - 1NCE Platform 2.0 rounds each PDP session to whole kB at its end (examples round up): +0.5 kB
    expected per session. With PSM granted the session stays up across uploads (negligible). With PSM
    refused the radio goes to flight mode between check-ins while the car sleeps, so every asleep
    check-in is its own session; while the car is awake the PDN is kept (1NCE No-Harm), one session
    per awake period.
"""
import math
import os
import re
import sys
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
LOGIC = os.path.join(os.path.dirname(HERE), "src", "logic")

SIM_MB = 500.0                 # 1NCE Lifetime Flat quota
SIM_MONTHS = 123               # 10 years + up to 3 months grace period
SHARE_KB_MONTH = SIM_MB * 1000.0 / SIM_MONTHS
SHARE_MB_YEAR = SHARE_KB_MONTH * 12.0 / 1000.0
DAYS_YEAR = 365.25

DNS_KB = 0.134
HTTPS_RESUMED_KB = 2.80
HTTPS_FULL_KB = 6.70
COAP_CID_KB = 0.43
DTLS_HANDSHAKE_KB = 0.80
RETRY_SHARE = 0.03
PDP_ROUND_KB = 0.5
FW_OVERHEAD_PER_CONN_KB = 6.5  # main.c OL_CONN_OVERHEAD_BYTES (used when AT%XCONNSTAT is missing)
FW_PDP_ROUND_KB = 1.0          # main.c OL_PDP_SESSION_ROUND_BYTES

# Schedules: (check-ins a day, PDP sessions a day when PSM is refused, attaches a day before the fix)
# typical: 22 h asleep at 4 h (5.5) + 2 h awake at 15 min (8) + flush; one awake period.
# charging: 10 h awake at 15 min (40) + 14 h asleep at 4 h (3.5) + flush.
# max: 10 h awake at 5 min (120) + 14 h asleep at 1 h (14); before the governor's data saver.
# used up: one check-in a day plus about one alert check-in.
SCHEDULES = [
    ("Default settings, typical use (2 h awake a day)", 14, 6.5),
    ("Default settings, overnight AC charging every day (10 h awake)", 44, 4.5),
    ("Most aggressive settings (5 min awake, 1 h asleep), before data saver", 134, 15),
    ("Budget used up: 1 check-in a day + alerts", 2, 2),
]

TRANSPORTS = [
    ("HTTPS, TLS resumed", "https_res"),
    ("HTTPS, full handshake every time", "https_full"),
    ("1NCE CoAP/DTLS with CID", "coap_cid"),
    ("1NCE CoAP/DTLS without CID", "coap_nocid"),
]


def read_c_constant(path, pattern):
    with open(path, encoding="utf-8") as f:
        m = re.search(pattern, f.read())
    if not m:
        raise AssertionError("pattern not found in %s: %s" % (path, pattern))
    return int(m.group(1))


def default_budget_kb():
    return read_c_constant(os.path.join(LOGIC, "ol_settings.c"),
                           r"\{\s*500,\s*20000,\s*(\d+)\s*\},\s*/\* 12 monthly data budget")


def exhausted_interval_s():
    return read_c_constant(os.path.join(LOGIC, "ol_common.h"), r"#define OL_EXHAUSTED_INTERVAL_S (\d+)u")


def kb_per_day(checkins, sessions, transport, psm):
    if transport == "https_res":
        per, failed, daily = HTTPS_RESUMED_KB + DNS_KB, HTTPS_FULL_KB + DNS_KB, HTTPS_FULL_KB - HTTPS_RESUMED_KB
    elif transport == "https_full":
        per = failed = HTTPS_FULL_KB + DNS_KB
        daily = 0.0
    elif transport == "coap_cid":
        per, failed, daily = COAP_CID_KB + DNS_KB, COAP_CID_KB + DNS_KB + DTLS_HANDSHAKE_KB, DTLS_HANDSHAKE_KB
    elif transport == "coap_nocid":
        per = failed = COAP_CID_KB + DNS_KB + DTLS_HANDSHAKE_KB
        daily = 0.0
    else:
        raise ValueError(transport)
    kb = checkins * per + checkins * RETRY_SHARE * failed + daily
    if not psm:
        kb += sessions * PDP_ROUND_KB
    return kb


def mb_per_year(kb_day):
    return kb_day * DAYS_YEAR / 1000.0


def worst_month_under_governor_kb(budget_kb):
    """A month at the budget, then one check-in a day plus one alert check-in a day for the rest of a
    31-day month, each counted as a full HTTPS handshake with DNS and PDP rounding."""
    per = HTTPS_FULL_KB + DNS_KB + FW_PDP_ROUND_KB
    per_day = 86400.0 / exhausted_interval_s() + 1.0
    return budget_kb + 31.0 * per_day * per


def table(psm):
    head = "| Schedule | " + " | ".join(t for t, _ in TRANSPORTS) + " |"
    rows = [head, "|" + "---|" * (len(TRANSPORTS) + 1)]
    for name, n, sess in SCHEDULES:
        cells = []
        for _, key in TRANSPORTS:
            mb = mb_per_year(kb_per_day(n, sess, key, psm))
            cells.append("%.1f MB (%d %%)" % (mb, round(100.0 * mb / SHARE_MB_YEAR)))
        rows.append("| %s, %s/day | %s |" % (name, ("%g" % n), " | ".join(cells)))
    return "\n".join(rows)


class DataBudgetTests(unittest.TestCase):
    def test_governor_keeps_the_sim_alive_for_its_lifetime(self):
        budget = default_budget_kb()
        worst = worst_month_under_governor_kb(budget)
        life_mb = worst * SIM_MONTHS / 1000.0
        # At least 10 % of the quota left for firmware updates and slack, even if every month of
        # the 123 hits the budget and then runs on the exhausted floor.
        self.assertLessEqual(life_mb, 0.9 * SIM_MB, "worst case %.0f MB over %d months" % (life_mb, SIM_MONTHS))
        # The monthly budget itself stays inside the per-month share.
        self.assertLess(budget, SHARE_KB_MONTH)

    def test_typical_use_fits_under_the_governor_with_resumption(self):
        # With TLS resumption, a typical owner never sees data saver.
        kb_month = kb_per_day(14, 6.5, "https_res", psm=False) * DAYS_YEAR / 12.0
        self.assertLess(kb_month, default_budget_kb())

    def test_attaches_per_day_within_1nce_no_harm_limit_when_psm_is_refused(self):
        # 1NCE suggests at most 24 network attaches a day. With PSM refused the radio re-attaches per
        # asleep check-in and once per awake period (PDN kept while awake).
        for name, n, sess in SCHEDULES:
            self.assertLessEqual(sess, 24, name)

    def test_firmware_counts_at_least_what_1nce_bills_without_the_modem_counter(self):
        # Without AT%XCONNSTAT the governor counts 6.5 kB per connection plus the frames, and 1 kB per
        # ended PDP session; 1NCE bills the real bytes rounded up per session. Resumed check-ins are
        # over-counted (safe); a full handshake with DNS is within 0.4 kB of the real figure.
        real = HTTPS_FULL_KB + DNS_KB + 1.0  # worst rounding
        counted = FW_OVERHEAD_PER_CONN_KB + 0.2 + FW_PDP_ROUND_KB
        self.assertGreater(counted + 0.4, real)
        self.assertGreater(counted, HTTPS_RESUMED_KB + DNS_KB + 1.0)


def main():
    if "--table" in sys.argv:
        print("Lifetime share: %.0f kB a month = %.1f MB a year (500 MB over %d months)\n"
              % (SHARE_KB_MONTH, SHARE_MB_YEAR, SIM_MONTHS))
        print("PSM granted:\n" + table(True) + "\n")
        print("PSM refused (flight mode between asleep check-ins, PDN kept while awake):\n" + table(False) + "\n")
        b = default_budget_kb()
        w = worst_month_under_governor_kb(b)
        print("Governor: %d kB a month = %.1f MB a year (%d %% of the share); worst month incl. the exhausted "
              "floor %.0f kB -> %.0f MB over %d months" % (b, b * 12 / 1000.0, round(100.0 * b / SHARE_KB_MONTH),
                                                         w, w * SIM_MONTHS / 1000.0, SIM_MONTHS))
        return 0
    return 0 if unittest.main(argv=[sys.argv[0], "-v"], exit=False).result.wasSuccessful() else 1


if __name__ == "__main__":
    sys.exit(main())
