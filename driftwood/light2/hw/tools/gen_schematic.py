"""Generate the Driftwood Buoy 2 (Nova Light 2, rev A) schematic (KiCad 10) from a netlist-style part table.

Run with the kicad-sch-api venv (pip install "kicad-sch-api==0.5.*" into any venv):
    <venv>/bin/python light2/hw/tools/gen_schematic.py

Implements light2/DESIGN.md (plan 2026-12-15, with the deviations listed in its section 14).
Adapted from light/hw/tools/gen_schematic.py (v0.2). Single sheet. Connectivity is by local net
labels on short wire stubs at every used pin, so the part table below IS the netlist. Unused pins
get no-connect flags. Every part carries Value, Footprint, MPN, Manufacturer, LCSC and Notes; DNP
parts get the KiCad DNP attribute.

Placement is automatic: parts are flowed left to right inside named blocks, using each symbol's
pin extents plus the length of its labels, and blocks are stacked in columns. A geometric check
refuses any accidental join (two nets on one point, a stub over another connection point).

Library note (as v0.2): kicad-sch-api 0.5.x mis-computes pin positions for 90/270 degree
rotations, so every symbol is placed at rotation 0 and pin positions are computed here from the
library pin data (local y-up -> sheet y-down).

Also writes nova-light-2.kicad_pro (v0.2 settings, Light 2 net classes) and
tools/bom_from_generator.json.
"""
from __future__ import annotations

import json
import math
import os
import re
import sys
from pathlib import Path

import kicad_sch_api as ksa

HW = Path(__file__).resolve().parents[1]
PROJECT = "nova-light-2"
SCH = HW / f"{PROJECT}.kicad_sch"
PRO = HW / f"{PROJECT}.kicad_pro"
V02_PRO = HW.parents[1] / "light" / "hw" / "ocean-live-device.kicad_pro"   # read only
LIBSYM = HW / "lib" / f"{PROJECT}.kicad_sym"
PL = f"{PROJECT}:"

GRID = 1.27
STUB = 2.54
CHAR_W = 1.05          # label text width per character at 1.27 mm (estimate for placement)

# --------------------------------------------------------------------------------------
# Footprints (KiCad 10 standard library unless prefixed nova-light-2:)
# --------------------------------------------------------------------------------------
R0402 = "Resistor_SMD:R_0402_1005Metric"
R0603 = "Resistor_SMD:R_0603_1608Metric"
R1206 = "Resistor_SMD:R_1206_3216Metric"
C0402 = "Capacitor_SMD:C_0402_1005Metric"
C0603 = "Capacitor_SMD:C_0603_1608Metric"
C0805 = "Capacitor_SMD:C_0805_2012Metric"
C1206 = "Capacitor_SMD:C_1206_3216Metric"
SOT23 = "Package_TO_SOT_SMD:SOT-23"
SOT23_3 = "Package_TO_SOT_SMD:SOT-23-3"
SOT23_5 = "Package_TO_SOT_SMD:SOT-23-5"
TP = "TestPoint:TestPoint_Pad_D1.0mm"
NA = "n/a"


# Common passives. LCSC codes checked with jlcsearch on 2026-11-16 (v0.2) and 2026-12-15 (new
# values: 12k C25752, 20k C25765, 22k C25768, 5.1k C25905, 330k C25778, 27R C25100, 100pF C1546,
# 33pF C1663). Stock figures for Basic passives were not returned by the API ("n/r").
def res(value, fp=R0402, mpn=None, lcsc=None, mfr="UNI-ROYAL"):
    table = {
        "0R": ("0402WGF0000TCE", "C17168"),
        "27R": ("0402WGF270JTCE", "C25100"),
        "33R": ("0402WGF330JTCE", "C25105"),
        "330R": ("0402WGF3300TCE", "C25104"),
        "1k": ("0402WGF1001TCE", "C11702"),
        "5.1k": ("0402WGF5101TCE", "C25905"),
        "10k": ("0402WGF1002TCE", "C25744"),
        "12k": ("0402WGF1202TCE", "C25752"),
        "20k": ("0402WGF2002TCE", "C25765"),
        "22k": ("0402WGF2202TCE", "C25768"),
        "47k": ("0402WGF4702TCE", "C25792"),
        "100k": ("0402WGF1003TCE", "C25741"),
        "150k": ("0402WGF1503TCE", "C25755"),
        "330k": ("0402WGF3303TCE", "C25778"),
        "1M": ("0402WGF1004TCE", "C26083"),
    }
    if mpn is None:
        mpn, lcsc = table[value]
    return dict(lib="Device:R", value=value, fp=fp, mpn=mpn, lcsc=lcsc, mfr=mfr)


def cap(value, fp=C0402, mpn=None, lcsc=None, mfr="Samsung"):
    table = {
        "100nF": ("CL05B104KO5NNNC", "C1525", C0402, "Samsung"),
        "100nF/50V": ("CC0603KRX7R9BB104", "C14663", C0603, "YAGEO"),
        "1uF": ("CL05A105KA5NQNC", "C52923", C0402, "Samsung"),
        "4.7uF": ("CL10A475KO8NNNC", "C19666", C0603, "Samsung"),
        "10uF": ("CL10A106MA8NRNC", "C96446", C0603, "Samsung"),
        "10uF/50V": ("CL31A106KBHNNNE", "C13585", C1206, "Samsung"),
        "22uF": ("CL21A226MAQNNNE", "C45783", C0805, "Samsung"),
        "10pF": ("CL05C100JB5NNNC", "C32949", C0402, "Samsung"),
        "33pF": ("CL10C330JB8NNNC", "C1663", C0603, "Samsung"),
        "100pF": ("0402CG101J500NT", "C1546", C0402, "FH"),
        "1nF": ("0402B102K500NT", "C1523", C0402, "FH"),
        "10nF": ("CL05B103KB5NNNC", "C15195", C0402, "Samsung"),
    }
    if mpn is None:
        mpn, lcsc, fp, mfr = table[value]
    return dict(lib="Device:C", value=value, fp=fp, mpn=mpn, lcsc=lcsc, mfr=mfr)


def tp(net):
    return dict(lib="Connector:TestPoint", value=f"TP_{net}", fp=TP, mpn=f"{NA} (bare test pad)",
                lcsc="", mfr=NA, pins={"1": net}, note="PCB pad only, no part")


DNP_MATCH = dict(lib="Device:C", value="DNP_match", fp=C0402,
                 mpn="TBD after antenna tuning", lcsc="", mfr="TBD")
N7002 = dict(lib="Transistor_FET:2N7002", value="2N7002", fp=SOT23, mpn="2N7002", lcsc="C8545", mfr="JSCJ")
BAT54C = dict(lib="Diode:BAT54C", value="BAT54C", fp=SOT23, mpn="BAT54C", lcsc="C181200", mfr="LRC",
              note="Dual Schottky, common cathode (1 A1, 2 A2, 3 K). Alt. C171429")
TPS2116 = dict(lib="Power_Management:TPS2116DRL", value="TPS2116DRLR", fp="Package_TO_SOT_SMD:SOT-583-8",
               mpn="TPS2116DRLR", lcsc="C3235557", mfr="Texas Instruments")
SY8089 = dict(lib=PL + "SY8089AAAC", value="SY8089AAAC", fp=SOT23_5, mpn="SY8089AAAC", lcsc="C78988",
              mfr="Silergy")
L22 = dict(lib="Device:L", value="2.2uH 3.2A", fp="Inductor_SMD:L_Changjiang_FNR4030S", mpn="FNR4030S2R2MT",
           lcsc="C167869", mfr="cjiang",
           note="2.2 uH, Irated 3.2 A, Isat 5.8 A, 39 mOhm, 4x4 mm (23k in stock 2026-12-15). Replaces the plan's "
                "SMNR4020-2.2UH (stock not reported). Same land pattern as L1/L2")
XC6206 = dict(lib="Regulator_Linear:XC6206PxxxMR", value="XC6206P332MR-G", fp=SOT23_3, mpn="XC6206P332MR-G",
              lcsc="C5446", mfr="Torex")

# --------------------------------------------------------------------------------------
# Part table. pins: {pin_number: net}; a pin set to None, or missing for parts with
# nc_default, gets a no-connect flag. Parts are placed by block (see BLOCKS).
# --------------------------------------------------------------------------------------
P = []
BLOCKS = {}          # name -> dict(col, title, notes, width)
_cur = [None]


def block(name, col, title, notes=(), width=None):
    BLOCKS[name] = dict(col=col, title=title, notes=list(notes), width=width)
    _cur[0] = name


def add(ref, pins, dnp=False, note=None, **kw):
    d = dict(ref=ref, pins=pins, dnp=dnp, note=note, block=_cur[0])
    d.update(kw)
    P.append(d)


# ======================================================================================
# A. Harness and 12 V input chain
# ======================================================================================
block("A", 0, "A. Harness J5 (CH1-4) / J7 (CH5-8) (2 x JST GH 10P) and 12 V input: R8 sleep link, PTC, TVS, reverse P-FET, pi filter", [
    "J5 (plan J5A): 1 +12V, 2 GND, 3/4 CAN1 H/L, 5/6 CAN2, 7/8 CAN3, 9/10 CAN4.  J7 (plan J5B): 1 +12V, 2 GND, 3/4 CAN5 H/L, 5/6 CAN6, 7/8 CAN7, 9/10 CAN8.",
    "Both pin 1 join at OBD12 ahead of R8: the board runs from either harness. Net CANn_P = CANn_H, CANn_N = CANn_L. NO 120R TERMINATION ANYWHERE.",
    "R8 = 0R whole-board sleep-current link: remove it and meter TP1 -> TP2 (includes F1, D1, Q1/D2 leakage).",
])
for J, chs in (("J5", (1, 2, 3, 4)), ("J7", (5, 6, 7, 8))):
    pins = {"1": "OBD12", "2": "GND", "MP": "GND"}
    for i, n in enumerate(chs):
        pins[str(3 + 2 * i)] = f"CAN{n}_P"
        pins[str(4 + 2 * i)] = f"CAN{n}_N"
    add(J, pins, lib="Connector_Generic_MountingPin:Conn_01x10_MountingPin",
        value=f"Harness GH10 CH{chs[0]}-{chs[-1]}",
        fp="Connector_JST:JST_GH_SM10B-GHS-TB_1x10-1MP_P1.25mm_Horizontal", mpn="SM10B-GHS-TB(LF)(SN)",
        lcsc="C2683602", mfr="JST",
        note=f"Harness CH{chs[0]}-{chs[-1]}: 1 +12V, 2 GND, then H/L pairs. Mating GHR-10V-S + SSHL-002T-P0.2, 26-28 AWG, 1 A per contact. "
             "MP tabs to GND. 35k in stock 2026-12-15")
