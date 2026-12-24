#!/usr/bin/env python3
"""Build sim-app/src/main/assets/catalog.json, the simulator's property catalog.

Inputs (all plain data):
  --csv        a property list with the columns id_hex,id_decimal,name,type,area,category,direction
               (the complete list, including the properties Driftwood never touches)
  --vhal-props Driftwood's VhalProps.kt (optional): marks which entries Driftwood may read
  --live-data  Driftwood's LiveData.kt (optional): units and labels, taken only from readings
               marked CONFIRMED or GUESS (tests on a car and this project's own analysis)
  --out        where to write the JSON
  --allow-missing  a list of your own may lack some names this script knows; without this, a name that isn't in the
               list is an error (it may be a typing mistake, and its role or pairing would silently be left out)

The catalog says, for every property: id, hex, name, type, area, category, direction, access
(read / write / read_write), whether a read is refused (write-only commands), a default value,
the status/feedback properties a setting updates, and an optional unit and label.

Everything here is a heuristic from the property names, except what was confirmed by tests on a
car (marked "confirmed" in the catalog's sim section; everything else there is marked "guess").
A private catalog can replace it at /sdcard/icc-sim/catalog.json.
"""
import argparse
import csv
import json
import re
import sys

# ---- direction -> access ----------------------------------------------------------------
DIRECTIONS = {
    "ECU->ICC status (likely READ)": "status",
    "ICC->CAN (request/setting; likely WRITE)": "request",
    "raw CAN frame/status (READ)": "raw",
    "HAL-level (unknown)": "hal",
}

# Request names that look like one-shot commands. The car refuses to read these (confirmed for
# ICC_LEFRNTWINCTRL; the rest is a guess from the name).
COMMAND_WORDS = re.compile(r"(CTRL|CMD|REQ|BTN|_REQ\d*|PULSE|TRIG)$")

# Settings that are re-sent by the head unit (…SYNC) behave like settings: readable.

# Write-only on the car although their names look like settings.
WRITE_ONLY = {"FISKER_BUS1_ICC_SETATMLAMPBRI"}

ECU_NAME = re.compile(r"^(FISKER_BUS[12])_([A-Z0-9]+?)_(.+)$")

# Names in the head unit's property list with nothing behind them on the Ocean: left out of the catalog.
NOT_ON_THE_CAR = {"FISKER_BUS1_BCM_FRNTHOODLIDSTS"}

