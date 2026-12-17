#!/usr/bin/env python3
"""Python mirror of the firmware's car state machine, alerts and upload scheduler.

Mirrors src/logic/ol_carsm.c, ol_alerts.c and ol_sched.c line for line, then:
  1. runs scenario tests (the same cases as the C tests),
  2. runs long randomised simulations (with CAN watch ticks every 60 s while
     the CAN domain is on, the pause for each check-in, and resets) and checks
     the safety invariants:
       - the CAN domain is only ever on while the car is AWAKE, and is off
         after any measured reading below the awake threshold;
       - never more than one retry per upload slot, check-ins at least 60 s
         apart (except one immediate 409/413 retry), nothing in self-protect
         after the last upload (also across resets), at most one try per
         24 h after a 401;
       - at most one alert upload per alert type per 6 h;
       - a crash loop on a failing network is not a reconnect loop;
  3. if a compiled tests/sm_trace binary is found (or OL_SM_TRACE points to
     one), feeds it the same random scenarios and checks that C and Python
     produce identical output on every step.

Run:  python tests/test_state_machine.py        (standard library only)
"""
import os
import random
import shutil
import subprocess
import sys
import unittest

U32 = 0xFFFFFFFF


def u32(x):
    return x & U32


def time_reached(now, at):
    return u32(now - at) < 0x80000000


def elapsed(now, since):
    return u32(now - since) if time_reached(now, since) else 0


def later(a, b):
    return a if time_reached(a, b) else b


# ---- constants (ol_common.h) ----
HYST_MV = 200
ALERT_UPLOAD_GAP_S = 6 * 3600
PROTECT_RESUME_MV = 300
RESTING_AFTER_S = 1800
AWAKE_EXIT_READINGS = 2
NEAR_AWAKE_MARGIN_MV = 100
NEAR_AWAKE_MEASURE_S = 60
RETRY_AFTER_FAIL_S = 900
MIN_CHECKIN_GAP_S = 60
BLOCK_UNAUTH_S = 86400
BLOCK_REVOKED_S = 604800
SAVER_AWAKE_MIN_S = 3600
SAVER_ASLEEP_MIN_S = 21600
EXHAUSTED_INTERVAL_S = 86400
BOOT_CHECKIN_MAX_UNCONFIRMED = 3
BOOT_GUARD_RESET_S = 86400
RETRY_AFTER_MAX_S = 86400
CONN_FAILS_NO_RETRY = 2
NO_NET_FAILS_NO_RETRY = 2
NO_NET_MAX_ASLEEP_S = 86400
NO_NET_MAX_AWAKE_S = 3600
NO_NET_MAX_SHIFT = 8
CAN_SILENT_OFF_S = 300
CAN_WATCH_S = 60
CAN_DIP_RESUME_READINGS = 2
OV_GUARD_MV = 21000

FL_AWAKE, FL_RESTING, FL_CALPEND, FL_RESET, FL_SKIPPED, FL_NOCLOCK, FL_PROTECT = (1 << i for i in range(7))

WHY_SCHEDULED, WHY_ALERT, WHY_BOOT, WHY_AWAKE, WHY_RETRY, WHY_PROTECT, WHY_BACKLOG = range(7)
ALERT_LOW_WARN, ALERT_LOW_CRIT, ALERT_PROTECT, ALERT_FAST_DROP = 1, 2, 3, 4

CAR_BOOT, CAR_PARKED, CAR_AWAKE, CAR_PROTECT = range(4)
BUDGET_NORMAL, BUDGET_SAVER, BUDGET_EXHAUSTED = range(3)
(NET_OK, NET_FAIL, NET_BAD_REQUEST, NET_UNAUTH, NET_REVOKED, NET_SEQ_CONFLICT, NET_TOO_LARGE, NET_RATE_LIMITED,
 NET_CONN_FAIL, NET_NO_NETWORK) = range(10)
BLOCK_NONE, BLOCK_UNAUTH, BLOCK_REVOKED = range(3)

DROP_BUCKET_S = 300
DROP_NBUCKETS = 289


class Settings:
    def __init__(self):
        self.version = 0
        self.measure_asleep_s = 300
        self.measure_awake_s = 60
        self.upload_asleep_s = 14400
        self.upload_awake_s = 900
        self.low_warn_mv = 12200
        self.low_crit_mv = 11800
        self.protect_mv = 11600
        self.drop_mv = 300
        self.drop_window_s = 21600
        self.awake_mv = 13000
        self.offset_mv = 0
        self.budget_kb = 3000


class CarOut:
    def __init__(self):
        self.flags = 0
        self.awake_start = self.awake_end = False
        self.awake_secs = 0
        self.protect_enter = self.protect_exit = False
        self.can_on = self.can_off = False
        self.can_on_secs = 0
        self.flush_upload = self.protect_upload = False
        self.next_measure_s = 0