add("R8", {"1": "OBD12", "2": "OBD12_B"}, **res("0R", fp=R0603, mpn="0603WAF0000T5E", lcsc="C21189"),
    note="Whole-board sleep-current link ahead of F1/D1/Q1: remove and meter TP1 -> TP2")
add("TP1", **tp("OBD12"))
add("TP2", **tp("OBD12_B"))
add("F1", {"1": "OBD12_B", "2": "VIN_F"}, lib="Device:Fuse", value="PTC 1.1A hold 48V",
    fp="Fuse:Fuse_1812_4532Metric", mpn="1812L110/48QR", lcsc="C19723490", mfr="LUTE",
    note="1.1 A hold / 2.2 A trip at 23 C, 48 V (above the 45 V TVS clamp). Sized for the Light 2 load (DESIGN 4.3). "
         "Hold derates with temperature: worst case at 85 C, 9 V can trip (documented). 36.7k in stock")
add("D1", {"1": "VIN_F", "2": "GND"}, lib="Device:D_TVS", value="SMCJ28CA",
    fp="Diode_SMD:D_SMC", mpn="SMCJ28CA", lcsc="C19077606", mfr="R+O",
    note="1.5 kW bidirectional TVS (as v0.2). Alt. C408368")
add("Q1", {"1": "Q1_G", "2": "VBAT_RP", "3": "VIN_F"}, lib="Transistor_FET:AO3401A",
    value="HL2309 60V P-FET", fp=SOT23, mpn="HL2309", lcsc="C28646263", mfr="R+O",
    note="Reverse-polarity P-FET (as v0.2), body diode input->load. AO3401A symbol for the SOT-23 G/S/D pinout. "
         "Light 2 load: ~45 mA typ awake, 0.83 A absolute worst at 9 V")
add("D2", {"1": "VBAT_RP", "2": "Q1_G"}, lib="Device:D_Zener", value="BZT52B15",
    fp="Diode_SMD:D_SOD-123", mpn="BZT52B15", lcsc="C22395570", mfr="R+O")
add("R3", {"1": "Q1_G", "2": "GND"}, **res("1M"))
add("C32", {"1": "VBAT_RP", "2": "GND"}, **cap("10uF/50V"), note="Pi filter, harness side")
add("FB2", {"1": "VBAT_RP", "2": "VBAT_P"}, lib="Device:FerriteBead", value="120R@100MHz 3A",
    fp="Inductor_SMD:L_0805_2012Metric", mpn="BLM21PG121SN1D", lcsc="C79382", mfr="Murata",
    note="Pi filter bead. Up-rated from v0.2 GZ2012D101TF (0.8 A) for the 2 A awake buck: 3 A, 30 mOhm")
add("C31", {"1": "VBAT_P", "2": "GND"}, dnp=True, lib="Device:C_Polarized", value="47uF 50V (DNP)",
    fp="Capacitor_SMD:CP_Elec_6.3x7.7", mpn="RVT1H470M0607", lcsc="C72523", mfr="ROQANG",
    note="Damping electrolytic for the all-ceramic input; fit if hot-plug ringing shows on the prototype")
add("C1", {"1": "VBAT_P", "2": "GND"}, **cap("10uF/50V"))
add("C2", {"1": "VBAT_P", "2": "GND"}, **cap("100nF/50V"))

# ======================================================================================
# B. Always-on 5 V buck (v0.2 U1) and the nRF-side USB power mux
# ======================================================================================
block("B", 0, "B. Always-on 5V0_AO: LMR36506R5 2.2 MHz (as v0.2). U6 TPS2116 mux 5V0_AO / VBUS -> 5V_SYS. U2 3V3 LDO (VDD_GPIO)", [
    "U6 priority mode: MODE = VIN1, PR1 = VIN1 x 330k/1.33M -> VIN1 (5V0_AO) wins above ~4.0 V (VREF 1.0 V +-8 %). Reverse blocking: VBUS never backfeeds 5V0_AO, and 5V0_AO never reaches the USB host.",
    "PR1 divider: 3.8 uA from 5V0_AO, always on (counted in the sleep budget, DESIGN 4.2).",
])
add("U1", {"4": "VBAT_P", "3": "VBAT_P", "1": "GND", "7": "BUCK_VCC", "5": "BUCK_SW", "6": "BUCK_BOOT",
           "8": "5V0_AO", "2": None, "9": "GND"},
    lib=PL + "LMR36506R5RPER", value="LMR36506R5RPER",
    fp=PL + "TI_RPE_VQFN-HR-9_2x2mm_P0.5mm", mpn="LMR36506R5RPER", lcsc="C2866484", mfr="Texas Instruments",
    note="As v0.2: RT to GND = 2.2 MHz, EN tied to VIN, PGOOD unused, PFM at light load (sleep floor). Output now 5V0_AO")
add("C3", {"1": "BUCK_VCC", "2": "GND"}, **cap("1uF"))
add("C4", {"1": "BUCK_BOOT", "2": "BUCK_SW"}, **cap("100nF"))
add("L1", {"1": "BUCK_SW", "2": "5V0_AO"}, lib="Device:L", value="10uH",
    fp="Inductor_SMD:L_Changjiang_FNR4030S", mpn="YNR4030-100M", lcsc="C340393", mfr="YJYCOIN",
    note="As v0.2 (TI eq. 7 at 2.2 MHz -> 10 uH; Isat 1.95 A > ISC max 1.11 A)")
add("R22", {"1": "BUCK_SW", "2": "SNUB"}, dnp=True,
    **res("10R", fp=R0603, mpn="0603WAF100JT5E", lcsc="C22859"), note="DNP SW-node snubber, fit only if EMI scan needs it")
add("C33", {"1": "SNUB", "2": "GND"}, dnp=True, **cap("1nF"), note="DNP SW-node snubber")
add("C5", {"1": "5V0_AO", "2": "GND"}, **cap("22uF"))
add("C6", {"1": "5V0_AO", "2": "GND"}, **cap("22uF"))
add("U6", {"3": "5V0_AO", "5": "5V0_AO", "4": "U6_PR1", "6": "VBUS", "2": "5V_SYS", "7": "5V_SYS",
           "1": "GND", "8": None}, **TPS2116,
    note="nRF-side power mux, priority mode: IN1 5V0_AO, IN2 VBUS. Iq 1.32 uA typ (TI SLVSFG1A). ST unused")
add("R40", {"1": "5V0_AO", "2": "U6_PR1"}, **res("1M"), note="PR1 divider top: switchover ~4.0 V")
add("R41", {"1": "U6_PR1", "2": "GND"}, **res("330k"), note="PR1 divider bottom (C25778 Preferred)")
add("C40", {"1": "VBUS", "2": "GND"}, **cap("1uF"), note="U6 VIN2 local")
add("C42", {"1": "5V_SYS", "2": "GND"}, **cap("10uF"), note="U6 output")
add("U2", {"3": "5V_SYS", "2": "3V3", "1": "GND"}, **XC6206, note="VDD_GPIO LDO (1 uA Iq), from 5V_SYS")
add("C7", {"1": "5V_SYS", "2": "GND"}, **cap("1uF"))
add("C8", {"1": "3V3", "2": "GND"}, **cap("1uF"))

# ======================================================================================
# C. Switched 12 V divider (as v0.2), now on AIN7
# ======================================================================================
block("C", 0, "C. Switched 12V divider: MEAS_EN high -> Q3 on -> Q2 on. Off = 0 uA. VBAT_SENSE -> AIN7 (U3 pin 2, P0.20)", [
    "160k/20k (ratio 0.111): 12.6 V -> 1.40 V. Wait >= 20 ms after MEAS_EN (tau 1.8 ms). Never sample during LTE TX; skip if the last reading > 28 V.",
])
add("Q2", {"2": "VBAT_P", "1": "MEAS_GATE", "3": "DIV_TOP"}, lib="Transistor_FET:BSS84",
    value="BSS84", fp=SOT23, mpn="BSS84", lcsc="C7420340", mfr="R+O")
add("Q3", {"3": "MEAS_PULL", "1": "MEAS_EN", "2": "GND"}, **N7002)
add("R4", {"1": "VBAT_P", "2": "MEAS_GATE"}, **res("100k"))
add("R5", {"1": "MEAS_GATE", "2": "MEAS_PULL"}, **res("150k"))
add("R9", {"1": "MEAS_EN", "2": "GND"}, **res("100k"), note="Keeps the divider off during reset")
add("R1", {"1": "DIV_TOP", "2": "VBAT_SENSE"},
    **res("160k 0.1%", fp=R0603, mpn="PTFR0603B160KP9", lcsc="C351679", mfr="RESI"), note="0.1% 25ppm thin film")
add("R2", {"1": "VBAT_SENSE", "2": "GND"},
    **res("20k 0.1%", fp=R0402, mpn="PTFR0402B20K0P9", lcsc="C2692703", mfr="RESI"), note="0.1% 25ppm thin film")
add("C9", {"1": "VBAT_SENSE", "2": "GND"}, **cap("100nF"))
add("D5", {"1": "3V3", "2": "VBAT_SENSE"}, dnp=True, lib="Device:D", value="1N4148WS (DNP)",
    fp="Diode_SMD:D_SOD-323", mpn="1N4148WS", lcsc="C2128", mfr="JSCJ",
    note="DNP AIN7 clamp to 3V3 for >30 V events (as v0.2)")