# ---- hand-made pairings: request -> status ---------------------------------------------
# Where the names do not make the pairing clear. These are the simulator's own model of the car.
MANUAL_FEEDBACK = {
    "FISKER_BUS1_ICC_ECCSYSSWTCMD": ["FISKER_BUS1_ECC_ICCSYSSWTCMDFB"],
    "FISKER_BUS1_ICC_ACSWTREQ": ["FISKER_BUS1_ECC_ACSTS"],
    "FISKER_BUS1_ICC_ECCAUTOREQ": ["FISKER_BUS1_ECC_AUTOSTS"],
    "FISKER_BUS1_ICC_ECCINTEXTCIRCREQ": ["FISKER_BUS1_ECC_CIRCSTS"],
    "FISKER_BUS1_ICC_MAXFRNTDEFRSTSET": ["FISKER_BUS1_ECC_MAXFRNTDEFRST"],
    "FISKER_BUS1_ICC_REDEFRSTOPENREQ": ["FISKER_BUS1_BCM_REDEFRSTHEATGCMD"],
    "FISKER_BUS1_ICC_SWH_REQ": ["FISKER_BUS1_BCM_HEATEDSTEERWHLST"],
    "FISKER_BUS1_ICC_DRVRSEATHEATGREQ": ["FISKER_BUS1_DSMC_DRVRSEATHEATGSTS"],
    "FISKER_BUS1_ICC_PASSSEATHEATGREQ": ["FISKER_BUS1_PSM_PASSSEATHEATGSTS"],
    "FISKER_BUS1_ICC_AIRVOLSET": ["FISKER_BUS1_ECC_WINDSPDSTS"],
    "FISKER_BUS1_ICC_DRVRTSET": ["FISKER_BUS1_ECC_DRVRTSETSTS"],
    "FISKER_BUS1_ICC_PASSTSET": ["FISKER_BUS1_ECC_PASSTSETSTS"],
    "FISKER_BUS1_ICC_MUTECTRL": ["FISKER_BUS1_AMP_MUTECTRLSTS"],
    "FISKER_BUS1_ICC_LEFRNTWINCTRL": ["FISKER_BUS1_BCM_LEFRNTWINSTS", "FISKER_BUS2_BCM_AP_FL_LEFRNTWINPOSNINFO"],
    "FISKER_BUS1_ICC_RIFRNTWINCTRL": ["FISKER_BUS1_BCM_RIFRNTWINSTS", "FISKER_BUS2_BCM_AP_FL_RIFRNTWINPOSNINFO"],
    "FISKER_BUS1_ICC_LEREWINCTRL": ["FISKER_BUS1_BCM_LEREWINSTS", "FISKER_BUS2_BCM_AP_FL_LEREWINPOSNINFO"],
    "FISKER_BUS1_ICC_RIREWINCTRL": ["FISKER_BUS1_BCM_RIREWINST", "FISKER_BUS2_BCM_AP_FL_RIREWINPOSNINFO"],
    "FISKER_BUS1_ICC_CENTRLOCKCTRL": ["FISKER_BUS1_BCM_CENLOCKSWTSTS", "FISKER_BUS1_BCM_FRNTDRDOORLOCKSTS"],
    # confirmed in a car: this one alone moves both sides
    "FISKER_BUS1_ICC_DRVRBLOWMODREQ": ["FISKER_BUS1_ECC_DRVRAIROUTLMOD", "FISKER_BUS1_ECC_PASSAIROUTLMOD"],
    # confirmed in a car: the overhead console reports the ambient lighting
    "FISKER_BUS1_ICC_SETATMLAMPBRI": ["FISKER_BUS1_OHC_CRTBRI"],
    "FISKER_BUS1_ICC_ATMLAMPOPENCMD": ["FISKER_BUS1_OHC_FCTCRTSTS"],
    "FISKER_BUS1_ICC_SETCHRGENDSOC": ["FISKER_BUS1_TBOX_SETCHRGENDSOC", "FISKER_BUS2_VCU_VEHCRTCHRGENDSOC"],
}