class CarSM:
    """Mirror of ol_carsm.c"""

    def __init__(self):
        self.state = CAR_BOOT
        self.below_n = 0
        self.asleep_ref = False
        self.asleep_since_up = 0
        self.awake_since_up = 0
        self.first_after_reset = True
        self.ov_skip_next = False
        self.can_on = False
        self.can_latched_off = False
        self.can_on_since_up = 0
        self.can_last_activity_up = 0
        self.can_dip_off = False
        self.can_dip_ok = 0

    def should_measure(self):
        return not self.ov_skip_next

    def _enter_awake(self, up, o):
        self.state = CAR_AWAKE
        self.awake_since_up = up
        self.below_n = 0
        self.can_latched_off = False
        self.can_dip_off = False
        self.can_dip_ok = 0
        o.awake_start = True

    def _enter_protect(self, o):
        self.state = CAR_PROTECT
        o.protect_enter = True
        o.protect_upload = True

    def _eval_parked(self, s, up, mv, o):
        if mv >= s.awake_mv:
            self._enter_awake(up, o)
        elif mv < s.protect_mv:
            self._enter_protect(o)
        else:
            self.state = CAR_PARKED

    def _step_measured(self, s, up, mv, o):
        reading_awake = mv >= s.awake_mv
        if mv >= OV_GUARD_MV:
            self.ov_skip_next = True
        if self.state in (CAR_BOOT, CAR_PARKED):
            self._eval_parked(s, up, mv, o)
        elif self.state == CAR_AWAKE:
            if reading_awake:
                self.below_n = 0
            else:
                self.below_n += 1
                if self.below_n >= AWAKE_EXIT_READINGS:
                    o.awake_end = True
                    o.awake_secs = elapsed(up, self.awake_since_up)
                    self.below_n = 0
                    if mv < s.protect_mv:
                        self._enter_protect(o)
                    else:
                        self.state = CAR_PARKED
                        o.flush_upload = True
        elif self.state == CAR_PROTECT:
            if mv >= s.protect_mv + PROTECT_RESUME_MV:
                o.protect_exit = True
                self.state = CAR_PARKED
                self._eval_parked(s, up, mv, o)
        if reading_awake:
            self.asleep_ref = False
            o.flags |= FL_AWAKE
        else:
            if not self.asleep_ref:
                self.asleep_ref = True
                self.asleep_since_up = up
            if elapsed(up, self.asleep_since_up) >= RESTING_AFTER_S:
                o.flags |= FL_RESTING

    def _can_dip(self, s, measured, mv, stored):
        if not measured or self.state != CAR_AWAKE:
            return
        if mv < s.awake_mv:
            self.can_dip_off = True
            self.can_dip_ok = 0
        elif stored and self.can_dip_off:
            self.can_dip_ok += 1
            if self.can_dip_ok >= CAN_DIP_RESUME_READINGS:
                self.can_dip_off = False
                self.can_dip_ok = 0

    def _step_can(self, s, up, mv, measured, fitted, act, o):
        self._can_dip(s, measured, mv, True)
        want = fitted and self.state == CAR_AWAKE and not self.can_latched_off and not self.can_dip_off
        if self.can_on:
            if act > 0:
                self.can_last_activity_up = up
            if not want:
                self.can_on = False
                o.can_off = True
                o.can_on_secs = elapsed(up, self.can_on_since_up)
            elif elapsed(up, self.can_last_activity_up) >= CAN_SILENT_OFF_S:
                self.can_on = False
                self.can_latched_off = True
                o.can_off = True
                o.can_on_secs = elapsed(up, self.can_on_since_up)
        elif want:
            self.can_on = True
            self.can_on_since_up = up
            self.can_last_activity_up = up
            o.can_on = True

    def step(self, s, up, mv, measured, cal_pending, fitted, act):
        o = CarOut()
        if self.first_after_reset:
            o.flags |= FL_RESET
            self.first_after_reset = False
        if cal_pending:
            o.flags |= FL_CALPEND
        if measured:
            self._step_measured(s, up, mv, o)
        else:
            self.ov_skip_next = False
            o.flags |= FL_SKIPPED
            if self.state == CAR_AWAKE:
                o.flags |= FL_AWAKE
        if self.state == CAR_PROTECT:
            o.flags |= FL_PROTECT
        self._step_can(s, up, mv, measured, fitted, act, o)
        if self.state == CAR_AWAKE:
            o.next_measure_s = s.measure_awake_s
        elif self.state == CAR_PROTECT:
            o.next_measure_s = s.measure_asleep_s
        else:
            o.next_measure_s = s.measure_asleep_s
            if measured and mv >= s.awake_mv - NEAR_AWAKE_MARGIN_MV:
                o.next_measure_s = min(o.next_measure_s, NEAR_AWAKE_MEASURE_S)
        return o

    def watch(self, s, up, mv, measured, act):
        """Mirror of ol_carsm_can_watch: returns (off, secs)."""
        if not self.can_on:
            return False, 0
        if measured and mv >= OV_GUARD_MV:
            self.ov_skip_next = True
        if act > 0:
            self.can_last_activity_up = up
        self._can_dip(s, measured, mv, False)
        if self.state != CAR_AWAKE or self.can_dip_off:
            self.can_on = False
        elif elapsed(up, self.can_last_activity_up) >= CAN_SILENT_OFF_S:
            self.can_on = False
            self.can_latched_off = True
        else:
            return False, 0
        return True, elapsed(up, self.can_on_since_up)

    def pause(self, up):
        """Mirror of ol_carsm_can_pause: returns (was_on, secs)."""
        if not self.can_on:
            return False, 0
        self.can_on = False
        return True, elapsed(up, self.can_on_since_up)


class DropWin:
    """Mirror of ol_dropwin_*"""

    def __init__(self):
        self.reset()

    def reset(self):
        self.b = [None] * DROP_NBUCKETS  # (slot, t_max, mv_max)

    def add(self, up, mv):
        slot = up // DROP_BUCKET_S
        i = slot % DROP_NBUCKETS
        cur = self.b[i]
        if cur is None or cur[0] != slot:
            self.b[i] = (slot, up, mv)
        elif mv >= cur[2]:
            self.b[i] = (slot, up, mv)

    def max(self, now, window):
        best = None
        for e in self.b:
            if e is None:
                continue
            _, t, mv = e
            if not time_reached(now, t) or t == now:
                continue
            if u32(now - t) > window:
                continue
            if best is None or mv > best:
                best = mv
        return best