# ======================================================================================
# D. Awake buck (car awake only), CAN power switch, 3V3_CAN, Wi-Fi power
# ======================================================================================
block("D", 1, "D. Awake rails: U5 LMR38020 5V_AWAKE (on only while CAN or Wi-Fi is enabled), Q4 5V_CAN, U7 3V3_CAN, U9/U10 Wi-Fi power", [
    "U5 EN = CAN_PWR_EN OR WIFI_PWR_EN (D3) with R45 100k to GND: off through every reset. R46 100k series: limits EN current when VIN = 0 (USB-only).",
    "U5: RT 12k -> ~2.1 MHz (TI eq. 2; above the AM band, inside the 2.1 MHz SYNC range); FB 20k/5.1k -> 4.92 V (VREF 1.0 V). ISD 3 uA typ / 10 uA max (EN low): see DESIGN 4.2.",
    "U9 TPS2116 priority mode: IN1 5V_AWAKE, IN2 VBUS -> 5V_WIFI (the ESP can be powered from USB alone for flashing). U10 EN = WIFI_PWR_EN (nRF) OR RP_WIFI_REQ (RP2040) via D4.",
    "Power-down order (firmware, as v0.2): disconnect SPIA/SPIB pins, all 9 CS, UARTE1 pins, THEN CAN_PWR_EN / WIFI_PWR_EN low. CAN on USB-only power is not supported (5V_AWAKE needs 12 V).",
])
add("U5", {"3": "VBAT_P", "2": "U5_EN", "4": "U5_RT", "1": "GND", "9": "GND", "7": "U5_BOOT", "8": "U5_SW",
           "5": "U5_FB", "6": None}, lib=PL + "LMR38020SDDAR", value="LMR38020SDDAR",
    fp="Package_SO:TI_SO-PowerPAD-8", mpn="LMR38020SDDAR", lcsc="C3192337", mfr="Texas Instruments",
    note="80 V 2 A buck, spread spectrum, PFM. Pinout TI SNVSC40E Table 6-1. PG unused (may be left open). 15.7k in stock")
add("C43", {"1": "VBAT_P", "2": "GND"}, **cap("10uF/50V"), note="U5 input bulk")
add("C44", {"1": "VBAT_P", "2": "GND"}, **cap("10uF/50V"), note="U5 input bulk")
add("C45", {"1": "VBAT_P", "2": "GND"}, **cap("100nF/50V"), note="U5 VIN-GND HF cap, right at pins 3/1")
add("C46", {"1": "U5_BOOT", "2": "U5_SW"}, **cap("100nF"), note="CBOOT 0.1 uF >= 16 V X7R/X5R (TI 8.3.7)")
add("R42", {"1": "U5_RT", "2": "GND"}, **res("12k"), note="RT = 12k -> fSW ~2.1 MHz (TI eq. 2: 30970 x f^-1.027)")
add("L2", {"1": "U5_SW", "2": "5V_AWAKE"}, lib="Device:L", value="4.7uH 3.2A",
    fp="Inductor_SMD:L_Changjiang_FNR4030S", mpn="FNR4030S4R7MT", lcsc="C167874", mfr="cjiang",
    note="4.7 uH: ripple 0.38 A pk-pk at 24 V in, 2.1 MHz (K ~0.2 at 2 A). Irated 2.3 A, Isat 3.2 A: above the 0.96 A "
         "absolute-worst load; below the 3.8 A max HS current limit (short circuit only). 222k in stock")
add("R43", {"1": "5V_AWAKE", "2": "U5_FB"}, **res("20k"), note="RFBT (TI: 10k-100k)")
add("R44", {"1": "U5_FB", "2": "GND"}, **res("5.1k"), note="RFBB: VOUT = 1.0 x (1 + 20/5.1) = 4.92 V")
add("C47", {"1": "5V_AWAKE", "2": "GND"}, **cap("22uF"))
add("C48", {"1": "5V_AWAKE", "2": "GND"}, **cap("22uF"))
add("D3", {"1": "CAN_PWR_EN", "2": "WIFI_PWR_EN", "3": "AWAKE_EN"}, **BAT54C)
add("R45", {"1": "AWAKE_EN", "2": "GND"}, **res("100k"), note="U5 off by default")
add("R46", {"1": "AWAKE_EN", "2": "U5_EN"}, **res("100k"),
    note="EN leakage 5 nA: no drop. Limits current into U5 EN to < 30 uA if EN is high while VIN = 0 (EN abs max VIN + 0.3 V)")
# CAN 5 V switch (v0.2 Q4/Q5 scheme), now from 5V_AWAKE
add("Q4", {"2": "5V_AWAKE", "1": "CAN_PWR_GATE", "3": "5V_CAN"}, lib="Transistor_FET:AO3401A",
    value="AO3401A", fp=SOT23, mpn="AO3401A", lcsc="C15127", mfr="AOS",
    note="5V_CAN switch: 8 transceivers, 6 mA listen-only, +70 mA per channel held dominant (0.56 A all 8). Rated 4 A")
add("Q5", {"3": "CAN_PWR_PULL", "1": "CAN_PWR_EN", "2": "GND"}, **N7002)
add("R15", {"1": "5V_AWAKE", "2": "CAN_PWR_GATE"}, **res("100k"))
add("R16", {"1": "CAN_PWR_EN", "2": "GND"}, **res("100k"), note="CAN domain off by default and through reset")
add("R20", {"1": "CAN_PWR_PULL", "2": "CAN_PWR_GATE"}, **res("47k"), note="Q4 gate slew with C30 (~1 ms)")
add("C30", {"1": "5V_AWAKE", "2": "CAN_PWR_GATE"}, **cap("10nF"), note="Q4 gate-source slew cap")
add("C22", {"1": "5V_CAN", "2": "GND"}, **cap("1uF"))
add("C49", {"1": "5V_CAN", "2": "GND"}, **cap("10uF"), note="5V_CAN bulk (8 transceivers)")
# 3V3_CAN buck
add("U7", {"4": "5V_AWAKE", "1": "U7_EN", "2": "GND", "3": "U7_LX", "5": "U7_FB"}, **SY8089,
    note="3V3_CAN, 2 A: 8 x MCP2518FD (15 mA typ / 20 mA max) + 8 x VIO + flash + HC21 = ~125 mA typ, ~175 mA max. Replaces v0.2 ME6211 LDO")
add("R55", {"1": "CAN_PWR_EN", "2": "U7_EN"}, **res("10k"), note="Series: limits EN current while VIN (5V_AWAKE) is still 0")
add("C36", {"1": "5V_AWAKE", "2": "GND"}, **cap("10uF"), note="U7 input")
add("L3", {"1": "U7_LX", "2": "3V3_CAN"}, **L22)
add("R47", {"1": "3V3_CAN", "2": "U7_FB"}, **res("100k"))
add("R48", {"1": "U7_FB", "2": "GND"}, **res("22k"), note="VOUT = 0.6 x (1 + 100/22) = 3.33 V")
add("C25", {"1": "3V3_CAN", "2": "GND"}, **cap("22uF"), note="U7 output")
# Wi-Fi power
add("U9", {"3": "5V_AWAKE", "5": "5V_AWAKE", "4": "U9_PR1", "6": "VBUS", "2": "5V_WIFI", "7": "5V_WIFI",
           "1": "GND", "8": None}, **TPS2116,
    note="Wi-Fi power mux, priority mode: IN1 5V_AWAKE, IN2 VBUS. Divider on 5V_AWAKE: 0 uA while the car sleeps")
add("R49", {"1": "5V_AWAKE", "2": "U9_PR1"}, **res("1M"))
add("R50", {"1": "U9_PR1", "2": "GND"}, **res("330k"))
add("C51", {"1": "5V_WIFI", "2": "GND"}, **cap("10uF"), note="U9 output / U10 input")
add("D4", {"1": "WIFI_PWR_EN", "2": "RP_WIFI_REQ", "3": "WIFI_EN"}, **BAT54C)
add("R53", {"1": "WIFI_EN", "2": "GND"}, **res("100k"), note="Wi-Fi off by default")
add("R54", {"1": "WIFI_EN", "2": "U10_EN"}, **res("10k"), note="Series: limits EN current while VIN is 0")
add("U10", {"4": "5V_WIFI", "1": "U10_EN", "2": "GND", "3": "U10_LX", "5": "U10_FB"}, **SY8089,
    note="3V3_WIFI: ESP32-C3 345 mA TX peak. EN low: shutdown, 3V3_WIFI = 0 V")
add("L4", {"1": "U10_LX", "2": "3V3_WIFI"}, **L22)
add("R51", {"1": "3V3_WIFI", "2": "U10_FB"}, **res("100k"))
add("R52", {"1": "U10_FB", "2": "GND"}, **res("22k"), note="VOUT = 3.33 V")
add("C52", {"1": "3V3_WIFI", "2": "GND"}, **cap("22uF"), note="U10 output")