# ---- roles: what the behaviour engine drives --------------------------------------------
# role -> property name. A private catalog can point a role at another property.
ROLES = {
    "power.mode": "FISKER_POWER_MODE",
    "drive.gear": "FISKER_BUS1_VCU_GEARSIG",
    "drive.gearValid": "FISKER_BUS1_VCU_GEARSIGVLD",
    "drive.speedKmh": "FISKER_BUS1_ESP_VEHSPD",
    "drive.speedValid": "FISKER_BUS1_ESP_VEHSPDVLD",
    "drive.odometerKm": "FISKER_BUS2_BCM_TOTMILG_ODO",
    "battery.socUsable": "FISKER_BUS1_BMS_BAT_SOC_USABLE",
    "battery.socShown": "FISKER_BUS1_BMS_PWRBATTRMNGCPSOC",
    "battery.capacityKwh": "FISKER_BUS1_BMS_BAT_ACTUAL_PACK_CAPACITY",
    "battery.energyKwh": "FISKER_BUS2_VCU_PWRBATTAVLEGY",
    "battery.packVolts": "FISKER_BUS2_BMS_BAT_HVMEASURE_V_PACK",
    "battery.packAmps": "FISKER_BUS2_BMS_BAT_HVMEASURE_CURRENT",
    "battery.packKw": "FISKER_BUS1_BMS_BAT_MEASURE_POWER",
    "battery.rangeKm": "FISKER_BUS2_VCU_DRVGMILG",
    "battery.rangeValid": "FISKER_BUS2_VCU_DRVRNGVLD",
    "charge.plugged": "FISKER_BUS2_VCU_CHRGGUNSTRT",
    "charge.state": "FISKER_BUS2_VCU_CHRGSTS",
    "charge.powerKw": "FISKER_BUS1_VCU_HVBATTACTPWR",
    "charge.limitPct": "FISKER_BUS2_VCU_VEHCRTCHRGENDSOC",
    "climate.outsideC": "FISKER_BUS1_ECC_OUTDT",
    "climate.outsideValid": "FISKER_BUS1_ECC_OUTDTVLD",
    "climate.marker": "FISKER_BUS1_ICC_ECCSYSSWTCMD",
    "climate.on": "FISKER_BUS1_ECC_ICCSYSSWTCMDFB",
    "climate.ac": "FISKER_BUS1_ECC_ACSTS",
    "climate.auto": "FISKER_BUS1_ECC_AUTOSTS",
    "climate.recirc": "FISKER_BUS1_ECC_CIRCSTS",
    "climate.frontDefrost": "FISKER_BUS1_ECC_MAXFRNTDEFRST",
    "climate.rearDefrost": "FISKER_BUS1_BCM_REDEFRSTHEATGCMD",
    "climate.wheelHeat": "FISKER_BUS1_BCM_HEATEDSTEERWHLST",
    "climate.driverSeatHeat": "FISKER_BUS1_DSMC_DRVRSEATHEATGSTS",
    "climate.passengerSeatHeat": "FISKER_BUS1_PSM_PASSSEATHEATGSTS",
    "climate.fan": "FISKER_BUS1_ECC_WINDSPDSTS",
    "climate.driverTempC": "FISKER_BUS1_ECC_DRVRTSETSTS",
    "climate.passengerTempC": "FISKER_BUS1_ECC_PASSTSETSTS",
    "climate.req.ac": "FISKER_BUS1_ICC_ACSWTREQ",
    "climate.req.auto": "FISKER_BUS1_ICC_ECCAUTOREQ",
    "climate.req.recirc": "FISKER_BUS1_ICC_ECCINTEXTCIRCREQ",
    "climate.req.frontDefrost": "FISKER_BUS1_ICC_MAXFRNTDEFRSTSET",
    "climate.req.rearDefrost": "FISKER_BUS1_ICC_REDEFRSTOPENREQ",
    "climate.req.wheelHeat": "FISKER_BUS1_ICC_SWH_REQ",
    "climate.req.driverSeatHeat": "FISKER_BUS1_ICC_DRVRSEATHEATGREQ",
    "climate.req.passengerSeatHeat": "FISKER_BUS1_ICC_PASSSEATHEATGREQ",
    "climate.req.fan": "FISKER_BUS1_ICC_AIRVOLSET",
    "climate.req.driverTemp": "FISKER_BUS1_ICC_DRVRTSET",
    "climate.req.passengerTemp": "FISKER_BUS1_ICC_PASSTSET",
    "audio.req.mute": "FISKER_BUS1_ICC_MUTECTRL",
    "audio.mute": "FISKER_BUS1_AMP_MUTECTRLSTS",
    "window.fl.pos": "FISKER_BUS2_BCM_AP_FL_LEFRNTWINPOSNINFO",
    "window.fr.pos": "FISKER_BUS2_BCM_AP_FL_RIFRNTWINPOSNINFO",
    "window.rl.pos": "FISKER_BUS2_BCM_AP_FL_LEREWINPOSNINFO",
    "window.rr.pos": "FISKER_BUS2_BCM_AP_FL_RIREWINPOSNINFO",
    "window.ql.pos": "FISKER_BUS2_BCM_AP_TL_LEREWINPOSNINFO",
    "window.qr.pos": "FISKER_BUS2_BCM_AP_TL_RIREWINPOSNINFO",
    "window.tailgate.pos": "FISKER_BUS2_BCM_AP_RW_WINPOSNINFO",
    "window.fl.sts": "FISKER_BUS1_BCM_LEFRNTWINSTS",
    "window.fr.sts": "FISKER_BUS1_BCM_RIFRNTWINSTS",
    "window.rl.sts": "FISKER_BUS1_BCM_LEREWINSTS",
    "window.rr.sts": "FISKER_BUS1_BCM_RIREWINST",      # no last S in this one name
    "window.ql.sts": "FISKER_BUS2_BCM_AP_TL_LEREWINSTS",
    "window.qr.sts": "FISKER_BUS2_BCM_AP_TL_RIREWINSTS",
    "window.tailgate.sts": "FISKER_BUS2_BCM_AP_RW_WINSTS",
    "window.fl.req": "FISKER_BUS1_ICC_LEFRNTWINCTRL",
    "window.fr.req": "FISKER_BUS1_ICC_RIFRNTWINCTRL",
    "window.rl.req": "FISKER_BUS1_ICC_LEREWINCTRL",
    "window.rr.req": "FISKER_BUS1_ICC_RIREWINCTRL",
    "lock.req": "FISKER_BUS1_ICC_CENTRLOCKCTRL",
    "lock.central": "FISKER_BUS1_BCM_CENLOCKSWTSTS",
    "lock.driverDoor": "FISKER_BUS1_BCM_FRNTDRDOORLOCKSTS",
    "door.fl": "FISKER_BUS1_BCM_DRFRNTDOORSTS",
    "door.fr": "FISKER_BUS1_BCM_PASFRNTDOORSTS",
    "door.rl": "FISKER_BUS1_BCM_LEREDOORSTS",
    "door.rr": "FISKER_BUS1_BCM_RIREDOORSTS",
    "california.mode": "FISKER_BUS1_TBOX_CALIFORNIA_MODE",
    "california.req": "FISKER_BUS1_ICC_REQCALIFMODHMIBTN",
    "clock.hour": "FISKER_BUS1_TBOX_CRTTI_HR",
    "clock.minute": "FISKER_BUS1_TBOX_CRTTI_MINS",
    "clock.day": "FISKER_BUS1_TBOX_CRTTI_DAY",
    "clock.month": "FISKER_BUS1_TBOX_CRTTI_MTH",
    "clock.year": "FISKER_BUS1_TBOX_CRTTI_YR",
}