class Alerts:
    """Mirror of ol_alerts.c"""

    def __init__(self):
        self.open = [False] * 5
        self.drop_ref_mv = 0
        self.upload_used = [False] * 5
        self.upload_up = [0] * 5
        self.win = DropWin()

    def upload_allowed(self, code, up):
        if self.upload_used[code] and elapsed(up, self.upload_up[code]) < ALERT_UPLOAD_GAP_S:
            return False
        self.upload_used[code] = True
        self.upload_up[code] = up
        return True

    def step(self, s, up, mv, flags):
        out = {"opened": 0, "cleared": 0, "upload": 0}

        def do_open(code):
            self.open[code] = True
            out["opened"] |= 1 << code
            if self.upload_allowed(code, up):
                out["upload"] |= 1 << code

        def do_clear(code):
            self.open[code] = False
            out["cleared"] |= 1 << code

        if flags & FL_SKIPPED:
            return out
        if flags & FL_AWAKE:
            if self.open[ALERT_FAST_DROP]:
                do_clear(ALERT_FAST_DROP)
            self.win.reset()
            return out
        # fast drop
        if self.open[ALERT_FAST_DROP]:
            if mv >= self.drop_ref_mv + HYST_MV:
                do_clear(ALERT_FAST_DROP)
                self.win.reset()
        else:
            hi = self.win.max(up, s.drop_window_s)
            if hi is not None and hi - mv >= s.drop_mv:
                self.drop_ref_mv = mv
                do_open(ALERT_FAST_DROP)
        self.win.add(up, mv)
        # low resting voltage
        if (flags & FL_RESTING) and not (flags & FL_CALPEND):
            if self.open[ALERT_LOW_CRIT]:
                if mv >= s.low_crit_mv + HYST_MV:
                    do_clear(ALERT_LOW_CRIT)
            elif mv < s.low_crit_mv:
                do_open(ALERT_LOW_CRIT)
                if self.open[ALERT_LOW_WARN]:
                    do_clear(ALERT_LOW_WARN)
            if not self.open[ALERT_LOW_CRIT]:
                if self.open[ALERT_LOW_WARN]:
                    if mv >= s.low_warn_mv + HYST_MV:
                        do_clear(ALERT_LOW_WARN)
                elif mv < s.low_warn_mv:
                    do_open(ALERT_LOW_WARN)
        return out


class Saved:
    """Mirror of ol_sched_saved_t (what main.c persists across a reset)."""

    def __init__(self, unconfirmed=0):
        self.unconfirmed = unconfirmed
        self.up_since_boot_ci = 0
        self.protect_done = False
        self.revoked_left_s = 0


def boot_allowed(saved):
    return (saved is None or saved.unconfirmed < BOOT_CHECKIN_MAX_UNCONFIRMED or
            saved.up_since_boot_ci >= BOOT_GUARD_RESET_S)


class Sched:
    """Mirror of ol_sched.c"""

    def __init__(self, now_up, saved=None):
        boot_ok = boot_allowed(saved)
        self.base_up = now_up
        self.last_attempt_up = now_up
        self.any_attempt = False
        self.boot_pending = boot_ok
        self.flush_pending = self.protect_pending = self.alert_pending = False
        self.retry_pending = self.retry_immediate = False
        self.retry_at_up = 0
        self.retry_spent = False
        self.not_before_set = False
        self.not_before_up = 0
        self.block = BLOCK_NONE
        self.block_until_up = 0
        self.fails = 0
        self.shrink = False
        self.conn_fails = 0
        self.net_fails = 0
        self.last_car = CAR_BOOT
        self.protect_done = saved is not None and (saved.protect_done or not boot_ok)
        if saved is not None and saved.revoked_left_s > 0:
            self.block = BLOCK_REVOKED
            self.block_until_up = u32(now_up + min(saved.revoked_left_s, BLOCK_REVOKED_S))

    def save(self, now, out):
        out.protect_done = self.protect_done
        out.revoked_left_s = 0
        if self.block == BLOCK_REVOKED and not time_reached(now, self.block_until_up):
            out.revoked_left_s = u32(self.block_until_up - now)

    def protect(self):
        if not self.protect_done:
            self.protect_pending = True

    @staticmethod
    def interval(car, asleep, awake, budget):
        if budget == BUDGET_EXHAUSTED:
            return EXHAUSTED_INTERVAL_S
        if car == CAR_AWAKE:
            iv = awake
            if budget == BUDGET_SAVER:
                iv = max(iv, SAVER_AWAKE_MIN_S)
        else:
            iv = asleep
            if budget == BUDGET_SAVER:
                iv = max(iv, SAVER_ASLEEP_MIN_S)
        return max(iv, MIN_CHECKIN_GAP_S)

    def slot_interval(self, car, asleep, awake, budget):
        iv = self.interval(car, asleep, awake, budget)
        if self.net_fails < NO_NET_FAILS_NO_RETRY:
            return iv
        cap = NO_NET_MAX_AWAKE_S if car == CAR_AWAKE else NO_NET_MAX_ASLEEP_S
        v = min(iv << min(self.net_fails - 1, NO_NET_MAX_SHIFT), cap)
        return max(iv, v)

    def poll(self, now, car, asleep, awake, budget):
        c = []
        immediate = False
        if car == CAR_AWAKE and self.last_car != CAR_AWAKE:
            self.net_fails = 0
        self.last_car = car
        if car != CAR_PROTECT:
            self.protect_pending = False
        if car in (CAR_PARKED, CAR_AWAKE):
            self.protect_done = False
        if car == CAR_PROTECT:
            self.boot_pending = self.alert_pending = self.flush_pending = False
            if self.block != BLOCK_NONE or self.protect_done:
                self.protect_pending = False
            if self.protect_pending:
                c.append((now, WHY_PROTECT))
            if self.retry_pending and self.block == BLOCK_NONE:
                c.append((self.retry_at_up, WHY_RETRY))
                immediate = self.retry_immediate
        elif self.block != BLOCK_NONE:
            c.append((self.block_until_up, WHY_SCHEDULED))
        else:
            if self.alert_pending:
                c.append((now, WHY_ALERT))
            if self.boot_pending:
                c.append((now, WHY_BOOT))
            if self.retry_pending:
                c.append((self.retry_at_up, WHY_RETRY))
                immediate = self.retry_immediate
            if self.flush_pending and budget != BUDGET_EXHAUSTED:
                c.append((now, WHY_SCHEDULED))
            c.append((u32(self.base_up + self.slot_interval(car, asleep, awake, budget)),
                      WHY_AWAKE if car == CAR_AWAKE else WHY_SCHEDULED))
        if not c:
            return None, U32
        due = c[0][0]
        for at, _ in c[1:]:
            if u32(at - due) >= 0x80000000:  # at before due
                due = at
        if self.any_attempt and not (immediate and time_reached(now, self.retry_at_up)):
            due = later(due, u32(self.last_attempt_up + MIN_CHECKIN_GAP_S))
        if self.not_before_set:
            due = later(due, self.not_before_up)
        if not time_reached(now, due):
            return None, u32(due - now)
        for at, why in c:
            if time_reached(now, at):
                return why, 0
        return c[0][1], 0

    def begin(self, now, why):
        self.last_attempt_up = now
        self.any_attempt = True
        if self.block == BLOCK_UNAUTH:
            self.block_until_up = u32(now + BLOCK_UNAUTH_S)
        elif self.block == BLOCK_REVOKED:
            self.block_until_up = u32(now + BLOCK_REVOKED_S)
        if why != WHY_RETRY:
            self.base_up = now
            self.retry_spent = False
        if why == WHY_PROTECT:
            self.protect_done = True
        self.retry_pending = False
        self.retry_immediate = False
        self.boot_pending = self.flush_pending = self.alert_pending = self.protect_pending = False
        if self.not_before_set and time_reached(now, self.not_before_up):
            self.not_before_set = False

    def _arm_retry(self, at, immediate):
        if self.retry_spent:
            return
        self.retry_pending = True
        self.retry_immediate = immediate
        self.retry_at_up = at
        self.retry_spent = True

    def done(self, now, res, retry_after):
        if res != NET_CONN_FAIL:
            self.conn_fails = 0
        if res != NET_NO_NETWORK:
            self.net_fails = 0
        if res == NET_OK:
            self.fails = 0
            self.block = BLOCK_NONE
            self.retry_pending = self.retry_immediate = self.shrink = self.not_before_set = False
            return
        self.fails = min(self.fails + 1, U32)
        if res == NET_FAIL:
            self._arm_retry(u32(now + RETRY_AFTER_FAIL_S), False)
        elif res == NET_BAD_REQUEST:
            self.shrink = True
        elif res == NET_UNAUTH:
            self.block = BLOCK_UNAUTH
            self.block_until_up = u32(now + BLOCK_UNAUTH_S)
            self.retry_pending = False
        elif res == NET_REVOKED:
            self.block = BLOCK_REVOKED
            self.block_until_up = u32(now + BLOCK_REVOKED_S)
            self.retry_pending = False
        elif res == NET_SEQ_CONFLICT:
            self._arm_retry(now, True)
        elif res == NET_TOO_LARGE:
            self.shrink = True
            self._arm_retry(now, True)
        elif res == NET_RATE_LIMITED:
            self.not_before_set = True
            self.not_before_up = u32(now + min(retry_after, RETRY_AFTER_MAX_S))
            self.retry_pending = False
        elif res == NET_CONN_FAIL:
            self.conn_fails = min(self.conn_fails + 1, U32)
            if self.conn_fails < CONN_FAILS_NO_RETRY:
                self._arm_retry(u32(now + RETRY_AFTER_FAIL_S), False)
        elif res == NET_NO_NETWORK:
            self.net_fails = min(self.net_fails + 1, U32)
            if self.net_fails < NO_NET_FAILS_NO_RETRY:
                self._arm_retry(u32(now + RETRY_AFTER_FAIL_S), False)
        else:
            self._arm_retry(u32(now + RETRY_AFTER_FAIL_S), False)