# ======================================================================================
# E. nRF9151 SiP, LTE + GNSS antennas, SIM, LED, emergency SWD pads
# ======================================================================================
block("E", 1, "E. nRF9151 SiP (map L2 rev A): LTE-M/NB-IoT + GNSS. VDD from 5V_SYS via FB1, VDD_GPIO = 3V3", [
    "Unused: COEX0-2, MAGPIO, VIO, AUX, RESERVED, SIM_DET (pin 26) = no connect. P0.24 free on TP30.",
    "Deviation from the plan: GNSS antenna bias is switched by P0.23 (GNSS_ANT_EN, app GPIO) instead of COEX0, whose supply/behaviour is unverified.",
])
nrf_pins = {
    "14": "VDD_SIP", "65": "3V3", "10": "NRF_EN", "24": "DEC0", "1": "GND",
    "3": "SWDCLK", "4": "SWDIO", "9": "NRESET",
    "16": "SIM_RST", "17": "SIM_IO", "18": "SIM_CLK", "19": "SIM_VCC",
    "35": "ANT_RF", "42": "GPS_RF",
    # map "L2 rev A" (light2/DESIGN.md 5.1). U3 rotated 90 deg as v0.2: 61-80 face the CAN block
    # top side
    "56": "DBG_TXD",            # P0.00 UARTE0 TX -> U33 -> RP2040 GP5
    "57": "DBG_RXD",            # P0.01 UARTE0 RX <- U33 <- RP2040 GP4
    "58": "MEAS_EN",            # P0.02
    "59": "CAN_PWR_EN",         # P0.03
    # left side (CAN block)
    "61": "SPIA_SCK",           # P0.04 SPIM2
    "62": "SPIA_MOSI",          # P0.05
    "63": "FLASH_CS",           # P0.06
    "64": "CAN1_CS",            # P0.07
    "67": "SPIA_MISO",          # P0.08
    "68": "CANA_INT",           # P0.09 U11 1Y (CH1-4)
    "69": "CAN2_CS",            # P0.10
    "70": "CAN3_CS",            # P0.11
    "72": "CAN4_CS",            # P0.12
    "73": "CAN5_CS",            # P0.13
    "74": "CAN6_CS",            # P0.14
    "75": "CAN7_CS",            # P0.15
    "77": "CAN8_CS",            # P0.16
    "78": "SPIB_SCK",           # P0.17 SPIM3
    "79": "SPIB_MOSI",          # P0.18
    "80": "SPIB_MISO",          # P0.19
    # bottom side
    "2": "VBAT_SENSE",          # P0.20 AIN7
    "5": "CANB_INT",            # P0.21 U11 2Y (CH5-8)
    "6": "VBUS_DET",            # P0.22
    "8": "GNSS_ANT_EN",         # P0.23 (plan: free; now the GNSS bias switch)
    "11": "NRF_P024",           # P0.24 free -> TP30
    "12": "SIM_DET",            # P0.25
    # top side, ESP-AT UARTE1, Wi-Fi power, LED
    "44": "ESP_TXD",            # P0.26 -> U21 -> ESP IO6
    "45": "ESP_RXD",            # P0.27 <- U22 <- ESP IO7
    "47": "ESP_RTS",            # P0.28 -> U21 -> ESP IO5 (CTS)
    "48": "ESP_CTS",            # P0.29 <- U22 <- ESP IO4 (RTS)
    "49": "WIFI_PWR_EN",        # P0.30
    "50": "LED_N",              # P0.31
}
add("U3", nrf_pins, lib="MCU_Nordic:nRF9151-LAxx", value="nRF9151-LACA-R7",
    fp="Package_LGA:Nordic_nRF9151-LAxx_LGA-80-33EP_12.1x11.1mm_P0.5mm", mpn="NRF9151-LACA-R7",
    lcsc="", mfr="Nordic Semiconductor",
    note="Not at LCSC: JLC Global Sourcing quote or consigned (DigiKey). LGA-80: needs X-ray. GPIO map L2 rev A (DESIGN 5.1)",
    nc_default=True)
add("FB1", {"1": "5V_SYS", "2": "VDD_SIP"}, lib="Device:FerriteBead", value="100R@100MHz 0.8A",
    fp="Inductor_SMD:L_0805_2012Metric", mpn="GZ2012D101TF", lcsc="C1015", mfr="Sunlord",
    note="As v0.2. Bring-up option: 0R 0805 (C17477) and compare VDD_SIP ripple during an LTE TX burst")
add("C10", {"1": "5V_SYS", "2": "GND"}, **cap("1uF"))
add("C11", {"1": "5V_SYS", "2": "GND"}, **cap("1uF"))
add("C12", {"1": "VDD_SIP", "2": "GND"}, **cap("22uF"))
add("C34", {"1": "VDD_SIP", "2": "GND"}, **cap("22uF"))
add("C13", {"1": "VDD_SIP", "2": "GND"}, **cap("10uF"))
add("R10", {"1": "VDD_SIP", "2": "NRF_EN"}, **res("10k"), note="ENABLE tied to VDD through a series resistor (as v0.2)")
add("C14", {"1": "NRF_EN", "2": "GND"}, **cap("100nF"))
add("C15", {"1": "DEC0", "2": "GND"}, **cap("4.7uF"), note="DEC0 4.7 uF (as v0.2)")
add("C16", {"1": "3V3", "2": "GND"}, **cap("100nF"))
add("C17", {"1": "3V3", "2": "GND"}, **cap("1uF"))
add("J3", {"C1": "SIM_VCC", "C2": "SIM_RST", "C3": "SIM_CLK", "C5": "GND", "C6": None,
           "C7": "SIM_IO", "CD": "SIM_DET", "SH": "GND"},
    lib=PL + "NanoSIM_CD", value="Nano-SIM push-push", fp=PL + "NanoSIM_BXCONN_SIM304-TZ7P",
    mpn="SIM304-TZ7P", lcsc="C36936580", mfr="BXCONN",
    note="As v0.2 (footprint from the BXCONN layout + EasyEDA pads; keep-out under the contacts). 4.6k in stock")
add("U8", {"1": "SIM_IO", "2": "GND", "3": "SIM_CLK", "4": "SIM_RST", "5": "SIM_VCC", "6": None},
    dnp=True, lib="Power_Protection:SRV05-4", value="SRV05-4 (DNP)", fp="Package_TO_SOT_SMD:SOT-23-6",
    mpn="SRV05-4.TCT", lcsc="C2687126", mfr="UMW", note="DNP SIM ESD array (as v0.2)")
add("C18", {"1": "SIM_VCC", "2": "GND"}, **cap("100nF"))
# LTE antenna (as v0.2)
add("C19", {"1": "ANT_RF", "2": "GND"}, dnp=True, **DNP_MATCH)
add("R11", {"1": "ANT_RF", "2": "ANT_UFL"}, **res("0R"), note="Series element of the LTE pi match")
add("C20", {"1": "ANT_UFL", "2": "GND"}, dnp=True, **DNP_MATCH)
add("J1", {"1": "ANT_UFL", "2": "GND"}, lib="Connector:Conn_Coaxial", value="U.FL LTE",
    fp="Connector_Coaxial:U.FL_Hirose_U.FL-R-SMT-1_Vertical", mpn="U.FL-R-SMT-1(80)", lcsc="C88374",
    mfr="Hirose", note="LTE antenna, within the nRF9151 FCC grant")
# GNSS antenna + switched active-antenna bias
add("C21", {"1": "GPS_RF", "2": "GND"}, dnp=True, **DNP_MATCH)
add("R65", {"1": "GPS_RF", "2": "GPS_M"}, **res("0R"), note="Series element of the GNSS pi match")
add("C23", {"1": "GPS_M", "2": "GND"}, dnp=True, **DNP_MATCH)
add("C24", {"1": "GPS_M", "2": "GPS_UFL"}, **cap("100pF"), note="DC block: the nRF GPS pin never sees the antenna bias")
add("J2", {"1": "GPS_UFL", "2": "GND"}, lib="Connector:Conn_Coaxial", value="U.FL GNSS",
    fp="Connector_Coaxial:U.FL_Hirose_U.FL-R-SMT-1_Vertical", mpn="U.FL-R-SMT-1(80)", lcsc="C88374",
    mfr="Hirose", note="GNSS antenna (active or passive). Active antenna bias on only while GNSS_ANT_EN is high")
add("Q6", {"1": "GNSS_BIAS_G", "2": "5V_SYS", "3": "GNSS_BIAS"}, lib="Transistor_FET:AO3401A",
    value="SI2301CDS", fp=SOT23, mpn="SI2301CDS-T1-GE3", lcsc="C10487", mfr="Vishay",
    note="High-side bias switch (Basic part). AO3401A symbol for the SOT-23 G/S/D pinout. Vgs -5 V (rated +-8 V)")
add("R66", {"1": "5V_SYS", "2": "GNSS_BIAS_G"}, **res("100k"), note="Q6 off by default")
add("Q7", {"1": "GNSS_ANT_EN", "3": "GNSS_BIAS_G", "2": "GND"}, **N7002)
add("R67", {"1": "GNSS_ANT_EN", "2": "GND"}, **res("100k"), note="Bias off through reset")
add("R68", {"1": "GNSS_BIAS", "2": "GNSS_BIAS_R"},
    **res("100R 1206", fp=R1206, mpn="1206W4F1000T5E", lcsc="C17901"),
    note="Current limit: shorted antenna -> 50 mA, 0.25 W (1206 rating). Antenna gets 3.5 V at 15 mA. Deviation: plan had 33R from 3V3")
add("C26", {"1": "GNSS_BIAS_R", "2": "GND"}, **cap("100nF"), note="RF-cold end of the bias choke")
add("L5", {"1": "GNSS_BIAS_R", "2": "GPS_UFL"}, lib="Device:L", value="27nH",
    fp="Inductor_SMD:L_0402_1005Metric", mpn="LQG15HS27NJ02D", lcsc="C12669", mfr="Murata",
    note="GNSS bias choke, SRF ~1.7 GHz (high impedance at 1575 MHz). Leave unfitted for a DC-shorted passive antenna. 32k in stock")
# status LED, now fitted
add("R12", {"1": "3V3", "2": "LED_A"}, **res("1k"))
add("D6", {"2": "LED_A", "1": "LED_N"}, lib="Device:LED", value="LED green",
    fp="LED_SMD:LED_0603_1608Metric", mpn="KT-0603G", lcsc="C12624", mfr="KENTO",
    note="nRF status LED, fitted (P0.31 sinks, active low). v0.2 part C72043 had 0 stock on 2026-12-15")
add("J4", {"1": "3V3", "2": "SWDIO", "3": "NRESET", "4": "SWDCLK", "5": "GND", "6": None},
    lib="Connector:Conn_ARM_SWD_TagConnect_TC2030", value="SWD TC2030-FP (no part)",
    fp="Connector:Tag-Connect_TC2030-IDC-FP_2x03_P1.27mm_Vertical",
    mpn=f"{NA} (pads only; TC2030-IDC cable with legs)", lcsc="", mfr="Tag-Connect",
    note="Emergency nRF SWD backup only; normal flashing is USB-C -> RP2040. PCB pads + leg holes, no part")
add("R19", {"1": "3V3", "2": "NRESET"}, **res("10k"), note="nRESET pull-up (as v0.2)")
add("R64", {"1": "3V3", "2": "DBG_RXD"}, **res("100k"),
    note="UARTE0 RX idles high when the programmer is absent (U33 open): no floating input, 0 uA at idle")
