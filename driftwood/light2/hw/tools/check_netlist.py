"""Netlist rule checks for Nova Light 2 (light2/DESIGN.md 12.3 item 7). Any Python 3:
    kicad-cli sch export netlist -o light2/hw/nova-light-2.net light2/hw/nova-light-2.kicad_sch
    python3 light2/hw/tools/check_netlist.py
Writes nothing; prints one line per check and exits 1 on any failure.
"""
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from netlist_read import read_netlist  # noqa: E402

HW = Path(__file__).resolve().parents[1]
comps, nets = read_netlist(HW / "nova-light-2.net")
net_of = {}          # (ref, pin) -> net name
nodes = {}           # net name -> set of (ref, pin)
for n in nets:
    name = n["name"].lstrip("/")
    nodes[name] = set(n["nodes"])
    for rp in n["nodes"]:
        net_of[rp] = name

fails = []


def check(ok, msg):
    print(("ok   " if ok else "FAIL ") + msg)
    if not ok:
        fails.append(msg)


def refs_on(net):
    return {r for r, _ in nodes.get(net, ())}


# 1. CAN pairs: only connector, ESD and transceiver; no termination or any other part
for n in range(1, 9):
    j = "J5" if n <= 4 else "J7"
    for pol, tpin in (("P", "7"), ("N", "6")):
        net = f"CAN{n}_{pol}"
        check(refs_on(net) == {j, f"D{n}01", f"U{n}02"} and (f"U{n}02", tpin) in nodes[net],
              f"{net}: only {j}, D{n}01, U{n}02 pin {tpin} (no termination) -> {sorted(nodes.get(net, ()))}")
two_pin = [r for r, c in comps.items() if r[0] in "RC" and not r.startswith("#")]
across = [r for r in two_pin if {net_of.get((r, "1")), net_of.get((r, "2"))} & {f"CAN{n}_{p}" for n in range(1, 9) for p in "PN"}]
check(not across, f"no resistor/capacitor touches any CANn_P/CANn_N {across}")

# 2./3. silent control and TX path per channel
for n in range(1, 9):
    s = net_of.get((f"U{n}02", "8"))
    check(nodes.get(s) == {(f"U{n}02", "8"), (f"R{n}07", "2"), (f"R{n}08", "2")},
          f"CH{n}: transceiver S has only R{n}07 and R{n}08")
    check(net_of.get((f"R{n}07", "1")) == "3V3_CAN", f"CH{n}: R{n}07 pulls S to 3V3_CAN (silent default)")
    g = net_of.get((f"U{n}01", "9"))
    check(nodes.get(g) == {(f"U{n}01", "9"), (f"R{n}08", "1")}, f"CH{n}: R{n}08 driven only by U{n}01 GPIO0 (pin 9)")
    check(net_of.get((f"U{n}02", "1")) == net_of.get((f"U{n}01", "1")), f"CH{n}: transceiver TXD = controller TXCAN (TX fitted)")
    check(not comps[f"U{n}01"]["dnp"] and not comps[f"U{n}02"]["dnp"], f"CH{n}: controller and transceiver fitted")

# 4. VBUS only reaches the board through U6/U9 (reverse blocking), U32 (programmer LDO), U34, R61
allowed = {"J6", "U34", "U6", "U9", "U32", "C40", "C58", "C59", "R61", "TP13"}
on_vbus = {r for r in refs_on("VBUS") if not r.startswith("#")}
check(on_vbus <= allowed, f"VBUS parts {sorted(on_vbus)} within {sorted(allowed)}")
for r in on_vbus:
    others = {net_of.get((r, p)) for (rr, p) in net_of if rr == r} - {"VBUS", "GND"}
    if r in ("U6", "U9"):
        continue
    bad = others & {"5V0_AO", "5V_AWAKE", "VBAT_P", "5V_SYS", "5V_WIFI", "OBD12"}
    check(not bad, f"{r}: does not bridge VBUS to {sorted(bad) or 'a supply rail'}")
check(net_of.get(("U6", "6")) == "VBUS" and net_of.get(("U6", "3")) == "5V0_AO", "U6: IN2 = VBUS, IN1 = 5V0_AO")
check(net_of.get(("U9", "6")) == "VBUS" and net_of.get(("U9", "3")) == "5V_AWAKE", "U9: IN2 = VBUS, IN1 = 5V_AWAKE")

# 5. every RP2040 signal that leaves the programmer block goes through U33 (A side), a 2N7002 gate or D4
prog_side = {"U30", "U31", "Y30", "J6", "U34", "U32", "TP32", "TP33", "TP34", "TP35", "D30"}
ok_cross = {("U33", str(p)) for p in range(2, 10)} | {("U33", "19"), ("Q30", "1"), ("Q31", "1"), ("D4", "2")}
for pin, net in sorted(((p, net_of[("U30", p)]) for (r, p) in net_of if r == "U30"), key=lambda x: int(x[0])):
    if net in ("GND", "3V3_PROG", "RP_1V1"):
        continue
    foreign = set()
    for (r, p) in nodes[net]:
        if r == "U30" or r in prog_side or (r, p) in ok_cross:
            continue
        if r[0] in "RC" and {net_of.get((r, "1")), net_of.get((r, "2"))} <= {net, "GND", "3V3_PROG", "RP_XTAL", "BOOTSEL_N",
                                                                             "PROG_LED_A", "USB_D_P", "USB_D_N", "RP_XIN"}:
            continue
        foreign.add((r, p))
    check(not foreign, f"RP2040 pin {pin} ({net}) stays on the programmer side or crosses via U33/2N7002/D4 {sorted(foreign)}")
check(net_of.get(("U33", "20")) == "3V3_PROG", "U33 VCC = 3V3_PROG (switch open without a cable)")
check(net_of.get(("U32", "3")) == "VBUS" and net_of.get(("U32", "2")) == "3V3_PROG", "3V3_PROG comes only from VBUS (U32)")

# 6. ESP isolation: nRF never connects to ESP pins directly
for pin in ("3", "4", "5", "6", "11", "12"):
    net = net_of.get(("U20", pin))
    direct = {r for r in refs_on(net)} & {"U3", "U30"}
    check(not direct, f"ESP pin {pin} ({net}) not wired directly to the nRF or RP2040")

# 7. safe-default pull-downs on enables
for net, r in (("CAN_PWR_EN", "R16"), ("AWAKE_EN", "R45"), ("WIFI_EN", "R53"), ("MEAS_EN", "R9"),
               ("GNSS_ANT_EN", "R67"), ("ESP_EN_PULL", "R34"), ("ESP_BOOT_PULL", "R35")):
    check((r, "1") in nodes.get(net, ()) and net_of.get((r, "2")) == "GND", f"{net} pulled down by {r}")

# 8. no single-node nets (excluding no-connects, which have no net)
single = [n for n, s in nodes.items() if len(s) == 1 and not n.startswith("unconnected")]
check(not single, f"no single-node nets {single}")

dnp = sorted(r for r, c in comps.items() if c["dnp"])
print("DNP parts:", ", ".join(dnp))
print("RESULT:", "FAIL" if fails else "PASS", f"({len(fails)} failures, {len(comps)} parts, {len(nets)} nets)")
sys.exit(1 if fails else 0)