class Device:
    """Exactly what tests/sm_trace.c runs: measurements (kind 0), CAN watch ticks (kind 1), resets (kind 2)."""

    def __init__(self, measure_awake_s=60):
        self.s = Settings()
        self.s.measure_awake_s = measure_awake_s
        self.sv = Saved(1)
        self.boot()

    def boot(self):
        self.sm = CarSM()
        self.al = Alerts()
        self.sc = Sched(0, self.sv)
        self.up_mark = 0

    def step(self, up, mv, act, fitted, cal, net, ra):
        measured = self.sm.should_measure()
        o = self.sm.step(self.s, up, mv, measured, cal, fitted, act)
        ao = self.al.step(self.s, up, mv if measured else 0, o.flags)
        if o.flush_upload:
            self.sc.flush_pending = True
        if o.protect_upload:
            self.sc.protect()
        if ao["upload"]:
            self.sc.alert_pending = True
        ev = ((1 if o.awake_start else 0) | (2 if o.awake_end else 0) | (4 if o.protect_enter else 0) |
              (8 if o.protect_exit else 0) | (16 if o.flush_upload else 0) | (32 if o.protect_upload else 0))
        why, wait = self.sc.poll(up, self.sm.state, self.s.upload_asleep_s, self.s.upload_awake_s, BUDGET_NORMAL)
        w = -1
        paused, psecs = False, 0
        if why is not None:
            w = why
            boot_now = self.sc.boot_pending
            self.sc.begin(up, why)
            if boot_now:
                self.sv.up_since_boot_ci = 0
                self.up_mark = up
            paused, psecs = self.sm.pause(up)
            self.sc.done(up, net, ra)
            if net == NET_OK:
                self.sv.unconfirmed = 0
        o.paused = paused
        line = "%d %d %d %d %d %d %d %d %d %d %d %d %d %d %d" % (
            self.sm.state, o.flags, ev, int(o.can_on), int(o.can_off), o.can_on_secs, ao["opened"],
            ao["cleared"], ao["upload"], w, wait, o.next_measure_s, self.sc.fails, int(paused), psecs)
        return o, ao, w, line

    def watch(self, up, mv, act, meas):
        measured = bool(meas) and self.sm.should_measure()
        off, secs = self.sm.watch(self.s, up, mv, measured, act)
        line = "W %d %d %d %d %d" % (self.sm.state, int(off), secs, int(self.sm.can_on), int(self.sm.ov_skip_next))
        return off, measured, line

    def reset(self, up):
        self.sc.save(up, self.sv)
        self.sv.up_since_boot_ci = u32(self.sv.up_since_boot_ci + u32(up - self.up_mark))
        self.sv.unconfirmed += 1
        line = "R %d %d %d %d" % (self.sv.unconfirmed, self.sv.up_since_boot_ci, int(self.sv.protect_done),
                                  self.sv.revoked_left_s)
        self.boot()
        return line