# ---- the simulator's model parameters (our own choices; codes marked guess are unknown) ---
SIM = {
    "notes": "Codes marked 'guess' are not known from the car; change them in a private catalog.",
    "markerWindowMs": 1000,
    "bodyRequestsAct": False,
    "seatHeatStatusCodes": [4, 3, 2, 1],
    "seatHeatStatusCodesNote": "guess: request level 0..3 -> status code (4 off, 3 low, 2 mid, 1 high)",
    "gearCodes": {"P": 1, "N": 2, "R": 3, "D": 4},
    "gearCodesNote": "confirmed in a car (it also has 6 = E and 7 = S, which this simulator doesn't use; 5 is reserved)",
    "windowRequestCodes": {"stop": 0, "down": 1, "up": 2},
    "windowRequestCodesNote": "guess: on the real car these requests are accepted but nothing moves",
    "lockRequestCodes": {"lock": 1, "unlock": 2},
    "lockStatusCodes": {"locked": 1, "unlocked": 0},
    "lockCodesNote": "guess",
    "windowStatusCodes": {"closed": 0, "open": 1},
    "windowStatusCodesNote": "0 = closed is confirmed; 1 = open is a guess",
    "windowScales": {
        "door": {"closed": 0.0, "open": 96.5, "note": "confirmed for the front left window: 0 up, 96.5 down"},
        "quarter": {"closed": 127.5, "open": 0.0, "note": "confirmed: reversed, 0 down, 127.5 up"},
        "tailgate": {"closed": 0.0, "open": 96.5, "note": "guess"},
    },
    "windowTravelSeconds": 4.0,
    "batteryCapacityKwh": 106.0,
    "kmPerKwh": 4.5,
    "chargePowerKw": 11.0,
    "drivingKwhPer100Km": 20.0,
    "outsideDriftCPerMinute": 0.5,
}