add("TP30", **tp("NRF_P024"))

# ======================================================================================
# F. CAN shared: SPI series resistors, INT combiner, log flash
# ======================================================================================
block("F", 0, "F. CAN shared: two SPI buses (A: CH1-4 + log flash on SPIM2, B: CH5-8 on SPIM3), 330R injection limits, U11 INT AND, U15 log flash", [
    "U11 SN74HC21 on 3V3_CAN: CANA_INT = INT1 AND INT2 AND INT3 AND INT4 (active low: low when any controller interrupts). Same for CANB_INT. Firmware scans CiINT of the 4 controllers on that bus.",
    "INT pull-ups dropped (MCP2518FD INT is push-pull from reset; U11 is on the same rail, so its inputs never float). Deviation from the plan (were DNP-able).",
])
add("R23", {"1": "SPIA_SCK", "2": "SPIA_SCK_C"}, **res("330R"), note="Injection limit into the unpowered CAN domain (bus A)")
add("R24", {"1": "SPIA_MOSI", "2": "SPIA_MOSI_C"}, **res("330R"), note="Injection limit (bus A)")
add("R25", {"1": "SPIB_SCK", "2": "SPIB_SCK_C"}, **res("330R"), note="Injection limit (bus B)")
add("R29", {"1": "SPIB_MOSI", "2": "SPIB_MOSI_C"}, **res("330R"), note="Injection limit (bus B)")
add("U11", {"1": "CAN1_INT", "2": "CAN2_INT", "4": "CAN3_INT", "5": "CAN4_INT", "6": "CANA_INT",
            "9": "CAN5_INT", "10": "CAN6_INT", "12": "CAN7_INT", "13": "CAN8_INT", "8": "CANB_INT",
            "14": "3V3_CAN", "7": "GND", "3": None, "11": None},
    lib=PL + "SN74HC21", value="SN74HC21PWR", fp="Package_SO:TSSOP-14_4.4x5mm_P0.65mm",
    mpn="SN74HC21PWR", lcsc="C507237", mfr="Texas Instruments", note="Dual 4-input AND = active-low OR of the INT lines. 3.8k in stock")
add("C27", {"1": "3V3_CAN", "2": "GND"}, **cap("100nF"), note="U11 VCC")
add("C38", {"1": "3V3_CAN", "2": "GND"}, **cap("4.7uF"), note="3V3_CAN bulk, bus A side")
add("C39", {"1": "3V3_CAN", "2": "GND"}, **cap("4.7uF"), note="3V3_CAN bulk, bus B side")
add("U15", {"1": "FLASH_CS_C", "2": "SPIA_MISO", "3": "FLASH_WPHOLD", "4": "GND", "5": "SPIA_MOSI_C",
            "6": "SPIA_SCK_C", "7": "FLASH_WPHOLD", "8": "3V3_CAN"},
    lib="Memory_Flash:AT25SF081-SSHD-X", value="P25Q64SH-SSH-IT 64Mbit", fp="Package_SO:SOIC-8_3.9x4.9mm_P1.27mm",
    mpn="P25Q64SH-SSH-IT", lcsc="C5263845", mfr="PUYA",
    note="8 MB log/update flash on 3V3_CAN, bus A (as v0.2; AT25SF081 symbol has the same SOIC-8 SPI-NOR pinout)")
add("C35", {"1": "3V3_CAN", "2": "GND"}, **cap("100nF"))
add("C37", {"1": "3V3_CAN", "2": "GND"}, **cap("100nF"), note="U15 VCC local")
add("R26", {"1": "FLASH_CS", "2": "FLASH_CS_C"}, **res("1k"), note="Injection limit")
add("R27", {"1": "3V3_CAN", "2": "FLASH_CS_C"}, **res("10k"), note="CS idle high at power-up")
add("R28", {"1": "3V3_CAN", "2": "FLASH_WPHOLD"}, **res("10k"), note="WP# and HOLD# high")