# ---------------- random scenarios ----------------

class Step:
    """One scenario step as the invariant checks see it."""

    def __init__(self, kind, t, up, state, o, ao, w, net, can_on, mv, measured, car_awake):
        self.kind, self.t, self.up, self.state, self.o, self.ao, self.w = kind, t, up, state, o, ao, w
        self.net, self.can_on, self.mv, self.measured, self.car_awake = net, can_on, mv, measured, car_awake


def scenario(seed, days=20, net_mix="normal", reset_rate=None, measure_awake_s=None):
    """Generate inputs (up, mv, act, fitted, cal, net, ra, kind, meas) with time driven by the mirror's own
    measure interval, CAN watch ticks every 60 s while the domain is on, an immediate measurement after a
    check-in that paused CAN, and random resets; plus the mirror's output lines."""
    rnd = random.Random(seed)
    if measure_awake_s is None:
        measure_awake_s = rnd.choice([60, 60, 120, 300, 900])
    if reset_rate is None:
        reset_rate = rnd.choice([0.0, 0.0005, 0.002])
    dev = Device(measure_awake_s)
    t = 0          # scenario time (continues across resets)
    boot_t = 0     # scenario time of the last reset: uptime = t - boot_t
    battery = rnd.randint(12350, 12750)
    car_awake = False
    bus_silent = False
    until = rnd.randint(3600, 6 * 3600)
    fitted = rnd.random() < 0.8
    cal = rnd.random() < 0.1
    inputs, lines, steps = [], [], []
    end = days * 86400

    def voltage():
        nonlocal battery
        if car_awake:
            battery = min(12800, battery + 2)
            mv = rnd.randint(13300, 14500)
            if rnd.random() < 0.03:
                mv = rnd.randint(12600, 12990)  # a short dip under load while awake
            act = 0 if bus_silent else rnd.randint(0, 400)
        else:
            r = rnd.random()
            if r < 0.0008:
                battery -= rnd.randint(300, 900)  # a load switched on overnight
            elif r < 0.0012:
                battery = rnd.randint(11000, 11700)  # deep discharge
            elif r < 0.0020:
                battery = min(12800, battery + rnd.randint(300, 900))  # recovers while asleep (trickle charger)
            elif battery < 12100 and r < 0.05:
                battery += rnd.choice([-1, 1]) * rnd.randint(300, 500)  # swings around the self-protect cutoff
            battery -= rnd.randint(0, 1)
            if battery < 10500:
                battery = 12600
            mv = battery + rnd.randint(-4, 4)
            if rnd.random() < 0.002:
                mv = rnd.randint(13000, 13100)  # DC-DC blip while asleep
            act = 0
        if rnd.random() < 0.001:
            mv = rnd.randint(21000, 24000)  # jump start / overvoltage
        return mv, act

    next_watch = None
    while t < end:
        if t >= until:
            car_awake = not car_awake
            bus_silent = car_awake and rnd.random() < 0.1
            until = t + (rnd.randint(600, 4 * 3600) if car_awake else rnd.randint(1800, 20 * 3600))
        mv, act = voltage()
        if net_mix in ("normal", "harsh"):
            weights = ([85, 9, 1, 0.5, 0.2, 1, 1, 2, 1.5, 3] if net_mix == "normal" else
                       [45, 10, 1, 0.5, 0.2, 1, 1, 2, 40, 25])
            net = rnd.choices([NET_OK, NET_FAIL, NET_BAD_REQUEST, NET_UNAUTH, NET_REVOKED, NET_SEQ_CONFLICT,
                               NET_TOO_LARGE, NET_RATE_LIMITED, NET_CONN_FAIL, NET_NO_NETWORK], weights)[0]
        elif net_mix == "nonet":
            net = NET_NO_NETWORK
        else:
            net = NET_FAIL
        ra = rnd.randint(0, 7200) if rnd.random() < 0.95 else rnd.choice([0x7FFFFFFF, 0xFFFFFFF0, 10 ** 9])
        up = t - boot_t
        was_on = dev.sm.can_on
        measured = dev.sm.should_measure()
        o, ao, w, line = dev.step(up, mv, act, fitted, cal, net, ra)
        inputs.append((up, mv, act, int(fitted), int(cal), net, ra, 0, 1))
        lines.append(line)
        steps.append(Step(0, t, up, dev.sm.state, o, ao, w, net, dev.sm.can_on, mv, measured, car_awake))
        nxt = t + (30 if o.paused else o.next_measure_s)  # main.c measures again right after a paused check-in
        if dev.sm.can_on and not was_on:
            next_watch = t + CAN_WATCH_S
        # CAN watch ticks between the stored measurements, while the domain is on
        while dev.sm.can_on and next_watch is not None and next_watch < nxt and next_watch < end:
            wt = next_watch
            if wt >= until:
                car_awake = not car_awake
                bus_silent = car_awake and rnd.random() < 0.1
                until = wt + (rnd.randint(600, 4 * 3600) if car_awake else rnd.randint(1800, 20 * 3600))
            wmv, wact = voltage()
            meas = 1 if rnd.random() < 0.9 else 0  # 0: radio connected, no sample
            off, wmeasured, wline = dev.watch(wt - boot_t, wmv, wact, meas)
            inputs.append((wt - boot_t, wmv, wact, int(fitted), int(cal), 0, 0, 1, meas))
            lines.append(wline)
            steps.append(Step(1, wt, wt - boot_t, dev.sm.state, None, None, -1, 0, dev.sm.can_on, wmv, wmeasured,
                              car_awake))
            next_watch = wt + CAN_WATCH_S
        t = nxt
        # Resets: more likely in self-protect (a brownout loop on a weak battery)
        rate = reset_rate * (40 if dev.sm.state == CAR_PROTECT else 1)
        if rate > 0 and rnd.random() < rate:
            rt = t - 1
            line = dev.reset(rt - boot_t)
            inputs.append((rt - boot_t, 0, 0, int(fitted), int(cal), 0, 0, 2, 0))
            lines.append(line)
            steps.append(Step(2, rt, rt - boot_t, dev.sm.state, None, None, -1, 0, False, 0, False, car_awake))
            boot_t = t
            next_watch = None
    return inputs, lines, steps, measure_awake_s