# ---- defaults (raw values) for readable properties ----------------------------------------
DEFAULTS = {
    "FISKER_POWER_MODE": 2,
    "FISKER_BUS1_VCU_GEARSIGVLD": 1,
    "FISKER_BUS1_ESP_VEHSPD": 0.0,
    "FISKER_BUS1_ESP_VEHSPDVLD": 1,
    "FISKER_BUS2_BCM_TOTMILG_ODO": 12345.0,
    "FISKER_BUS1_BMS_BAT_SOC_USABLE": 60,
    "FISKER_BUS1_BMS_PWRBATTRMNGCPSOC": 60.0,
    "FISKER_BUS1_BMS_BAT_ACTUAL_PACK_CAPACITY": 106.0,
    "FISKER_BUS2_VCU_PWRBATTAVLEGY": 63.6,
    "FISKER_BUS2_BMS_BAT_HVMEASURE_V_PACK": 380.0,
    "FISKER_BUS2_VCU_DRVGMILG": 286,
    "FISKER_BUS2_VCU_DRVRNGVLD": 1,
    "FISKER_BUS2_VCU_CHRGGUNSTRT": 1,          # 2 = cable in, 1 = not
    "FISKER_BUS2_VCU_VEHCRTCHRGENDSOC": 80,
    "FISKER_BUS1_TBOX_SETCHRGENDSOC": 80,
    "FISKER_BUS1_ECC_OUTDT": 12.0,
    "FISKER_BUS1_ECC_OUTDTVLD": 1,
    "FISKER_BUS1_ECC_DRVRTSETSTS": 21.0,
    "FISKER_BUS1_ECC_PASSTSETSTS": 21.0,
    "FISKER_BUS1_ICC_DRVRTSET": 21.0,
    "FISKER_BUS1_ICC_PASSTSET": 21.0,
    "FISKER_BUS1_ECC_WINDSPDSTS": 2,
    "FISKER_BUS1_ICC_AIRVOLSET": 2,
    "FISKER_BUS1_ECC_ICCSYSSWTCMDFB": 1,
    "FISKER_BUS1_ECC_AUTOSTS": 1,
    "FISKER_BUS1_ECC_DRVRAIROUTLMOD": 1,       # face
    "FISKER_BUS1_ECC_PASSAIROUTLMOD": 1,
    "FISKER_BUS1_DSMC_DRVRSEATHEATGSTS": 4,
    "FISKER_BUS1_PSM_PASSSEATHEATGSTS": 4,
    "FISKER_BUS1_VCU_BATTVOLT": 12.6,
    "FISKER_BUS1_AMP_INTVOLT": 12.6,
    "FISKER_BUS1_IBS_STATEOFCHARGE": 85,
    "FISKER_BUS1_BMS_BATTAVRGT": 22,
    "FISKER_BUS2_BMS_RMCHRGTI_TRGTSOC": 65535,
    "FISKER_BUS2_BMS_RMCHRGTI_FULLCHRG": 65535,
    "FISKER_BUS2_BCM_AP_TL_LEREWINPOSNINFO": 127.5,
    "FISKER_BUS2_BCM_AP_TL_RIREWINPOSNINFO": 127.5,
    "FISKER_BUS1_BCM_CENLOCKSWTSTS": 1,
    "FISKER_BUS1_BCM_FRNTDRDOORLOCKSTS": 1,
    "FISKER_BUS1_TBOX_4GSIGIND": 3,
    "FISKER_BUS1_TBOX_CONN_TYP": 2,
}


def parse_vhal_props(path):
    """name -> (type tag, category) from Driftwood's VhalProps.kt."""
    out = {}
    if not path:
        return out
    pat = re.compile(r'Prop\("([A-Z0-9_]+)",\s*(\d+),\s*"(0x[0-9a-fA-F]+)",\s*"(\w+)",\s*(true|false),\s*"([^"]+)"\)')
    with open(path, encoding="utf-8") as f:
        for m in pat.finditer(f.read()):
            out[m.group(1)] = {"tag": m.group(4), "global": m.group(5) == "true", "category": m.group(6)}
    return out


def parse_live_data(path):
    """name -> {unit, label} for readings marked CONFIRMED (C) or GUESS (G) only."""
    out = {}
    if not path:
        return out
    pat = re.compile(r'Reading\("([A-Z0-9_]+)",\s*Group\.\w+,\s*"([^"]*)",\s*"([^"]*)",\s*([CGF])\b')
    with open(path, encoding="utf-8") as f:
        for m in pat.finditer(f.read()):
            name, label, unit, conf = m.groups()
            if conf in ("C", "G"):
                out[name] = {"label": label, "unit": unit, "confidence": "confirmed" if conf == "C" else "guess"}
    return out


def tail_of(name):
    m = ECU_NAME.match(name)
    return (m.group(2), m.group(3)) if m else (None, None)