# ======================================================================================
# G. 8 CAN FD channels
# ======================================================================================
def can_channel(n):
    """One CAN FD channel: MCP2518FD + CA-IF1051VS, 40 MHz crystal, NUP2105L ESD. All TX fitted.

    Refs: Un01 controller, Un02 transceiver, Yn01 crystal, Cn01-Cn05, Rn03/Rn04 CS, Rn06 TXD
    pull-up, Rn07/Rn08 silent control, Rn09 SDO, Dn01 ESD. Bus A for n <= 4, bus B otherwise.
    """
    N = f"CAN{n}"
    bus = "SPIA" if n <= 4 else "SPIB"
    block(f"G{n}", 2 + (n - 1) // 4, f"G{n}. CAN FD channel {n} (bus {'A' if n <= 4 else 'B'}, {'J5' if n <= 4 else 'J7'}) - TX fitted, SILENT BY DEFAULT, no termination")
    # Pin 9 INT0/GPIO0/XSTBY drives S through Rn08. IOCON POR (DS20006027A Reg. 3-2): GPIO, input,
    # XSTBYEN = 0 -> pin floats after power-on/reset/brown-out and Rn07 holds S high (silent).
    add(f"U{n}01", {"1": f"{N}_TXD", "2": f"{N}_RXD", "3": None, "4": f"{N}_INT",
                    "5": f"{N}_OSC2", "6": f"{N}_OSC1", "7": "GND", "8": None,
                    "9": f"{N}_SCTL", "10": f"{bus}_SCK_C", "11": f"{bus}_MOSI_C", "12": f"{N}_SDO",
                    "13": f"{N}_CS_C", "14": "3V3_CAN"},
        lib="Interface_CAN_LIN:MCP2517FD-xSL", value="MCP2518FDT-H/SL",
        fp="Package_SO:SOIC-14_3.9x8.7mm_P1.27mm", mpn="MCP2518FDT-H/SL", lcsc="C626759", mfr="Microchip",
        note="MCP2517FD-xSL symbol (same SOIC-14 pinout). Starts in Configuration mode; firmware uses Listen Only (SERR2LOM=1) "
             "until it opens a TX window. Pin 9 GPIO0 = CANn_SCTL: drive low only during a TX window. CLKO unused (IOCON.SOF at start). "
             "STOCK: 592 at LCSC 2026-12-15 = 74 boards")
    add(f"U{n}02", {"1": f"{N}_TXD", "2": "GND", "3": "5V_CAN", "4": f"{N}_RXD", "5": "3V3_CAN",
                    "6": f"{N}_N", "7": f"{N}_P", "8": f"{N}_S"},
        lib="Interface_CAN_LIN:TJA1051T-3", value="CA-IF1051VS",
        fp="Package_SO:SOIC-8_3.9x4.9mm_P1.27mm", mpn="CA-IF1051VS", lcsc="C5121952", mfr="Chipanalog",
        note="TJA1051T/3 pin-compatible (1 TXD 2 GND 3 VCC 4 RXD 5 VIO 6 CANL 7 CANH 8 S). S high = silent. "
             "Drop-in alternates SIT1051AT/3 C5382551, TJA1051T/3/1J C38695")
    add(f"Y{n}01", {"1": f"{N}_OSC1", "3": f"{N}_OSC2", "2": "GND", "4": "GND"},
        lib="Device:Crystal_GND24", value="40MHz 8pF", fp="Crystal:Crystal_SMD_3225-4Pin_3.2x2.5mm",
        mpn="K3A400000810", lcsc="C18209102", mfr="KYX", note="One crystal per controller (as v0.2)")
    add(f"C{n}01", {"1": f"{N}_OSC1", "2": "GND"}, **cap("10pF"))
    add(f"C{n}02", {"1": f"{N}_OSC2", "2": "GND"}, **cap("10pF"))
    add(f"C{n}03", {"1": "3V3_CAN", "2": "GND"}, **cap("100nF"), note="MCP2518FD VDD")
    add(f"C{n}04", {"1": "5V_CAN", "2": "GND"}, **cap("100nF"), note="Transceiver VCC")
    add(f"C{n}05", {"1": "3V3_CAN", "2": "GND"}, **cap("100nF"), note="Transceiver VIO")
    add(f"R{n}03", {"1": f"{N}_CS", "2": f"{N}_CS_C"}, **res("1k"), note="CS injection limit")
    add(f"R{n}04", {"1": "3V3_CAN", "2": f"{N}_CS_C"}, **res("10k"), note="CS idle high at power-up")
    add(f"R{n}06", {"1": "3V3_CAN", "2": f"{N}_TXD"}, **res("10k"), note="TXD recessive while the controller is in reset")
    add(f"R{n}07", {"1": "3V3_CAN", "2": f"{N}_S"}, **res("10k"), note="SILENT BY DEFAULT: S high")
    add(f"R{n}08", {"1": f"{N}_SCTL", "2": f"{N}_S"}, **res("1k"),
        note=f"U{n}01 GPIO0 (pin 9) is the only driver of S: low = transmitter enabled (TX window), input (reset default) = silent")
    add(f"R{n}09", {"1": f"{N}_SDO", "2": f"{bus}_MISO"}, **res("33R"), note="SDO series on the shared MISO")
    add(f"D{n}01", {"1": f"{N}_P", "2": f"{N}_N", "3": "GND"}, lib="Power_Protection:NUP2105L",
        value="SZNUP2105L", fp=SOT23, mpn="SZNUP2105LT1G", lcsc="C233494", mfr="onsemi",
        note="CAN ESD at the connector (pins 1/2 lines, 3 GND). Replaces PESD1CAN (3.25k stock = 400 boards). 173k in stock")


for _n in range(1, 9):
    can_channel(_n)

# ======================================================================================
# H. Wi-Fi: ESP32-C3-WROOM-02U (ESP-AT over UART1 to the nRF9151)
# ======================================================================================
block("H", 4, "H. Wi-Fi: U20 ESP32-C3-WROOM-02U-N4 (U.FL on the module), ESP-AT on UART1 with RTS/CTS to nRF UARTE1 (Zephyr espressif,esp-at)", [
    "U21/U22 SN74LVC2G34 on 3V3_WIFI: with the ESP off they are unpowered (Ioff): no path from the nRF pins into the ESP, outputs to the nRF high-Z.",
    "ESP-AT default pins (ESP32-C3): AT TX IO7, RX IO6, CTS IO5, RTS IO4; log/download UART0 TX IO21, RX IO20. Verify against the AT build flashed.",
    "Strapping: IO9 = 1 boot from flash, 0 = download (Q31). IO8 and IO2 pulled high. EN RC 10k/1uF (Espressif). Q30 holds EN low (RP2040 reset).",
    "Native USB IO18/IO19 on TP20/TP21 only (emergency flashing with a pigtail).",
])
add("U20", {"1": "3V3_WIFI", "2": "ESP_EN", "3": "ESP_IO4_RTS", "4": "ESP_IO5_CTS", "5": "ESP_IO6_RXD",
            "6": "ESP_IO7_TXD", "7": "ESP_IO8", "8": "ESP_IO9", "9": "GND", "10": None,
            "11": "ESP_U0RXD", "12": "ESP_U0TXD", "13": "ESP_USB_DN", "14": "ESP_USB_DP",
            "15": None, "16": "ESP_IO2", "17": None, "18": None, "19": "GND"},
    lib="RF_Module:ESP32-C3-WROOM-02U", value="ESP32-C3-WROOM-02U-N4",
    fp="RF_Module:ESP32-C3-WROOM-02U", mpn="ESP32-C3-WROOM-02U-N4", lcsc="C2926676", mfr="Espressif",
    note="Pre-certified Wi-Fi module, U.FL on the module (antenna from Espressif's approved list). 4.8k in stock")
add("C53", {"1": "3V3_WIFI", "2": "GND"}, **cap("10uF"), note="At U20 pin 1")
add("C54", {"1": "3V3_WIFI", "2": "GND"}, **cap("100nF"), note="At U20 pin 1")
add("R56", {"1": "3V3_WIFI", "2": "ESP_EN"}, **res("10k"), note="EN RC (Espressif: 10k + 1uF)")
add("C55", {"1": "ESP_EN", "2": "GND"}, **cap("1uF"))
add("R57", {"1": "3V3_WIFI", "2": "ESP_IO9"}, **res("10k"), note="IO9 high: boot from flash")
add("R58", {"1": "3V3_WIFI", "2": "ESP_IO8"}, **res("10k"), note="IO8 high (needed for serial download)")
add("R59", {"1": "3V3_WIFI", "2": "ESP_IO2"}, **res("10k"), note="IO2 high (strap)")
add("U21", {"1": "ESP_TXD", "6": "ESP_IO6_RXD", "3": "ESP_RTS", "4": "ESP_IO5_CTS", "5": "3V3_WIFI", "2": "GND"},
    lib=PL + "SN74LVC2G34", value="SN74LVC2G34DCKR", fp="Package_TO_SOT_SMD:SOT-363_SC-70-6",
    mpn="SN74LVC2G34DCKR", lcsc="C7394024", mfr="UMW", note="nRF -> ESP (TXD, RTS). 38k in stock (TI C347589 alt.)")
add("U22", {"1": "ESP_IO7_TXD", "6": "ESP_RXD", "3": "ESP_IO4_RTS", "4": "ESP_CTS", "5": "3V3_WIFI", "2": "GND"},
    lib=PL + "SN74LVC2G34", value="SN74LVC2G34DCKR", fp="Package_TO_SOT_SMD:SOT-363_SC-70-6",
    mpn="SN74LVC2G34DCKR", lcsc="C7394024", mfr="UMW", note="ESP -> nRF (TXD, RTS)")
add("C56", {"1": "3V3_WIFI", "2": "GND"}, **cap("100nF"), note="U21 VCC")
add("C57", {"1": "3V3_WIFI", "2": "GND"}, **cap("100nF"), note="U22 VCC")
add("Q30", {"1": "ESP_EN_PULL", "3": "ESP_EN", "2": "GND"}, **N7002, note="RP2040 GP14 high = ESP held in reset (esptool RTS)")
add("R34", {"1": "ESP_EN_PULL", "2": "GND"}, **res("100k"), note="Q30 off without the programmer")
add("Q31", {"1": "ESP_BOOT_PULL", "3": "ESP_IO9", "2": "GND"}, **N7002, note="RP2040 GP15 high = download mode at reset (esptool DTR)")
add("R35", {"1": "ESP_BOOT_PULL", "2": "GND"}, **res("100k"), note="Q31 off without the programmer")
add("R60", {"1": "3V3_WIFI", "2": "WIFI_SENSE"}, **res("10k"),
    note="Tells the RP2040 (GP18 via U33 B8, RP2040 pull-down on) that 3V3_WIFI is up before it drives ESP UART0")
add("TP20", **tp("ESP_USB_DN"))
add("TP21", **tp("ESP_USB_DP"))

# ======================================================================================
# J. USB-C programmer: RP2040 debugprobe, isolated by U33
# ======================================================================================
block("J", 4, "J. USB-C -> RP2040 debugprobe (CMSIS-DAP) + ESP flashing bridge. Programmer side powered from VBUS only (U32 -> 3V3_PROG)", [
    "RP2040: GP2 SWCLK, GP3 SWDIO, GP1 nRESET, GP4 UART TX -> nRF P0.01, GP5 UART RX <- nRF P0.00 (stock debugprobe pins; nRESET needs PROBE_PIN_RESET).",
    "Fork 'Driftwood probe': 2nd CDC = ESP UART0 (GP12 TX -> IO20, GP13 RX <- IO21), DTR -> GP15 (IO9), RTS -> GP14 (EN), GP16 powers the ESP, GP17 isolates, GP18 senses 3V3_WIFI.",
    "U33 SN74CB3T3245 (VCC = 3V3_PROG, OE# = GP17, 10k to GND): no cable -> VCC 0 V -> all 8 switches open, both sides Ioff. Every RP2040 line to the nRF or ESP passes U33,",
    "a 2N7002 gate (Q30/Q31) or D4. CB3T (output limited to VCC, full 3.3 V swing) instead of the plan's CBTLV3245A, whose NMOS-only path passes only ~VCC-0.9 V (fails ESP VIH 2.475 V).",
    "USB may power the board for flashing (U6/U9 reverse-blocking muxes). NOT SUPPORTED ON USB POWER: LTE transmit and the CAN side.",
])
add("J6", {"A1": "GND", "B1": "GND", "A12": "GND", "B12": "GND", "A4": "VBUS", "A9": "VBUS", "B4": "VBUS", "B9": "VBUS",
           "A5": "USB_CC1", "B5": "USB_CC2", "A6": "USB_D_P", "B6": "USB_D_P", "A7": "USB_D_N", "B7": "USB_D_N",
           "A8": None, "B8": None, "SH": "GND"},
    lib="Connector:USB_C_Receptacle_USB2.0_16P", value="USB-C 16P",
    fp="Connector_USB:USB_C_Receptacle_HRO_TYPE-C-31-M-12", mpn="TYPE-C-31-M-12", lcsc="C165948", mfr="HRO",
    note="USB 2.0 device, sink only. Shield to GND. Flashing + logs; can power the nRF side and the ESP without 12 V")
add("R30", {"1": "USB_CC1", "2": "GND"}, **res("5.1k"), note="CC1 sink Rd")
add("R31", {"1": "USB_CC2", "2": "GND"}, **res("5.1k"), note="CC2 sink Rd")
add("U34", {"1": "USB_D_P", "6": "USB_D_P", "3": "USB_D_N", "4": "USB_D_N", "5": "VBUS", "2": "GND"},
    lib="Power_Protection:USBLC6-2SC6", value="USBLC6-2SC6", fp="Package_TO_SOT_SMD:SOT-23-6",
    mpn="USBLC6-2SC6", lcsc="C2687116", mfr="UMW", note="USB ESD (D+, D-, VBUS), at J6. Route the pair through pins 1-6 / 3-4")
add("C58", {"1": "VBUS", "2": "GND"}, **cap("4.7uF"), note="VBUS bulk (USB limit 10 uF)")
add("R32", {"1": "USB_D_P", "2": "USB_RP_P"}, **res("27R"), note="RP2040 USB series (hardware design guide)")
add("R33", {"1": "USB_D_N", "2": "USB_RP_N"}, **res("27R"), note="RP2040 USB series")
add("R61", {"1": "VBUS", "2": "VBUS_DET"}, **res("100k"), note="VBUS_DET -> nRF P0.22 (2.5 V); 0 uA without a cable")
add("R62", {"1": "VBUS_DET", "2": "GND"}, **res("100k"))
add("U32", {"3": "VBUS", "2": "3V3_PROG", "1": "GND"}, **XC6206, note="3V3_PROG, from VBUS only")
add("C59", {"1": "VBUS", "2": "GND"}, **cap("1uF"), note="U32 input")
add("C60", {"1": "3V3_PROG", "2": "GND"}, **cap("1uF"), note="U32 output")
rp = {"1": "3V3_PROG", "10": "3V3_PROG", "22": "3V3_PROG", "33": "3V3_PROG", "42": "3V3_PROG", "49": "3V3_PROG",
      "44": "3V3_PROG", "43": "3V3_PROG", "48": "3V3_PROG", "45": "RP_1V1", "23": "RP_1V1", "50": "RP_1V1",
      "57": "GND", "19": "GND", "20": "RP_XIN", "21": "RP_XOUT", "24": None, "25": None, "26": "RP_RUN",
      "46": "USB_RP_N", "47": "USB_RP_P",
      "51": "QSPI_SD3", "52": "QSPI_SCLK", "53": "QSPI_SD0", "54": "QSPI_SD2", "55": "QSPI_SD1", "56": "QSPI_SS",
      "2": "RP_GP0", "3": "PROG_NRESET", "4": "PROG_SWCLK", "5": "PROG_SWDIO", "6": "PROG_UART_TX",
      "7": "PROG_UART_RX", "15": "ESP_FLASH_TX", "16": "ESP_FLASH_RX", "17": "ESP_EN_PULL",
      "18": "ESP_BOOT_PULL", "27": "RP_WIFI_REQ", "28": "ISO_OFF", "29": "WIFI_SENSE_P", "37": "PROG_LED"}
add("U30", rp, lib="MCU_RaspberryPi:RP2040", value="RP2040",
    fp="Package_DFN_QFN:QFN-56-1EP_7x7mm_P0.4mm_EP3.2x3.2mm", mpn="RP2040", lcsc="C2040", mfr="Raspberry Pi",
    note="debugprobe (CMSIS-DAP). Unused GPIO, own SWD = no connect. 43k in stock", nc_default=True)
for i, ref in enumerate(["C61", "C62", "C63", "C64", "C65", "C66"]):
    add(ref, {"1": "3V3_PROG", "2": "GND"}, **cap("100nF"), note="RP2040 IOVDD (one per pin 1/10/22/33/42/49)")
add("C67", {"1": "3V3_PROG", "2": "GND"}, **cap("1uF"), note="RP2040 VREG_VIN")
add("C68", {"1": "RP_1V1", "2": "GND"}, **cap("1uF"), note="RP2040 VREG_VOUT")
add("C69", {"1": "RP_1V1", "2": "GND"}, **cap("100nF"), note="RP2040 DVDD pin 23")
add("C70", {"1": "RP_1V1", "2": "GND"}, **cap("100nF"), note="RP2040 DVDD pin 50")
add("C71", {"1": "3V3_PROG", "2": "GND"}, **cap("100nF"), note="RP2040 USB_VDD")
add("C72", {"1": "3V3_PROG", "2": "GND"}, **cap("100nF"), note="RP2040 ADC_AVDD")
add("Y30", {"1": "RP_XIN", "3": "RP_XTAL", "2": "GND", "4": "GND"}, lib="Device:Crystal_GND24", value="12MHz 20pF",
    fp="Crystal:Crystal_SMD_3225-4Pin_3.2x2.5mm", mpn="X322512MSB4SI", lcsc="C9002", mfr="YXC",
    note="12 MHz, CL 20 pF (Basic)")
add("R36", {"1": "RP_XOUT", "2": "RP_XTAL"}, **res("1k"), note="XOUT series (RP2040 hardware design guide)")
add("C73", {"1": "RP_XIN", "2": "GND"}, **cap("33pF"), note="(33+33)/2 + ~3 pF stray = CL 20 pF")
add("C74", {"1": "RP_XTAL", "2": "GND"}, **cap("33pF"))
add("R37", {"1": "3V3_PROG", "2": "RP_RUN"}, **res("10k"))
add("TP34", **tp("RP_RUN"))
add("U31", {"1": "QSPI_SS", "2": "QSPI_SD1", "3": "QSPI_SD2", "4": "GND", "5": "QSPI_SD0", "6": "QSPI_SCLK",
            "7": "QSPI_SD3", "8": "3V3_PROG"},
    lib=PL + "W25Q16JVUXIQ", value="W25Q16JVUXIQ",
    fp="Package_SON:Winbond_USON-8-1EP_3x2mm_P0.5mm_EP0.2x1.6mm", mpn="W25Q16JVUXIQ", lcsc="C2843335", mfr="Winbond",
    note="2 MB QSPI boot flash (as the Pico). Exposed pad left unconnected")
add("C75", {"1": "3V3_PROG", "2": "GND"}, **cap("100nF"), note="U31 VCC")
add("R38", {"1": "QSPI_SS", "2": "BOOTSEL_N"}, **res("1k"), note="Short TP32 to TP33 at plug-in = BOOTSEL (USB mass storage)")
add("TP32", **tp("BOOTSEL_N"))
add("TP33", **tp("GND"))
add("TP35", **tp("RP_GP0"))
add("R39", {"1": "PROG_LED", "2": "PROG_LED_A"}, **res("1k"))
add("D30", {"2": "PROG_LED_A", "1": "GND"}, lib="Device:LED", value="LED green",
    fp="LED_SMD:LED_0603_1608Metric", mpn="KT-0603G", lcsc="C12624", mfr="KENTO", note="debugprobe activity LED (GP25)")
add("U33", {"2": "PROG_SWCLK", "18": "SWDCLK", "3": "PROG_SWDIO", "17": "SWDIO", "4": "PROG_NRESET", "16": "NRESET",
            "5": "PROG_UART_TX", "15": "DBG_RXD", "6": "PROG_UART_RX", "14": "DBG_TXD",
            "7": "ESP_FLASH_TX", "13": "ESP_U0RXD", "8": "ESP_FLASH_RX", "12": "ESP_U0TXD",
            "9": "WIFI_SENSE_P", "11": "WIFI_SENSE", "19": "ISO_OFF", "20": "3V3_PROG", "10": "GND", "1": None},
    lib=PL + "SN74CB3T3245", value="SN74CB3T3245PWR", fp="Package_SO:TSSOP-20_4.4x6.5mm_P0.65mm",
    mpn="SN74CB3T3245PWR", lcsc="C15298", mfr="Texas Instruments",
    note="Programmer isolation, A = RP2040 side, B = target side. Ioff: open with VCC = 0. $2.04, 3.1k in stock. "
         "Ioff spec max 40 uA per pin (typ nA): measure the sleep current with and without the cable")
add("R63", {"1": "ISO_OFF", "2": "GND"}, **res("10k"), note="U33 on whenever 3V3_PROG is up (stock debugprobe works unmodified)")
add("C76", {"1": "3V3_PROG", "2": "GND"}, **cap("100nF"), note="U33 VCC")

# ======================================================================================
# K. Test pads
# ======================================================================================
block("K", 0, "K. Test pads (rails)")
TPS = [("TP3", "VBAT_P"), ("TP4", "5V0_AO"), ("TP5", "3V3"), ("TP6", "VBAT_SENSE"), ("TP7", "GND"),
       ("TP8", "5V_CAN"), ("TP9", "3V3_CAN"), ("TP10", "5V_SYS"), ("TP11", "5V_AWAKE"), ("TP12", "3V3_WIFI"),
       ("TP13", "VBUS"), ("TP14", "3V3_PROG"), ("TP15", "5V_WIFI")]
for _r, _n in TPS:
    add(_r, **tp(_n))

# ---- PWR_FLAGs (nets whose sources have no power-output pin) -------------------------
FLAGS = ["GND", "VBAT_P", "5V0_AO", "VDD_SIP", "5V_CAN", "5V_AWAKE", "3V3_CAN", "3V3_WIFI", "VBUS"]

TITLE = "Driftwood Buoy 2 (Nova Light 2 rev A): 12 V tracker, LTE-M/NB-IoT + GNSS, Wi-Fi, 8x CAN FD, USB-C programmer"

COLS = [12.7, 287.02, 523.24, 746.76, 970.28]     # column x origins (mm); auto-widened if needed
COL_W = {0: 265.0, 1: 225.0, 2: 215.0, 3: 215.0, 4: 205.0}


# --------------------------------------------------------------------------------------
# Generator
# --------------------------------------------------------------------------------------
def snap(v):
    return round(round(v / GRID) * GRID, 4)


def pin_geom(sym):
    """List of (num, local_x, local_y_down, dx, dy) for each pin (connection point + outward dir)."""
    out = []
    for p in sym.pins:
        ang = math.radians(p.rotation + 180.0)
        out.append((p.number, p.position.x, -p.position.y, round(math.cos(ang)), -round(math.sin(ang))))
    return out


def part_bbox(part, sym):
    """Bounding box (relative to the symbol origin) of the pins, stubs and label text."""
    xs, ys = [0.0], [0.0]
    for num, px, py, dx, dy in pin_geom(sym):
        net = part["pins"].get(num)
        ext = STUB + (len(net) * CHAR_W + 1.5 if net else 0.0)
        xs += [px, px + dx * ext]
        ys += [py, py + dy * ext]
        # label text height across the stub direction
        if dx:
            ys += [py - 1.5, py + 1.5]
        else:
            xs += [px - 1.5, px + 1.5]
    return min(xs) - 1.27, min(ys) - 2.54, max(xs) + 1.27, max(ys) + 2.54


def place(cache):
    col_y = {c: 25.4 for c in COL_W}
    texts = []
    for bname, b in BLOCKS.items():
        parts = [p for p in P if p["block"] == bname]
        col = b["col"]
        x0 = COLS[col]
        width = b["width"] or COL_W[col]
        y = col_y[col]
        texts.append(((x0, y), b["title"], 2.0))
        y += 3.81
        for nline in b["notes"]:
            texts.append(((x0, y), nline, 1.4))
            y += 3.3
        y += 3.0
        cx, rowh = x0, 0.0
        for part in parts:
            sym = cache.get_symbol(part["lib"])
            if sym is None:
                sys.exit(f"symbol not found: {part['lib']}")
            bx0, by0, bx1, by1 = part_bbox(part, sym)
            w, h = bx1 - bx0, by1 - by0
            if cx > x0 and cx + w > x0 + width:
                cx = x0
                y += rowh + 5.08
                rowh = 0.0
            part["at"] = (snap(cx - bx0), snap(y - by0))
            cx += w + 5.08
            rowh = max(rowh, h)
        col_y[col] = y + rowh + 12.7
    print("column heights:", {c: round(v) for c, v in col_y.items()})
    return texts, max(col_y.values())


def main():
    cache = ksa.get_symbol_cache()
    cache.add_library_path(str(LIBSYM))

    texts, ymax = place(cache)

    sch = ksa.create_schematic(PROJECT)
    sch.set_paper_size("A0")
    try:
        sch.set_title_block(title=TITLE, date="2026-12-15", rev="A", company="Driftwood Buoy")
    except Exception as e:  # pragma: no cover
        print("title block not set:", e)

    points = {}      # (x,y) -> list of (owner, net)
    segments = []
    dnp_refs = set()
    bom = []

    def claim(pt, owner, net):
        points.setdefault(pt, []).append((owner, net))

    flag_parts = []
    for i, net in enumerate(FLAGS):
        flag_parts.append(dict(ref=f"#FLG0{i+1:02d}", at=(snap(COLS[4] + 12.7 * (i % 14)), snap(ymax + 12.7)),
                               pins={"1": net}, lib="power:PWR_FLAG", value="PWR_FLAG", fp="", mpn=None,
                               lcsc=None, mfr=None, dnp=False, note=None))
    texts.append(((COLS[4], ymax + 2.54), "PWR_FLAG: rails whose sources are passive pins or regulator pins not typed power-out", 1.4))

    xmax = 0.0
    for part in P + flag_parts:
        ref = part["ref"]
        x, y = snap(part["at"][0]), snap(part["at"][1])
        sym = cache.get_symbol(part["lib"])
        props = {}
        if part.get("mpn") is not None:
            props = {"MPN": part["mpn"], "Manufacturer": part["mfr"], "LCSC": part["lcsc"]}
            if part.get("note"):
                props["Notes"] = part["note"]
        sch.components.add(part["lib"], reference=ref, value=part["value"], position=(x, y),
                           footprint=part["fp"] or None, rotation=0, **props)
        if part["dnp"]:
            dnp_refs.add(ref)

        lib_pins = {p.number: p for p in sym.pins}
        wanted = dict(part["pins"])
        unknown = set(wanted) - set(lib_pins)
        if unknown:
            sys.exit(f"{ref}: pins {unknown} not in {part['lib']}")
        if not part.get("nc_default"):
            missing = set(lib_pins) - set(wanted)
            if missing:
                sys.exit(f"{ref}: pins not assigned: {sorted(missing)}")

        done_pts = set()
        for num, pin in lib_pins.items():
            net = wanted.get(num)
            px, py = snap(x + pin.position.x), snap(y - pin.position.y)
            xmax = max(xmax, px)
            if (px, py) in done_pts:
                continue
            done_pts.add((px, py))
            stacked = [n for n, p2 in lib_pins.items()
                       if snap(x + p2.position.x) == px and snap(y - p2.position.y) == py]
            nets = {wanted.get(n) for n in stacked}
            if len(nets) > 1:
                nets.discard(None)
                if len(nets) > 1:
                    sys.exit(f"{ref}: stacked pins {stacked} on different nets {nets}")
                net = nets.pop()
            if net is None:
                sch.no_connects.add((px, py))
                claim((px, py), ref, "<NC>")
                continue
            ang = math.radians(pin.rotation + 180.0)
            dx, dy = round(math.cos(ang)), -round(math.sin(ang))
            ex, ey = snap(px + dx * STUB), snap(py + dy * STUB)
            sch.add_wire((px, py), (ex, ey))
            rot = 0 if dx == 1 else 180 if dx == -1 else 90 if dy == -1 else 270
            sch.add_label(net, position=(ex, ey), rotation=rot)
            claim((px, py), ref, net)
            claim((ex, ey), ref + ":stub", net)
            segments.append(((px, py), (ex, ey), ref, net))

        if part.get("mpn") is not None:
            bom.append(dict(ref=ref, value=part["value"], footprint=part["fp"], mpn=part["mpn"],
                            manufacturer=part["mfr"], lcsc=part["lcsc"], dnp=part["dnp"],
                            notes=part.get("note") or ""))

    # ---- geometric sanity: no accidental joins -------------------------------------------
    errors = []
    for pt, owners in points.items():
        nets = {n for _, n in owners}
        if len(nets) > 1:
            errors.append(f"point {pt} shared by {owners}")
    by_x = {}
    for pt in points:
        by_x.setdefault(pt[0], []).append(pt)
    by_y = {}
    for pt in points:
        by_y.setdefault(pt[1], []).append(pt)
    for (a, b, ref, net) in segments:
        cands = by_x.get(a[0], []) if a[0] == b[0] else by_y.get(a[1], [])
        for pt in cands:
            if pt in (a, b):
                continue
            if min(a[0], b[0]) <= pt[0] <= max(a[0], b[0]) and min(a[1], b[1]) <= pt[1] <= max(a[1], b[1]):
                errors.append(f"stub {ref}/{net} {a}->{b} passes over {pt} {points[pt]}")
    if errors:
        print("\n".join(errors[:40]))
        sys.exit("geometry errors")

    for (tx, ty), text, size in texts:
        sch.add_text(text, position=(snap(tx), snap(ty)), size=size)
    sch.add_text("Driftwood Buoy 2 (Nova Light 2 rev A) - generated by light2/hw/tools/gen_schematic.py from light2/DESIGN.md. "
                 "Do not hand-edit; change the generator and re-run.", position=(snap(COLS[0]), snap(12.7)), size=2.5)

    sch.save(str(SCH))
    if not os.environ.get("NO_POST"):
        postprocess(SCH, dnp_refs)
    (HW / "tools" / "bom_from_generator.json").write_text(json.dumps(bom, indent=1), encoding="utf-8")
    write_project()
    print(f"wrote {SCH.name}: {len(P)} parts ({len(dnp_refs)} DNP), {len(segments)} labelled pins, "
          f"extent x <= {xmax:.0f} mm, y <= {ymax + 25:.0f} mm")
    if xmax > 1189 or ymax + 25 > 841:
        print("WARNING: drawing extends beyond A0")


# --------------------------------------------------------------------------------------
# Project file: v0.2 settings with Light 2 net classes (DESIGN 11.1)
# --------------------------------------------------------------------------------------
POWER_NETS = ["OBD12", "OBD12_B", "VIN_F", "VBAT_RP", "VBAT_P", "5V0_AO", "5V_SYS", "5V_AWAKE", "5V_CAN",
              "3V3_CAN", "5V_WIFI", "3V3_WIFI", "3V3", "VDD_SIP", "VBUS", "3V3_PROG", "BUCK_SW", "U5_SW",
              "U7_LX", "U10_LX"]


def write_project():
    pro = json.loads(V02_PRO.read_text(encoding="utf-8"))
    ns = pro["net_settings"]
    classes = {c["name"]: c for c in ns["classes"]}
    if "USB" not in classes:
        usb = dict(classes["Default"])
        usb.update(name="USB", track_width=0.2, diff_pair_width=0.2, diff_pair_gap=0.15)
        ns["classes"].append(usb)
    pats = [{"netclass": "Power", "pattern": f"/{n}"} for n in POWER_NETS]
    pats.append({"netclass": "GND", "pattern": "/GND"})
    for n in range(1, 9):
        pats += [{"netclass": "CAN", "pattern": f"/CAN{n}_P"}, {"netclass": "CAN", "pattern": f"/CAN{n}_N"}]
    for n in ("ANT_RF", "ANT_UFL", "GPS_RF", "GPS_M", "GPS_UFL"):
        pats.append({"netclass": "RF", "pattern": f"/{n}"})
    for n in ("USB_D_P", "USB_D_N", "USB_RP_P", "USB_RP_N"):
        pats.append({"netclass": "USB", "pattern": f"/{n}"})
    ns["netclass_patterns"] = pats
    ns.pop("netclass_assignments", None)
    pro["meta"]["filename"] = f"{PROJECT}.kicad_pro"
    pro["sheets"] = []
    pro.get("schematic", {}).pop("legacy_lib_dir", None)
    for k in ("board", "boards"):
        if k == "boards":
            pro[k] = []
    PRO.write_text(json.dumps(pro, indent=2), encoding="utf-8")


def postprocess(path: Path, dnp_refs):
    """Fix KLC private properties, label justification, DNP attributes; hide sourcing fields."""
    txt = path.read_text(encoding="utf-8")

    def fix_private(m):
        text = m.group(2).strip().replace("\\", "\\\\").replace('"', '\\"')
        return f'(property private "{m.group(1)}" "{text}"\n'
    txt = re.sub(r'\(property "private" "([^"]+)" ([^\n"]*)\n', fix_private, txt)

    def fix_label(m):
        blk = m.group(0)
        if re.search(r"\(at [-\d.]+ [-\d.]+ (180|270)\)", blk):
            blk = blk.replace("(justify left bottom)", "(justify right bottom)")
        return blk
    txt = re.sub(r"\(label \"[^\"]*\"\n(?:\t\t.*\n)*?\t\)", fix_label, txt)

    # free text: left-justified so block titles start at the block's left edge
    txt = re.sub(r'(\n\t\(text "[^\n]*\n\t\t\(exclude_from_sim no\)\n\t\t\(at [^\n]*\n\t\t\(effects\n\t\t\t\(font\n\t\t\t\t\(size [^\n]*\n\t\t\t\))\n',
                 r'\1\n\t\t\t(justify left bottom)\n', txt)

    out, i = [], 0
    pat = re.compile(r"\n\t\(symbol\n")
    while True:
        m = pat.search(txt, i)
        if not m:
            out.append(txt[i:])
            break
        start = m.start() + 1
        end = _match_paren(txt, start)
        out.append(txt[i:start])
        blk = txt[start:end]
        ref = re.search(r'\(property "Reference" "([^"]+)"', blk)
        ref = ref.group(1) if ref else ""
        if ref in dnp_refs:
            if "(dnp " in blk:
                blk = re.sub(r"\(dnp (yes|no)\)", "(dnp yes)", blk, count=1)
            else:
                blk = blk.replace("(on_board yes)", "(on_board yes)\n\t\t(dnp yes)", 1)
        blk = _hide_props(blk, ["MPN", "Manufacturer", "LCSC", "Notes", "Footprint", "Datasheet"])
        out.append(blk)
        i = end
    path.write_text("".join(out), encoding="utf-8")


def _hide_props(blk, names):
    for name in names:
        m = re.search(r'\(property "%s" ' % re.escape(name), blk)
        if not m:
            continue
        s = m.start()
        e = _match_paren(blk, s)
        prop = blk[s:e]
        if "(hide yes)" not in prop:
            if "(effects" in prop:
                ps = prop.index("(effects")
                pe = _match_paren(prop, ps)
                prop = prop[:pe - 1] + "\t(hide yes)\n\t\t\t" + prop[pe - 1:]
            blk = blk[:s] + prop + blk[e:]
    return blk


def _match_paren(s, start):
    depth, i, instr = 0, start, False
    while i < len(s):
        c = s[i]
        if instr:
            if c == "\\":
                i += 2
                continue
            if c == '"':
                instr = False
        elif c == '"':
            instr = True
        elif c == "(":
            depth += 1
        elif c == ")":
            depth -= 1
            if depth == 0:
                return i + 1
        i += 1
    raise ValueError("unbalanced")


if __name__ == "__main__":
    main()