def find_trace_binary():
    env = os.environ.get("OL_SM_TRACE")
    if env and os.path.exists(env):
        return env
    here = os.path.dirname(os.path.abspath(__file__))
    for name in ("sm_trace.exe", "sm_trace"):
        p = os.path.join(here, "build", name)
        if os.path.exists(p):
            return p
    return shutil.which("sm_trace")


# ---------------- tests ----------------

class CarStateMachineTests(unittest.TestCase):
    def setUp(self):
        self.s = Settings()
        self.sm = CarSM()

    def step(self, up, mv, act=0, fitted=True):
        return self.sm.step(self.s, up, mv, self.sm.should_measure(), False, fitted, act)

    def test_boot_parked_and_resting(self):
        o = self.step(0, 12600)
        self.assertEqual(self.sm.state, CAR_PARKED)
        self.assertTrue(o.flags & FL_RESET)
        self.assertEqual(o.next_measure_s, 300)
        self.assertFalse(self.step(1500, 12600).flags & FL_RESTING)
        self.assertTrue(self.step(1800, 12600).flags & FL_RESTING)

    def test_wake_and_sleep(self):
        self.step(0, 12600)
        o = self.step(300, 13500)
        self.assertEqual(self.sm.state, CAR_AWAKE)
        self.assertTrue(o.awake_start and o.can_on)
        self.assertEqual(o.next_measure_s, 60)
        o = self.step(360, 12900, act=3)
        self.assertEqual(self.sm.state, CAR_AWAKE)
        self.assertTrue(o.can_off)  # CAN off at the first reading below the threshold
        self.assertEqual(o.can_on_secs, 60)
        o = self.step(420, 12900, act=3)
        self.assertEqual(self.sm.state, CAR_PARKED)
        self.assertTrue(o.awake_end and o.flush_upload)
        self.assertFalse(o.can_off)
        self.assertEqual(o.awake_secs, 120)

    def test_dip_resumes_after_two_readings(self):
        self.step(0, 13600)
        self.assertTrue(self.step(60, 12950).can_off)
        self.assertFalse(self.step(120, 13600).can_on)
        self.assertTrue(self.step(180, 13600).can_on)

    def test_watch_cuts_can_between_long_measurements(self):
        self.s.measure_awake_s = 900
        self.assertTrue(self.step(0, 13600).can_on)
        self.assertEqual(self.sm.watch(self.s, 60, 13700, True, 40), (False, 0))
        self.assertEqual(self.sm.watch(self.s, 120, 12700, True, 40), (True, 120))
        self.assertEqual(self.sm.state, CAR_AWAKE)
        self.assertFalse(self.sm.can_on)
        self.step(900, 12700)
        o = self.step(1800, 12700)
        self.assertTrue(o.awake_end)
        self.assertFalse(o.can_off)

    def test_watch_silence_and_pause(self):
        self.s.measure_awake_s = 900
        self.step(0, 13600)
        for t in range(60, 300, 60):
            self.assertFalse(self.sm.watch(self.s, t, 0, False, 0)[0])
        self.assertEqual(self.sm.watch(self.s, 300, 0, False, 0), (True, 300))
        self.assertFalse(self.step(900, 13600, act=5).can_on)  # latched
        sm = CarSM()
        sm.step(self.s, 0, 13600, True, False, True, 0)
        self.assertEqual(sm.pause(100), (True, 100))
        self.assertEqual(sm.pause(110), (False, 0))
        self.assertTrue(sm.step(self.s, 130, 13600, True, False, True, 0).can_on)  # not latched

    def test_12v_only_never_powers_can(self):
        o = self.step(0, 14000, fitted=False)
        self.assertEqual(self.sm.state, CAR_AWAKE)
        self.assertFalse(o.can_on or self.sm.can_on)

    def test_protect_enter_exit(self):
        self.step(0, 12400)
        o = self.step(300, 11500)
        self.assertEqual(self.sm.state, CAR_PROTECT)
        self.assertTrue(o.protect_enter and o.protect_upload and o.flags & FL_PROTECT)
        self.assertEqual(self.step(600, 11899).flags & FL_PROTECT, FL_PROTECT)
        o = self.step(900, 11900)
        self.assertTrue(o.protect_exit)
        self.assertEqual(self.sm.state, CAR_PARKED)

    def test_overvoltage_guard_skips_one(self):
        self.step(0, 12600)
        self.step(60, 21500)
        self.assertFalse(self.sm.should_measure())
        o = self.step(120, 0)
        self.assertTrue(o.flags & FL_SKIPPED)
        self.assertTrue(self.sm.should_measure())

    def test_can_silence_cutoff_latches(self):
        self.assertTrue(self.step(0, 13600).can_on)
        for t in range(60, 300, 60):
            self.assertFalse(self.step(t, 13600).can_off)
        self.assertTrue(self.step(300, 13600).can_off)
        self.assertFalse(self.step(360, 13600, act=50).can_on)
        self.step(420, 12500)
        self.step(480, 12500)
        self.assertTrue(self.step(780, 13600).can_on)

    def test_near_awake_measures_every_minute(self):
        self.assertEqual(self.step(0, 12950).next_measure_s, 60)
        self.assertEqual(self.step(60, 12850).next_measure_s, 300)