def feedback_candidates(req_name, by_tail):
    """Status properties a request most likely shows up in, from the names alone."""
    ecu, s = tail_of(req_name)
    if ecu != "ICC":
        return []
    tails = [s + "STS", s + "FB", s + "STSFB", s + "SETSTS", s + "SETFB"]
    for suf, reps in (("REQ", ["STS", "FB"]), ("CTRL", ["STS", "CTRLSTS"]), ("SET", ["SETSTS", "STS", "SETFB", "SETSTSFB"]),
                      ("CMD", ["STS", "FB"]), ("SETTING", ["SETTINGSTS", "STS", "FB"])):
        if s.endswith(suf):
            base = s[: -len(suf)]
            tails += [base + r for r in reps]
    found = []
    for t in tails:
        for name in by_tail.get(t, []):
            if name != req_name and name not in found:
                found.append(name)
    return found


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--csv", required=True)
    ap.add_argument("--vhal-props")
    ap.add_argument("--live-data")
    ap.add_argument("--out", required=True)
    ap.add_argument("--allow-missing", action="store_true")
    a = ap.parse_args()

    rows = [r for r in csv.DictReader(open(a.csv, encoding="utf-8")) if r["name"] not in NOT_ON_THE_CAR]
    vp = parse_vhal_props(a.vhal_props)
    live = parse_live_data(a.live_data)
    names = {r["name"] for r in rows}

    by_tail = {}
    for r in rows:
        ecu, t = tail_of(r["name"])
        if ecu and ecu != "ICC":
            by_tail.setdefault(t, []).append(r["name"])

    props = []
    paired = 0
    for r in sorted(rows, key=lambda r: int(r["id_decimal"])):
        name = r["name"]
        pid = int(r["id_decimal"])
        hexid = "0x%08x" % pid
        if r["id_hex"].lower() != hexid:
            print("warning: %s: hex %s does not match id %d" % (name, r["id_hex"], pid), file=sys.stderr)
        direction = DIRECTIONS.get(r["direction"], "hal")
        if direction == "request":
            access = "write" if COMMAND_WORDS.search(name) or name in WRITE_ONLY else "read_write"
        elif direction == "hal":
            access = "read_write" if "_SET_" in name else "read"
        else:
            access = "read"
        p = {
            "id": pid,
            "hex": hexid,
            "name": name,
            "type": r["type"],
            "area": r["area"],
            "category": r["category"],
            "direction": direction,
            "access": access,
        }
        if name in vp:
            p["driftwood"] = True
        fb = MANUAL_FEEDBACK.get(name) or (feedback_candidates(name, by_tail) if direction == "request" else [])
        fb = [n for n in fb if n in names]
        if fb:
            p["feedback"] = fb
            paired += 1
        if name in live:
            p.update({k: v for k, v in live[name].items() if v})
        if name in DEFAULTS:
            p["default"] = DEFAULTS[name]
        elif access != "write":
            if r["type"] == "FLOAT":
                p["default"] = 0.0
            elif r["type"] == "INT32":
                p["default"] = 1 if name.endswith("VLD") else 0
        props.append(p)

    missing = sorted({n for n in list(ROLES.values()) + [x for v in MANUAL_FEEDBACK.values() for x in v] + list(MANUAL_FEEDBACK) + list(WRITE_ONLY)} - names)
    if missing and not a.allow_missing:
        sys.exit("role/pairing names that are not in this property list (nothing written): " + ", ".join(missing))
    roles = {k: v for k, v in ROLES.items() if v in names}
    out = {
        "format": 1,
        "about": "ICC simulator property catalog: ids, types and directions of the vehicle HAL properties, "
                 "with the simulator's own defaults and pairings. Data only.",
        "count": len(props),
        "roles": roles,
        "sim": SIM,
        "properties": props,
    }
    with open(a.out, "w", encoding="utf-8") as f:
        json.dump(out, f, indent=1, ensure_ascii=False)
        f.write("\n")
    print("wrote %s: %d properties, %d settings paired with feedback, %d roles" % (a.out, len(props), paired, len(roles)))
    if missing:
        shown = ", ".join(missing[:8]) + (" and %d more" % (len(missing) - 8) if len(missing) > 8 else "")
        print("note: %d role/pairing names are not in this property list (skipped): %s" % (len(missing), shown))


if __name__ == "__main__":
    main()