class AlertTests(unittest.TestCase):
    def test_low_warn_hysteresis_and_rate_limit(self):
        s = Settings()
        s.drop_mv = 1000
        a = Alerts()
        self.assertEqual(a.step(s, 300, 12150, FL_RESTING)["upload"], 1 << ALERT_LOW_WARN)
        self.assertEqual(a.step(s, 600, 12399, FL_RESTING)["cleared"], 0)
        self.assertEqual(a.step(s, 900, 12400, FL_RESTING)["cleared"], 1 << ALERT_LOW_WARN)
        r = a.step(s, 1200, 12100, FL_RESTING)
        self.assertEqual((r["opened"], r["upload"]), (1 << ALERT_LOW_WARN, 0))

    def test_fast_drop(self):
        s = Settings()
        a = Alerts()
        for t in range(0, 3601, 300):
            a.step(s, t, 12600, 0)
        self.assertEqual(a.step(s, 4200, 12300, 0)["opened"], 1 << ALERT_FAST_DROP)
        self.assertEqual(a.step(s, 4800, 12500, 0)["cleared"], 1 << ALERT_FAST_DROP)


class SchedulerTests(unittest.TestCase):
    def run_at(self, sc, now, car, res, ra=0):
        why, wait = sc.poll(now, car, 14400, 900, BUDGET_NORMAL)
        if why is None:
            return -1, wait
        sc.begin(now, why)
        sc.done(now, res, ra)
        return why, 0

    def test_retry_once_then_slot(self):
        sc = Sched(0)
        self.assertEqual(self.run_at(sc, 0, CAR_PARKED, NET_FAIL)[0], WHY_BOOT)
        self.assertEqual(self.run_at(sc, 900, CAR_PARKED, NET_FAIL)[0], WHY_RETRY)
        self.assertEqual(self.run_at(sc, 1800, CAR_PARKED, NET_FAIL), (-1, 14400 - 1800))

    def test_protect_silence(self):
        sc = Sched(0)
        self.run_at(sc, 0, CAR_PARKED, NET_OK)
        sc.protect()
        self.assertEqual(self.run_at(sc, 100, CAR_PROTECT, NET_OK)[0], WHY_PROTECT)
        self.assertEqual(sc.poll(5 * 86400, CAR_PROTECT, 14400, 900, BUDGET_NORMAL), (None, U32))

    def test_protect_done_survives_a_reset(self):
        sc = Sched(0)
        sc.protect()
        self.assertEqual(self.run_at(sc, 0, CAR_PROTECT, NET_FAIL)[0], WHY_PROTECT)
        sv = Saved(1)
        sc.save(30, sv)
        self.assertTrue(sv.protect_done)
        sc = Sched(0, sv)
        sc.protect()
        self.assertEqual(sc.poll(0, CAR_PROTECT, 14400, 900, BUDGET_NORMAL), (None, U32))

    def test_unauth_once_a_day(self):
        sc = Sched(0)
        self.run_at(sc, 0, CAR_PARKED, NET_UNAUTH)
        tries = [t for t in range(10, 3 * 86400, 10) if self.run_at(sc, t, CAR_PARKED, NET_FAIL)[0] >= 0]
        self.assertEqual(tries, [86400, 2 * 86400])

    def test_conn_fail_retries_once_then_slots(self):
        sc = Sched(0)
        tries = [t for t in range(0, 3 * 14400, 10) if self.run_at(sc, t, CAR_PARKED, NET_CONN_FAIL)[0] >= 0]
        self.assertEqual(tries, [0, 900, 14400, 2 * 14400])

    def test_no_network_backs_off(self):
        sc = Sched(0)
        tries = [t for t in range(0, 5 * 86400, 10) if self.run_at(sc, t, CAR_PARKED, NET_NO_NETWORK)[0] >= 0]
        self.assertEqual(tries, [0, 900, 2 * 14400, 6 * 14400, 6 * 14400 + 86400, 6 * 14400 + 2 * 86400,
                                 6 * 14400 + 3 * 86400])
        # The car wakes: the back-off starts over at the awake interval.
        self.assertEqual(self.run_at(sc, 5 * 86400, CAR_AWAKE, NET_NO_NETWORK)[0], WHY_AWAKE)
        self.assertEqual(sc.net_fails, 1)
        self.assertEqual(self.run_at(sc, 5 * 86400 + 900, CAR_AWAKE, NET_OK)[0], WHY_RETRY)
        self.assertEqual(sc.net_fails, 0)


class InvariantTests(unittest.TestCase):
    def check_invariants(self, steps, s=None):
        s = s or Settings()
        last_checkin = None
        alert_uploads = {}
        protect_done = False
        slot_retries = 0
        for st in steps:
            if st.kind == 2:  # reset: a new boot may check in at once
                last_checkin = None
                slot_retries = 0
                alert_uploads = {}
                continue
            # CAN only while AWAKE, and never on after a measured reading below the awake threshold
            if st.can_on or (st.o is not None and st.o.can_on):
                self.assertEqual(st.state, CAR_AWAKE, "CAN on outside AWAKE at %d" % st.t)
            if st.measured and st.mv < s.awake_mv:
                self.assertFalse(st.can_on, "CAN still on after a low reading at %d" % st.t)
            if st.state == CAR_PROTECT:
                self.assertFalse(st.can_on)
            if st.kind == 1:
                continue
            o, ao, w = st.o, st.ao, st.w
            # alert uploads: one per type per 6 h
            for code in (1, 2, 4):
                if ao["upload"] & (1 << code):
                    prev = alert_uploads.get(code)
                    if prev is not None:
                        self.assertGreaterEqual(st.t - prev, ALERT_UPLOAD_GAP_S)
                    alert_uploads[code] = st.t
            # The last protect upload: once per PROTECT episode, also across resets
            if st.state in (CAR_PARKED, CAR_AWAKE):
                protect_done = False
            if w >= 0:
                if last_checkin is not None and w != WHY_RETRY:
                    self.assertGreaterEqual(st.t - last_checkin, MIN_CHECKIN_GAP_S,
                                            "check-ins too close at %d" % st.t)
                if w == WHY_RETRY:
                    slot_retries += 1
                    self.assertLessEqual(slot_retries, 1, "second retry in one slot at %d" % st.t)
                else:
                    slot_retries = 0
                if st.state == CAR_PROTECT:
                    self.assertIn(w, (WHY_PROTECT, WHY_RETRY))
                    self.assertFalse(protect_done and w == WHY_PROTECT, "second protect upload at %d" % st.t)
                    if w == WHY_PROTECT:
                        protect_done = True
                last_checkin = st.t

    def test_random_long_runs(self):
        total = resets = watches = 0
        for seed in range(40):
            _, _, steps, mas = scenario(seed, days=15)
            s = Settings()
            s.measure_awake_s = mas
            self.check_invariants(steps, s)
            total += len(steps)
            resets += sum(1 for x in steps if x.kind == 2)
            watches += sum(1 for x in steps if x.kind == 1)
        self.assertGreater(total, 100000)
        self.assertGreater(resets, 20)
        self.assertGreater(watches, 1000)

    def test_can_off_soon_after_the_car_sleeps(self):
        # With a 15 min owner measure interval, the CAN domain goes off at the first sampled reading
        # after the car sleeps (stored or watch tick); unsampled ticks (radio connected, overvoltage
        # guard) can delay it, but the bus-silence cutoff bounds it at 300 s + one watch period.
        delays = []
        for seed in range(20):
            _, _, steps, _ = scenario(500 + seed, days=10, measure_awake_s=900, reset_rate=0.0)
            asleep_since = None
            pending = False
            for st in steps:
                if st.kind == 2:
                    continue
                if st.car_awake:
                    asleep_since, pending = None, False
                    continue
                if asleep_since is None:
                    asleep_since = st.t
                    pending = st.kind == 1 or st.can_on or (st.o is not None and st.o.can_off)
                if pending and not st.can_on:
                    delays.append(st.t - asleep_since)
                    pending = False
        self.assertGreater(len(delays), 50)
        self.assertLessEqual(max(delays), CAN_SILENT_OFF_S + CAN_WATCH_S)
        self.assertGreaterEqual(sum(1 for d in delays if d == 0) / float(len(delays)), 0.85)

    def test_reset_loop_in_protect_is_not_a_reconnect_loop(self):
        # A weak battery that browns out at every check-in: one last upload, then silence.
        dev = Device()
        dev.step(0, 12400, 0, True, False, NET_OK, 0)
        t = 300
        protect_uploads = 0
        boot_checkins = 0
        for i in range(500):
            o, ao, w, _ = dev.step(t, 11400, 0, True, False, NET_FAIL, 0)
            if w == WHY_PROTECT:
                protect_uploads += 1
            if w == WHY_BOOT:
                boot_checkins += 1
            dev.reset(t + 60)
            t = 0
        self.assertEqual(protect_uploads, 1)
        self.assertEqual(boot_checkins, 0)

    def test_crash_loop_on_a_dead_network(self):
        # Resets every 10 min with no network for 5 days: boot check-ins stop at 3 unconfirmed boots, then one per
        # 24 h of uptime (so unplug + replug still checks in at once on a device that was just offline).
        dev = Device()
        boot_checkins = 0
        for boot in range(5 * 144):
            for k in range(2):
                o, ao, w, _ = dev.step(k * 300, 12600, 0, True, False, NET_FAIL, 0)
                if w == WHY_BOOT:
                    boot_checkins += 1
            dev.reset(600)
        # Boots 1 and 2 check in; from boot 3 (3 unconfirmed) only once per 144 boots of 10 min = 24 h.
        self.assertEqual(boot_checkins, 2 + (5 * 144 - 2) // 144)

    def test_always_failing_network_is_not_a_loop(self):
        _, _, steps, mas = scenario(99, days=10, net_mix="fail", reset_rate=0.0)
        s = Settings()
        s.measure_awake_s = mas
        self.check_invariants(steps, s)
        checkins = [x for x in steps if x.kind == 0 and x.w >= 0]
        # At most 2 attempts per slot; the shortest slot is the 15 min awake interval.
        per_day = len(checkins) / 10.0
        self.assertLess(per_day, 2 * 96 + 10)


    def test_no_network_for_weeks_is_bounded(self):
        # 15 days with no registration at all: at most one 15 min retry per dead spell, asleep slots at most
        # 24 h apart once stretched, so far fewer searches than slots.
        _, _, steps, mas = scenario(77, days=15, net_mix="nonet", reset_rate=0.0)
        s = Settings()
        s.measure_awake_s = mas
        self.check_invariants(steps, s)
        checkins = [x for x in steps if x.kind == 0 and x.w >= 0]
        failing = [x for x in steps if x.kind == 0 and x.w >= 0 and x.state != CAR_AWAKE]
        _, _, steps_f, _ = scenario(77, days=15, net_mix="fail", reset_rate=0.0)
        failing_f = [x for x in steps_f if x.kind == 0 and x.w >= 0 and x.state != CAR_AWAKE]
        self.assertLess(len(failing), len(failing_f))
        self.assertLess(len(checkins) / 15.0, 2 * 96)


class CrossCheckWithC(unittest.TestCase):
    def test_c_and_python_agree(self):
        exe = find_trace_binary()
        if not exe:
            self.skipTest("sm_trace binary not built (python tests/run_tests.py builds it)")
        for seed in range(12):
            mix = "harsh" if seed % 3 == 0 else ("nonet" if seed % 4 == 1 else "normal")
            inputs, lines, _, mas = scenario(1000 + seed, days=10, net_mix=mix)
            data = "\n".join(" ".join(str(x) for x in row) for row in inputs) + "\n"
            out = subprocess.run([exe, str(mas)], input=data, capture_output=True, text=True,
                                 check=True).stdout.splitlines()
            self.assertEqual(len(out), len(lines))
            for i, (c_line, py_line) in enumerate(zip(out, lines)):
                if c_line != py_line:
                    self.fail("seed %d step %d input %s\n  C:  %s\n  Py: %s" % (seed, i, inputs[i], c_line, py_line))


if __name__ == "__main__":
    unittest.main(verbosity=2)
