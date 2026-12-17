"""Generate the Ocean Live device v0.2 schematic (KiCad 10) from a netlist-style part table.

Run with the kicad-sch-api venv:
    python tools\\gen_schematic.py

Implements design-v0.1.md (../../design-v0.1.md), schematic v0.2 (4 CAN FD channels). Single sheet, A1.
Connectivity is by local net labels on short wire stubs at every used pin, so the
part table below IS the netlist. Unused pins get no-connect flags. Every part
carries Value, Footprint, MPN, Manufacturer and LCSC fields; DNP parts get the
KiCad DNP attribute.

Notes on the library: kicad-sch-api 0.5.x mis-computes pin positions for 90/270
degree rotations, so every symbol is placed at rotation 0 and pin positions are
computed here from the library pin data (local y-up -> sheet y-down).
"""
from __future__ import annotations

import json
import math
import re
import sys
from pathlib import Path

import kicad_sch_api as ksa

HW = Path(__file__).resolve().parents[1]
PROJECT = "ocean-live-device"
SCH = HW / f"{PROJECT}.kicad_sch"
LIBSYM = HW / "lib" / f"{PROJECT}.kicad_sym"

GRID = 1.27
STUB = 2.54

# --------------------------------------------------------------------------------------
# Footprints (KiCad 10 standard library unless prefixed ocean-live-device:)
# --------------------------------------------------------------------------------------
R0402 = "Resistor_SMD:R_0402_1005Metric"
R0603 = "Resistor_SMD:R_0603_1608Metric"
C0402 = "Capacitor_SMD:C_0402_1005Metric"
C0603 = "Capacitor_SMD:C_0603_1608Metric"
C0805 = "Capacitor_SMD:C_0805_2012Metric"
C1206 = "Capacitor_SMD:C_1206_3216Metric"
SOT23 = "Package_TO_SOT_SMD:SOT-23"
SOT23_3 = "Package_TO_SOT_SMD:SOT-23-3"
TP = "TestPoint:TestPoint_Pad_D1.0mm"

NA = "n/a"

# Common passives (LCSC codes checked against jlcsearch 2026-11-16; B = JLC Basic)
def res(value, fp=R0402, mpn=None, lcsc=None, mfr="UNI-ROYAL"):
    table = {
        "0R": ("0402WGF0000TCE", "C17168"),
        "1k": ("0402WGF1001TCE", "C11702"),
        "4.7k": ("0402WGF4701TCE", "C25900"),
        "47k": ("0402WGF4702TCE", "C25792"),
        "10k": ("0402WGF1002TCE", "C25744"),
        "100k": ("0402WGF1003TCE", "C25741"),
        "150k": ("0402WGF1503TCE", "C25755"),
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

# --------------------------------------------------------------------------------------
# Part table. pins: {pin_number: net}; a pin set to None, or missing for parts listed in
# NC_DEFAULT, gets a no-connect flag. "at" is the symbol origin on the sheet (mm).
# --------------------------------------------------------------------------------------
P = []


def add(ref, at, pins, dnp=False, note=None, **kw):
    d = dict(ref=ref, at=at, pins=pins, dnp=dnp, note=note)
    d.update(kw)
    P.append(d)


# ---- Block A: OBD input and protection --------------------------------------------
yA = 63.5
# J5: 11-way JST GH (1.25 mm, positive latch, SMD) harness connector. The harness carries
# OBD 16 / 4 / 5 and four CAN pairs. CH1 is chosen in the harness: OBD 6/14 (OBD-only
# install) or DLC1 1/2 (EV bus). CH2 Thermal = DLC1 3/4, CH3 Body = DLC1 9/10,
# CH4 Inverter = DLC1 17/18. MP = the two solder tabs, tied to GND (review 2026-11-18: they had been
# joined by a floating 16 mm trace behind the harness pins; on GND they join the pour).
add("J5", (30.48, 63.5), {"1": "OBD16", "2": "GND", "3": "GND",
                          "4": "CAN1_HC", "5": "CAN1_LC", "6": "CAN2_HC", "7": "CAN2_LC",
                          "8": "CAN3_HC", "9": "CAN3_LC", "10": "CAN4_HC", "11": "CAN4_LC", "MP": "GND"},
    lib="Connector_Generic_MountingPin:Conn_01x11_MountingPin", value="Harness JST GH 11P",
    fp="Connector_JST:JST_GH_SM11B-GHS-TB_1x11-1MP_P1.25mm_Horizontal", mpn="SM11B-GHS-TB(LF)(SN)",
    lcsc="C595172", mfr="JST",
    note="Harness: 1 OBD16 +12V, 2 OBD4 chassis GND, 3 OBD5 signal GND, 4/5 CH1 H/L (OBD 6/14 or DLC1 1/2, chosen in the harness), "
         "6/7 CH2 Thermal DLC1 3/4, 8/9 CH3 Body DLC1 9/10, 10/11 CH4 Inverter DLC1 17/18. Mating: GHR-11V-S + SSHL-002T-P0.2 crimps, 26-28 AWG. "
         "1 A per contact. KiCad pads checked against the EasyEDA footprint for C595172 (within 0.3 mm)")
add("R8", (50.8, yA), {"1": "OBD16", "2": "OBD16_B"},
    **res("0R", fp=R0603, mpn="0603WAF0000T5E", lcsc="C21189"),
    note="Whole-board sleep-current link at the OBD pin-16 side (ahead of F1, D1, Q1/D2 leakage): remove and put a uA meter between TP1 and TP2")
add("F1", (76.2, yA), {"1": "OBD16_B", "2": "VIN_F"}, lib="Device:Fuse", value="PTC 0.5A hold 48V",
    fp="Fuse:Fuse_1206_3216Metric", mpn="1206L050/48NR", lcsc="C42369219", mfr="LUTE",
    note="Resettable PTC, 48 V max (above the 45 V TVS clamp), so an ISO 7637 pulse-1 event cannot blow it open. Bench-confirm")
add("D1", (88.9, yA), {"1": "VIN_F", "2": "GND"}, lib="Device:D_TVS", value="SMCJ28CA",
    fp="Diode_SMD:D_SMC", mpn="SMCJ28CA", lcsc="C19077606", mfr="R+O",
    note="1.5 kW bidirectional TVS (Preferred Extended, no fee on Economic). Replaces SMAJ28CA (Ipp 8.8 A was below a pulse-1 estimate of ~10 A)")
add("Q1", (111.76, yA), {"1": "Q1_G", "2": "VBAT_RP", "3": "VIN_F"}, lib="Transistor_FET:AO3401A",
    value="HL2309 60V P-FET", fp=SOT23, mpn="HL2309", lcsc="C28646263", mfr="R+O",
    note="Reverse-polarity P-FET (Preferred Extended), body diode input->load. AO3401A symbol used for SOT-23 G/S/D pinout only. Keep 60 V: TVS can clamp to -45 V")
add("D2", (132.08, yA), {"1": "VBAT_RP", "2": "Q1_G"}, lib="Device:D_Zener", value="BZT52B15",
    fp="Diode_SMD:D_SOD-123", mpn="BZT52B15", lcsc="C22395570", mfr="R+O")
add("R3", (149.86, yA), {"1": "Q1_G", "2": "GND"}, **res("1M"))
# Input pi filter (CISPR 25 conducted): C32 harness side, FB2, C1/C2 buck side. C31 DNP damping cap.
add("C32", (162.56, yA), {"1": "VBAT_RP", "2": "GND"}, **cap("10uF/50V"), note="Pi filter, harness side")
add("FB2", (175.26, yA), {"1": "VBAT_RP", "2": "VBAT_P"}, lib="Device:FerriteBead", value="100R@100MHz 0.8A",
    fp="Inductor_SMD:L_0805_2012Metric", mpn="GZ2012D101TF", lcsc="C1015", mfr="Sunlord",
    note="Pi filter bead (same line item as FB1)")
add("C31", (177.8, 81.28), {"1": "VBAT_P", "2": "GND"}, dnp=True, lib="Device:C_Polarized", value="47uF 50V (DNP)",
    fp="Capacitor_SMD:CP_Elec_6.3x7.7", mpn="RVT1H470M0607", lcsc="C72523", mfr="ROQANG",
    note="Damping electrolytic for the all-ceramic input; fit if hot-plug ringing shows on the prototype")

# ---- Block B: 5V0 buck ----------------------------------------------------------------
add("U1", (223.52, 58.42), {"4": "VBAT_P", "3": "VBAT_P", "1": "GND", "7": "BUCK_VCC",
                             "5": "BUCK_SW", "6": "BUCK_BOOT", "8": "5V0", "2": None, "9": "GND"},
    lib=f"{PROJECT}:LMR36506R5RPER", value="LMR36506R5RPER",
    fp=f"{PROJECT}:TI_RPE_VQFN-HR-9_2x2mm_P0.5mm", mpn="LMR36506R5RPER", lcsc="C2866484",
    mfr="Texas Instruments", note="RT tied to GND = 2.2 MHz (TI table 8-1), above the AM band. EN tied to VIN. PGOOD unused. R5 = PFM at light load")
yB = 101.6
add("C1", (190.5, yB), {"1": "VBAT_P", "2": "GND"}, **cap("10uF/50V"))
add("C2", (200.66, yB), {"1": "VBAT_P", "2": "GND"}, **cap("100nF/50V"))
add("C3", (210.82, yB), {"1": "BUCK_VCC", "2": "GND"}, **cap("1uF"))
add("C4", (220.98, yB), {"1": "BUCK_BOOT", "2": "BUCK_SW"}, **cap("100nF"))
add("L1", (233.68, yB), {"1": "BUCK_SW", "2": "5V0"}, lib="Device:L", value="10uH",
    fp="Inductor_SMD:L_Changjiang_FNR4030S", mpn="YNR4030-100M", lcsc="C340393", mfr="YJYCOIN",
    note="TI eq. 7 at 2.2 MHz, VIN 24 V, K 0.3, 0.6 A -> 10.0 uH. Rated 1.5 A / Isat 1.95 A > ISC max 1.11 A. 37k in stock. "
         "Land pattern checked: KiCad FNR4030S pads 1.1 x 3.7 mm at 3.0 mm centres = YJYCOIN YNR4030 E 3.70 / F 1.10 / G 1.90")
# DNP RC snubber on the switch node (Basic parts)
add("R22", (266.7, yB), {"1": "BUCK_SW", "2": "SNUB"}, dnp=True,
    **res("10R", fp=R0603, mpn="0603WAF100JT5E", lcsc="C22859"), note="DNP SW-node snubber, fit only if EMI scan needs it")
add("C33", (276.86, yB), {"1": "SNUB", "2": "GND"}, dnp=True,
    **cap("1nF", mpn="0402B102K500NT", lcsc="C1523", fp=C0402, mfr="FH"), note="DNP SW-node snubber")
add("C5", (246.38, yB), {"1": "5V0", "2": "GND"}, **cap("22uF"))
add("C6", (256.54, yB), {"1": "5V0", "2": "GND"}, **cap("22uF"))

# ---- Block C: 3V3 LDO (VDD_GPIO) -------------------------------------------------------
add("U2", (304.8, 58.42), {"3": "5V0", "2": "3V3", "1": "GND"}, lib="Regulator_Linear:XC6206PxxxMR",
    value="XC6206P332MR-G", fp=SOT23_3, mpn="XC6206P332MR-G", lcsc="C5446", mfr="Torex")
add("C7", (294.64, yB), {"1": "5V0", "2": "GND"}, **cap("1uF"))
add("C8", (314.96, yB), {"1": "3V3", "2": "GND"}, **cap("1uF"))

# ---- Block D: switched 12V divider -----------------------------------------------------
add("Q2", (373.38, 58.42), {"2": "VBAT_P", "1": "MEAS_GATE", "3": "DIV_TOP"}, lib="Transistor_FET:BSS84",
    value="BSS84", fp=SOT23, mpn="BSS84", lcsc="C7420340", mfr="R+O")
add("Q3", (414.02, 58.42), {"3": "MEAS_PULL", "1": "MEAS_EN", "2": "GND"}, lib="Transistor_FET:2N7002",
    value="2N7002", fp=SOT23, mpn="2N7002", lcsc="C8545", mfr="JSCJ")
add("R4", (360.68, yB), {"1": "VBAT_P", "2": "MEAS_GATE"}, **res("100k"))
add("R5", (373.38, yB), {"1": "MEAS_GATE", "2": "MEAS_PULL"}, **res("150k"))
add("R9", (386.08, yB), {"1": "MEAS_EN", "2": "GND"}, **res("100k"), note="Keeps divider off during reset")
add("R1", (398.78, yB), {"1": "DIV_TOP", "2": "VBAT_SENSE"},
    **res("160k 0.1%", fp=R0603, mpn="PTFR0603B160KP9", lcsc="C351679", mfr="RESI"),
    note="0.1% 25ppm thin film. Alt ERA-3AEB164V C473259")
add("R2", (411.48, yB), {"1": "VBAT_SENSE", "2": "GND"},
    **res("20k 0.1%", fp=R0402, mpn="PTFR0402B20K0P9", lcsc="C2692703", mfr="RESI"),
    note="0.1% 25ppm thin film, same series as R1 for tempco tracking")
add("C9", (424.18, yB), {"1": "VBAT_SENSE", "2": "GND"}, **cap("100nF"),
    note="tau = (R1||R2) x C9 = 1.8 ms: firmware waits >= 20 ms after MEAS_EN before sampling")
add("D5", (436.88, yB), {"1": "3V3", "2": "VBAT_SENSE"}, dnp=True, lib="Device:D", value="1N4148WS (DNP)",
    fp="Diode_SMD:D_SOD-323", mpn="1N4148WS", lcsc="C2128", mfr="JSCJ",
    note="DNP AIN6 (U3 pin 80) clamp to 3V3 for >30 V events. Fit only if needed: hot leakage adds error and sleep current. Firmware skips measuring above ~28 V")

# ---- Block E: nRF9151 SiP and its support parts ---------------------------------------
nrf_pins = {
    "14": "VDD_SIP", "65": "3V3", "10": "NRF_EN", "24": "DEC0", "1": "GND",
    "3": "SWDCLK", "4": "SWDIO", "9": "NRESET",
    "16": "SIM_RST", "17": "SIM_IO", "18": "SIM_CLK", "19": "SIM_VCC",
    "35": "ANT_RF",              # 42 (GNSS RF in) left unconnected: owner decision, no GNSS
    # GPIO map rev B (2026-11-17, owner: "Reassign pins"): every signal leaves U3 on the side that
    # faces where it goes; the CAN lines sit on the left side in channel order. Pin functions per
    # the nRF9151 Product Specification, "Pin assignments", Table 1 "LGA pin assignments".
    # SPIM/TWIM/UARTE can use any GPIO (PSEL). U3 sits rotated 90 deg: pins 61-80 face the CAN
    # channels (left), 42-59 face the power/ADC/LED corner (top), 1-19 face the SIM holder (bottom).
    # left side, top to bottom
    "61": "CAN_SCK",             # P0.04  shared SPI (4 CAN controllers + flash)
    "62": "CAN_MOSI",            # P0.05
    "63": "FLASH_CS",            # P0.06  (goes up-left to R26; CH1 CS below it, then MISO)
    "64": "CAN1_CS",             # P0.07
    "67": "CAN_MISO",            # P0.08  between CH1 CS and INT, as at the controllers (CS, SDO, INT)
    "68": "CAN1_INT",            # P0.09
    "70": "CAN2_CS",             # P0.11
    "72": "CAN2_INT",            # P0.12
    "74": "CAN3_CS",             # P0.14
    "75": "CAN3_INT",            # P0.15
    "78": "CAN4_CS",             # P0.17
    "79": "CAN4_INT",            # P0.18  (CH4 has no SCTL: S tied to VIO, cannot transmit)
    # SCTL rev C (2026-11-18): CAN1-3_SCTL moved from P0.10/P0.13/P0.16 (pins 69/73/77) to each
    # channel's own MCP2518FD INT0/GPIO0/XSTBY pin 9, so pins 69/73/77 are now unused (no-connect).
    "80": "VBAT_SENSE",          # P0.19 = AIN6, next to the divider below the left side
    # top side, left to right
    "59": "CAN_PWR_EN",          # P0.03
    "58": "MEAS_EN",             # P0.02
    "57": "I2C_SCL",             # P0.01
    "56": "I2C_SDA",             # P0.00
    "50": "LED_N",               # P0.31
    # bottom side
    "12": "SIM_DET",             # P0.25 (TRACEDATA3 unused; card detect, pull-up only while checking)
    # free: P0.10 (pin 69), P0.13 (AIN0, pin 73), P0.16 (pin 77), P0.20 (AIN7, pin 2),
    # P0.21-P0.24 (pins 5, 6, 8, 11), P0.26-P0.30 (pins 44, 45, 47-49)
}
add("U3", (304.8, 236.22), nrf_pins, lib="MCU_Nordic:nRF9151-LAxx", value="nRF9151-LACA-R7",
    fp="Package_LGA:Nordic_nRF9151-LAxx_LGA-80-33EP_12.1x11.1mm_P0.5mm", mpn="NRF9151-LACA-R7",
    lcsc="", mfr="Nordic Semiconductor",
    note="Not at LCSC: JLC Global Sourcing quote or consigned (DigiKey). LGA-80: needs X-ray",
    nc_default=True)
yE = 170.18
add("FB1", (38.1, yE), {"1": "5V0", "2": "VDD_SIP"}, lib="Device:FerriteBead", value="100R@100MHz 0.8A",
    fp="Inductor_SMD:L_0805_2012Metric", mpn="GZ2012D101TF", lcsc="C1015", mfr="Sunlord",
    note="Bring-up option: swap for 0R 0805 (0805W8F0000T5E C17477, Basic) and compare VDD_SIP ripple during an LTE TX burst")
add("C10", (50.8, yE), {"1": "5V0", "2": "GND"}, **cap("1uF"))
add("C11", (60.96, yE), {"1": "5V0", "2": "GND"}, **cap("1uF"))
add("C12", (71.12, yE), {"1": "VDD_SIP", "2": "GND"}, **cap("22uF"),
    note="C12+C34: 2x 22 uF/25 V 0805 replace 47 uF/10 V 1206 (more effective uF at 5 V DC bias; Nordic asks 47 uF + 10 uF nominal)")
add("C34", (60.96, 195.58), {"1": "VDD_SIP", "2": "GND"}, **cap("22uF"))
add("C13", (81.28, yE), {"1": "VDD_SIP", "2": "GND"}, **cap("10uF"))
add("R10", (93.98, yE), {"1": "VDD_SIP", "2": "NRF_EN"}, **res("10k"),
    note="ENABLE tied to VDD through a series resistor (Nordic). Value UNVERIFIED")
add("C14", (104.14, yE), {"1": "NRF_EN", "2": "GND"}, **cap("100nF"))
add("C15", (114.3, yE), {"1": "DEC0", "2": "GND"}, **cap("4.7uF"),
    note="DEC0 must be 4.7 uF (Nordic DevZone). 0603 Basic C19666 (C23733 0402 had 0 stock)")
add("C16", (124.46, yE), {"1": "3V3", "2": "GND"}, **cap("100nF"))
add("C17", (134.62, yE), {"1": "3V3", "2": "GND"}, **cap("1uF"))

# SIM
add("J3", (63.5, 223.52), {"C1": "SIM_VCC", "C2": "SIM_RST", "C3": "SIM_CLK", "C5": "GND", "C6": None,
                            "C7": "SIM_IO", "CD": "SIM_DET", "SH": "GND"},
    lib=f"{PROJECT}:NanoSIM_CD", value="Nano-SIM push-push",
    fp=f"{PROJECT}:NanoSIM_BXCONN_SIM304-TZ7P", mpn="SIM304-TZ7P", lcsc="C36936580",
    mfr="BXCONN", note="Push-push nano-SIM with card detect (~$0.16, 2.3k stock). Footprint from the BXCONN recommended layout + "
                       "EasyEDA C36936580 pads; keep copper/vias out of the marked area. Second source XKNANO-113 C381071 "
                       "(different footprint). Later: MFF2 chip SIM if 1NCE offers one")
add("U8", (119.38, 223.52), {"1": "SIM_IO", "2": "GND", "3": "SIM_CLK", "4": "SIM_RST", "5": "SIM_VCC", "6": None},
    dnp=True, lib="Power_Protection:SRV05-4", value="SRV05-4 (DNP)", fp="Package_TO_SOT_SMD:SOT-23-6",
    mpn="SRV05-4.TCT", lcsc="C2687126", mfr="UMW",
    note="DNP low-capacitance ESD array on SIM lines; fit if ESD testing needs it")
add("C18", (96.52, 223.52), {"1": "SIM_VCC", "2": "GND"}, **cap("100nF"))

# LTE antenna path (pi match, DNP shunts). No GNSS (owner decision 2026-11-16): no GNSS connector
yANT = 266.7
add("C19", (38.1, yANT), {"1": "ANT_RF", "2": "GND"}, dnp=True, **DNP_MATCH)
add("R11", (50.8, yANT), {"1": "ANT_RF", "2": "ANT_UFL"}, **res("0R"), note="Series element of pi match")
add("C20", (63.5, yANT), {"1": "ANT_UFL", "2": "GND"}, dnp=True, **DNP_MATCH)
add("J1", (88.9, yANT), {"1": "ANT_UFL", "2": "GND"}, lib="Connector:Conn_Coaxial", value="U.FL LTE",
    fp="Connector_Coaxial:U.FL_Hirose_U.FL-R-SMT-1_Vertical", mpn="U.FL-R-SMT-1(80)", lcsc="C88374",
    mfr="Hirose", note="Antenna must be within the nRF9151 FCC grant (2ANPO00NRF9151)")

# SWD (Tag-Connect pads, no part fitted)
add("J4", (63.5, 312.42), {"1": "3V3", "2": "SWDIO", "3": "NRESET", "4": "SWDCLK", "5": "GND", "6": None},
    lib="Connector:Conn_ARM_SWD_TagConnect_TC2030", value="SWD TC2030-NL",
    fp="Connector:Tag-Connect_TC2030-IDC-NL_2x03_P1.27mm_Vertical",
    mpn=f"{NA} (pads only; TC2030-IDC-NL cable)", lcsc="", mfr="Tag-Connect", note="PCB pads only, no part")

add("R19", (93.98, 312.42), {"1": "3V3", "2": "NRESET"}, **res("10k"),
    note="External reset pull-up (nRF also has an internal one); draws 0 uA while reset is high")

# Debug LED (DNP: never fitted in the sleep build; off = 0 uA anyway)
add("R12", (106.68, 312.42), {"1": "3V3", "2": "LED_A"}, dnp=True, **res("1k"))
add("D4", (124.46, 312.42), {"2": "LED_A", "1": "LED_N"}, dnp=True, lib="Device:LED", value="LED green",
    fp="LED_SMD:LED_0603_1608Metric", mpn="19-217/GHC-YR1S2/3T", lcsc="C72043", mfr="Everlight",
    note="Debug only, GPIO sinks current")

# Optional precision ADC (DNP)
add("U4", (467.36, 187.96), {"1": "VBAT_SENSE", "6": "GND", "3": "I2C_SCL", "4": "I2C_SDA",
                              "5": "3V3", "2": "GND"}, dnp=True,
    lib="Analog_ADC:ADS1110", value="ADS1110A0IDBVR", fp="Package_TO_SOT_SMD:SOT-23-6",
    mpn="ADS1110A0IDBVR", lcsc="C16598", mfr="Texas Instruments",
    note="Fit only if calibrated SAADC misses +-20 mV. Power-on default is continuous conversion (~240 uA): firmware must write single-shot at boot and after every brownout")
yU4 = 218.44
add("C21", (444.5, yU4), {"1": "3V3", "2": "GND"}, dnp=True, **cap("100nF"))
add("R13", (457.2, yU4), {"1": "3V3", "2": "I2C_SDA"}, dnp=True, **res("4.7k"))
add("R14", (469.9, yU4), {"1": "3V3", "2": "I2C_SCL"}, dnp=True, **res("4.7k"))

# ---- Block F: CAN section, 4 CAN FD channels (depopulatable, listen-only by default) ----
# Power: Q4 switches 5V0 -> 5V_CAN (transceivers); U7 makes 3V3_CAN (controllers, flash,
# transceiver VIO). Nothing in the CAN domain is powered while the car sleeps.
yF = 292.1
add("Q4", (388.62, yF), {"2": "5V0", "1": "CAN_PWR_GATE", "3": "5V_CAN"}, lib="Transistor_FET:AO3401A",
    value="AO3401A", fp=SOT23, mpn="AO3401A", lcsc="C15127", mfr="AOS",
    note="CAN domain switch. 5V_CAN load: listen-only 64 mA typ / 97 mA max; +70 mA per TX channel held dominant; absolute worst 0.31 A (3 TX channels dominant). "
         "Rds(on) ~70 mOhm at Vgs -3.4 V (judgement from the AO3401A curves): 22 mV / 7 mW at 0.31 A. Rated 4 A")
add("Q5", (429.26, yF), {"3": "CAN_PWR_PULL", "1": "CAN_PWR_EN", "2": "GND"}, lib="Transistor_FET:2N7002",
    value="2N7002", fp=SOT23, mpn="2N7002", lcsc="C8545", mfr="JSCJ")
add("U7", (497.84, yF), {"2": "5V_CAN", "3": "3V3_CAN", "1": "GND"}, lib="Regulator_Linear:HT75xx-1-SOT89",
    value="ME6211A33PG-N", fp="Package_TO_SOT_SMD:SOT-89-3", mpn="ME6211A33PG-N", lcsc="C236673", mfr="MICRONE",
    note="3V3_CAN LDO, 300 mA, SOT-89 (P pinout: 1 VSS, 2 VIN, 3 VOUT, Microne datasheet), ceramic-stable. Load: 4x MCP2518FD "
         "15 mA typ / 20 mA max + flash <= 5 mA + VIO -> ~61 mA typ, ~87 mA max; 0.15 W max in SOT-89. Replaces XC6206 (SOT-23, 200 mA)")
yF2 = 320.04
add("R15", (378.46, yF2), {"1": "5V0", "2": "CAN_PWR_GATE"}, **res("100k"))
add("R16", (391.16, yF2), {"1": "CAN_PWR_EN", "2": "GND"}, **res("100k"),
    note="CAN domain off by default: power only when the car is awake, or on an explicit owner remote command (firmware)")
add("C22", (403.86, yF2), {"1": "5V_CAN", "2": "GND"}, **cap("1uF"),
    note="Switched rails hold ~8 uF in all (5V_CAN 2.4 uF, 3V3_CAN 5.6 uF); Q4 slew ~1 ms -> ~40 mA inrush")
add("R20", (454.66, yF2), {"1": "CAN_PWR_PULL", "2": "CAN_PWR_GATE"}, **res("47k"),
    note="Q4 gate slew: with C30, Q4 turns on over ~1 ms. Vgs on = -5 V x 100k/147k = -3.4 V")
add("C30", (464.82, yF2), {"1": "5V0", "2": "CAN_PWR_GATE"}, **cap("10nF"), note="Q4 gate-source slew cap")
add("C25", (424.18, yF2), {"1": "3V3_CAN", "2": "GND"}, **cap("4.7uF"), note="U7 output")
add("C36", (414.02, yF2), {"1": "5V_CAN", "2": "GND"}, **cap("1uF"), note="U7 input")

# Shared SPI series resistors (limit back-powering of the unpowered domain from nRF outputs).
# 330R on SCK/MOSI keeps edges fast enough for 8 MHz with 5 loads (330R x ~40 pF = 13 ns).
add("R23", (436.88, yF2), {"1": "CAN_SCK", "2": "CAN_SCK_C"}, **res("330R", mpn="0402WGF3300TCE", lcsc="C25104"),
    note="Injection limit into the unpowered CAN domain; 330R not 1k because 5 SPI loads share SCK")
add("R24", (449.58, 340.36), {"1": "CAN_MOSI", "2": "CAN_MOSI_C"}, **res("330R", mpn="0402WGF3300TCE", lcsc="C25104"),
    note="Injection limit into the unpowered CAN domain")

# Discovery-log SPI NOR flash on the switched 3V3_CAN rail (0 uA while the car sleeps)
add("U15", (406.4, 365.76), {"1": "FLASH_CS_C", "2": "CAN_MISO", "3": "FLASH_WPHOLD", "4": "GND", "5": "CAN_MOSI_C",
                              "6": "CAN_SCK_C", "7": "FLASH_WPHOLD", "8": "3V3_CAN"},
    lib="Memory_Flash:AT25SF081-SSHD-X", value="P25Q64SH-SSH-IT 64Mbit", fp="Package_SO:SOIC-8_3.9x4.9mm_P1.27mm",
    mpn="P25Q64SH-SSH-IT", lcsc="C5263845", mfr="PUYA",
    note="8 MB raw-frame log for signal discovery on the owner's car. AT25SF081 symbol: same standard SPI-NOR SOIC-8 pinout "
         "(Puya datasheet: 1 CS#, 2 SO, 3 WP#, 4 VSS, 5 SI, 6 SCLK, 7 HOLD#, 8 VCC). WP#/HOLD# pulled high by R28 (single-SPI use). "
         "16 MB parts were >= $0.87 @100 (PY25Q128HA-SSH-IR C49242385, same footprint)")
add("C35", (436.88, 393.7), {"1": "3V3_CAN", "2": "GND"}, **cap("100nF"), note="3V3_CAN at the In2 GND/3V3_CAN boundary (R26-R28 group)")
add("C37", (424.18, 393.7), {"1": "3V3_CAN", "2": "GND"}, **cap("100nF"),
    note="U15 VCC local decoupling, within 1.6 mm of pin 8 (review 2026-11-18)")
add("R26", (449.58, 393.7), {"1": "FLASH_CS", "2": "FLASH_CS_C"}, **res("1k"), note="Injection limit")
add("R27", (462.28, 393.7), {"1": "3V3_CAN", "2": "FLASH_CS_C"}, **res("10k"), note="CS idle high at power-up")
add("R28", (474.98, 393.7), {"1": "3V3_CAN", "2": "FLASH_WPHOLD"}, **res("10k"), note="Flash WP# and HOLD# high")


def can_channel(n, x0, y0, tx_capable):
    """One CAN FD channel: MCP2518FD + CA-IF1051VS, crystal, ESD, DNP CMC + 0R bypass, test pads.

    Refs use the channel number as the hundreds digit (U101 = CH1 controller).
    tx_capable=False (CH4): no TX link footprint, transceiver TXD and S tied to 3V3_CAN.
    """
    N = f"CAN{n}"
    # Pin 9 INT0/GPIO0/XSTBY drives the transceiver S pin through Rn08 (CH1-CH3 only). MCP2518FD
    # DS20006027A Register 3-2 IOCON POR values: PM0 = 1 (GPIO), TRIS0 = 1 (input), XSTBYEN = 0,
    # so after power-on, reset or brown-out the pin floats and Rn07 holds S high (silent).
    mcp = {"1": f"{N}_TXCAN" if tx_capable else None, "2": f"{N}_RXD", "3": None, "4": f"{N}_INT",
           "5": f"{N}_OSC2", "6": f"{N}_OSC1", "7": "GND", "8": None,
           "9": f"{N}_SCTL" if tx_capable else None, "10": "CAN_SCK_C",
           "11": "CAN_MOSI_C", "12": f"{N}_SDO", "13": f"{N}_CS_C", "14": "3V3_CAN"}
    add(f"U{n}01", (x0 + 45.72, y0 + 25.4), mcp, lib="Interface_CAN_LIN:MCP2517FD-xSL", value="MCP2518FDT-H/SL",
        fp="Package_SO:SOIC-14_3.9x8.7mm_P1.27mm", mpn="MCP2518FDT-H/SL", lcsc="C626759", mfr="Microchip",
        note="MCP2517FD-xSL symbol (same SOIC-14 pinout). Listen Only, SERR2LOM=1. CLKO unused: set IOCON.SOF at once"
             + (". Pin 9 GPIO0 = CANn_SCTL: keep IOCON PM0=1, XSTBYEN=0; TRIS0=0 with LAT0=0 only for one TX command"
                if tx_capable else ". CH4: TXCAN and GPIO0 left open, no TX link footprint"))
    xc = {"1": f"{N}_TXD" if tx_capable else "3V3_CAN", "2": "GND", "3": "5V_CAN", "4": f"{N}_RXD", "5": "3V3_CAN",
          "6": f"{N}_L", "7": f"{N}_H", "8": f"{N}_S" if tx_capable else "3V3_CAN"}
    add(f"U{n}02", (x0 + 127.0, y0 + 25.4), xc, lib="Interface_CAN_LIN:TJA1051T-3", value="CA-IF1051VS",
        fp="Package_SO:SOIC-8_3.9x4.9mm_P1.27mm", mpn="CA-IF1051VS", lcsc="C5121952", mfr="Chipanalog",
        note="TJA1051T/3 pin-compatible (1 TXD 2 GND 3 VCC 4 RXD 5 VIO 6 CANL 7 CANH 8 S). S high = transmitter off (silent). "
             "Drop-in alternate TJA1051T/3/1J C38695"
             + ("" if tx_capable else ". CH4: TXD and S tied to VIO -> cannot transmit"))
    yr = y0 + 66.04
    xs = [x0 + 7.62 + 12.7 * i for i in range(14)]
    add(f"Y{n}01", (xs[0], yr), {"1": f"{N}_OSC1", "3": f"{N}_OSC2", "2": "GND", "4": "GND"},
        lib="Device:Crystal_GND24", value="40MHz 8pF", fp="Crystal:Crystal_SMD_3225-4Pin_3.2x2.5mm",
        mpn="K3A400000810", lcsc="C18209102", mfr="KYX", note="One crystal per controller (CLKO/1 duty is not specified to meet OSC1's 45-55 %)")
    add(f"C{n}01", (xs[1], yr), {"1": f"{N}_OSC1", "2": "GND"}, **cap("10pF"))
    add(f"C{n}02", (xs[2], yr), {"1": f"{N}_OSC2", "2": "GND"}, **cap("10pF"))
    add(f"C{n}03", (xs[3], yr), {"1": "3V3_CAN", "2": "GND"}, **cap("100nF"), note="MCP2518FD VDD")
    add(f"C{n}04", (xs[4], yr), {"1": "5V_CAN", "2": "GND"}, **cap("100nF"), note="Transceiver VCC")
    add(f"C{n}05", (xs[5], yr), {"1": "3V3_CAN", "2": "GND"}, **cap("100nF"), note="Transceiver VIO")
    add(f"R{n}03", (xs[6], yr), {"1": f"{N}_CS", "2": f"{N}_CS_C"}, **res("1k"), note="Injection limit")
    add(f"R{n}04", (xs[7], yr), {"1": "3V3_CAN", "2": f"{N}_CS_C"}, **res("10k"),
        note="CS idle high at power-up so no SDO drives the shared MISO")
    add(f"R{n}09", (xs[12], yr), {"1": f"{N}_SDO", "2": "CAN_MISO"}, **res("33R", mpn="0402WGF330JTCE", lcsc="C25105"),
        note="SDO series resistor on the shared MISO: limits contention if two CS are ever low together")
    if tx_capable:
        # No LCSC/MPN on purpose: a BOM/CPL exporter that ignores DNP must still find nothing JLC can
        # place here (review 2026-11-18). The part for a TX build is named in the note only.
        add(f"R{n}05", (xs[8], yr), {"1": f"{N}_TXCAN", "2": f"{N}_TXD"}, dnp=True,
            **dict(res("0R"), mpn="", lcsc="", mfr=""),
            note="HARDWARE TX GUARD: NOT FITTED, no part number on purpose. Fit only for a UDS (CH1) or "
                 "remote-command (CH2/CH3) build: 0R 0402 (UNI-ROYAL 0402WGF0000TCE, LCSC C17168)")
        add(f"R{n}06", (xs[9], yr), {"1": "3V3_CAN", "2": f"{N}_TXD"}, **res("10k"), note="TXD recessive while R%d05 is open" % n)
        add(f"R{n}07", (xs[10], yr), {"1": "3V3_CAN", "2": f"{N}_S"}, **res("10k"), note="Silent by default")
        add(f"R{n}08", (xs[11], yr), {"1": f"{N}_SCTL", "2": f"{N}_S"}, **res("1k"),
            note="U%d01 GPIO0 (pin 9) drives S low only to transmit (with R%d05 fitted); GPIO0 input (POR default) = silent" % (n, n))
    yb = y0 + 101.6
    add(f"D{n}01", (x0 + 10.16, yb), {"1": f"{N}_HC", "2": f"{N}_LC", "3": "GND"}, lib="Power_Protection:NUP2105L",
        value="PESD1CAN", fp=SOT23, mpn="PESD1CAN", lcsc="C2977575", mfr="KUU",
        note="At J5. NUP2105L symbol, same SOT-23 pinout")
    add(f"L{n}01", (x0 + 40.64, yb), {"1": f"{N}_HC", "4": f"{N}_H", "2": f"{N}_LC", "3": f"{N}_L"}, dnp=True,
        lib="Filter:Choke_CommonMode_FerriteCore_1423", value="51uH CMC (DNP)", fp=f"{PROJECT}:L_CommonMode_TDK_ACT45B",
        mpn="ACT45B-510-2P-TL003", lcsc="C76584", mfr="TDK",
        note="DNP common-mode choke; fit (and remove R%d01/R%d02) only if EMC needs it" % (n, n))
    add(f"R{n}01", (x0 + 66.04, yb), {"1": f"{N}_HC", "2": f"{N}_H"}, **res("0R"), note="CMC bypass, CAN-H")
    add(f"R{n}02", (x0 + 78.74, yb), {"1": f"{N}_LC", "2": f"{N}_L"}, **res("0R"), note="CMC bypass, CAN-L")
    add(f"TP{n}01", (x0 + 93.98, yb), **tp(f"{N}_HC"))
    add(f"TP{n}02", (x0 + 106.68, yb), **tp(f"{N}_LC"))


CH_X = [25.4, 233.68, 441.96, 650.24]
CH_Y = 436.88
can_channel(1, CH_X[0], CH_Y, True)
can_channel(2, CH_X[1], CH_Y, True)
can_channel(3, CH_X[2], CH_Y, True)
can_channel(4, CH_X[3], CH_Y, False)

# ---- Test points ------------------------------------------------------------------------
tps = ["OBD16", "OBD16_B", "VBAT_P", "5V0", "3V3", "VBAT_SENSE", "GND", "5V_CAN", "3V3_CAN"]
for i, n in enumerate(tps):
    add(f"TP{i+1}", (467.36 + 11.43 * (i % 9), 134.62), **tp(n))

# ---- PWR_FLAGs (nets driven only through passive parts) ---------------------------------
FLAGS = ["GND", "VBAT_P", "5V0", "VDD_SIP", "5V_CAN"]

TEXTS = [
    ((25.4, 30.48), "A. Harness input J5 (JST GH 11P): OBD 16/4/5 + 4 CAN pairs. R8 sleep link, PTC fuse, SMCJ28CA TVS, reverse-polarity P-FET, pi filter C32/FB2/C1", 2.0),
    ((25.4, 35.56), "R8 = 0R whole-board sleep-current link at pin 16: remove it and meter TP1 -> TP2 (includes F1, D1, Q1/D2 leakage)", 1.5),
    ((25.4, 39.37), "J5: 1 OBD16, 2 OBD4, 3 OBD5, 4/5 CH1 (OBD 6/14 or DLC1 1/2, chosen in the harness), 6/7 CH2 DLC1 3/4, 8/9 CH3 DLC1 9/10, 10/11 CH4 DLC1 17/18", 1.5),
    ((185.42, 30.48), "B. LMR36506R5 fixed 5.0 V buck, 2.2 MHz (RT=GND, above AM band), 10 uH (TI eq. 7)", 2.0),
    ((284.48, 30.48), "C. 3V3 LDO for VDD_GPIO", 2.0),
    ((345.44, 30.48), "D. Switched 12V divider: MEAS_EN high -> Q3 on -> Q2 on. Off = 0 uA", 2.0),
    ((345.44, 35.56), "160k/20k (ratio 0.111): 12.6 V -> 1.40 V on AIN6 (U3 pin 80, P0.19). Wait >= 20 ms after MEAS_EN (tau 1.8 ms). Never sample during LTE TX; skip if last reading > 28 V", 1.5),
    ((25.4, 152.4), "E. nRF9151 SiP: LTE-M modem + app MCU. VDD from 5V0 via FB1, VDD_GPIO = 3V3", 2.0),
    ((25.4, 157.48), "Unused GPIO / RESERVED / MAGPIO / COEX / VIO / AUX = no connect", 1.5),
    ((431.8, 165.1), "Optional precision ADC (all DNP). If fitted: write single-shot mode at boot and after brownout", 2.0),
    ((431.8, 116.84), "Test pads", 2.0),
    ((365.76, 266.7), "F. CAN power + shared SPI + discovery-log flash. CAN domain unpowered while the car sleeps; powered only when pin 16 shows the car awake", 2.0),
    ((365.76, 271.78), "or on an explicit owner remote command (deliberate firmware action, never automatic).", 1.5),
    ((365.76, 276.86), "Power-down: deinit SPI, set SCK/MOSI/MISO, all CS and INT pins input-disconnected, THEN CAN_PWR_EN low. Power-up: SPI only after 3V3_CAN is up.", 1.5),
    ((25.4, 421.64), "G. CAN FD channels (MCP2518FD + CA-IF1051VS each). ALL CHANNELS LISTEN-ONLY BY DEFAULT. No 120R termination anywhere.", 2.0),
    ((25.4, 426.72), "CH1 EV/OBD, CH2 Thermal, CH3 Body: TX link Rn05 NOT FITTED, TXD pulled up, S pulled high (silent), MCP2518FD GPIO0 (CANn_SCTL, input at reset) drives S low only in a TX build. "
                     "CH4 Inverter: NO TX link footprint, TXCAN open, TXD and S tied to VIO (hardware cannot transmit).", 1.5),
    ((25.4, 431.8), "Per channel: PESD1CAN + test pads at J5, DNP ACT45B choke with 0R bypass (Rn01/Rn02), one 40 MHz crystal per controller.", 1.5),
    ((CH_X[0], CH_Y), "CH1  EV bus (DLC1 1/2) or OBD 6/14 - TX-capable via DNP R105 (UDS later)", 1.8),
    ((CH_X[1], CH_Y), "CH2  Thermal (DLC1 3/4) - TX-capable via DNP R205 (remote commands later)", 1.8),
    ((CH_X[2], CH_Y), "CH3  Body (DLC1 9/10) - TX-capable via DNP R305 (remote commands later)", 1.8),
    ((CH_X[3], CH_Y), "CH4  Inverter (DLC1 17/18) - RECEIVE ONLY IN HARDWARE", 1.8),
    ((25.4, 584.2), "Ocean Live device v0.2 - generated by tools/gen_schematic.py from design-v0.1.md. Do not hand-edit; change the generator and re-run.", 1.5),
]

# --------------------------------------------------------------------------------------
# Generator
# --------------------------------------------------------------------------------------

def snap(v):
    return round(round(v / GRID) * GRID, 4)


def main():
    cache = ksa.get_symbol_cache()
    cache.add_library_path(str(LIBSYM))

    sch = ksa.create_schematic(PROJECT)
    sch.set_paper_size("A1")
    sch.set_title_block(title="Ocean Live device v0.2 (12V tracker, LTE-M, 4x CAN FD listen-only)",
                        date="2026-11-16", rev="0.2", company="Ocean Live") if _accepts_tb(sch) else None

    points = {}      # (x,y) -> list of (owner, net)   connection points
    segments = []    # (p0, p1, owner)
    dnp_refs = set()
    bom = []

    def claim(pt, owner, net):
        points.setdefault(pt, []).append((owner, net))

    flag_parts = []
    for i, net in enumerate(FLAGS):
        flag_parts.append(dict(ref=f"#FLG0{i+1}", at=(25.4 + 12.7 * i, 129.54), pins={"1": net},
                               lib="power:PWR_FLAG", value="PWR_FLAG", fp="", mpn=None, lcsc=None,
                               mfr=None, dnp=False, note=None))

    for part in P + flag_parts:
        ref = part["ref"]
        x, y = snap(part["at"][0]), snap(part["at"][1])
        sym = cache.get_symbol(part["lib"])
        if sym is None:
            sys.exit(f"symbol not found: {part['lib']}")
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
            if (px, py) in done_pts:
                # stacked pins (nRF GND): one stub serves all, but all must share a net
                continue
            done_pts.add((px, py))
            stacked = [n for n, p2 in lib_pins.items()
                       if snap(x + p2.position.x) == px and snap(y - p2.position.y) == py]
            nets = {wanted.get(n) for n in stacked}
            if len(nets) > 1:
                # stacked pins with mixed assignment: treat unassigned ones as same net (GND stack)
                nets.discard(None)
                if len(nets) > 1:
                    sys.exit(f"{ref}: stacked pins {stacked} on different nets {nets}")
                net = nets.pop()
            if net is None:
                sch.no_connects.add((px, py))
                claim((px, py), ref, "<NC>")
                continue
            ang = math.radians(pin.rotation + 180.0)       # outward, local y-up
            dx, dy = round(math.cos(ang)), -round(math.sin(ang))  # sheet y-down
            ex, ey = snap(px + dx * STUB), snap(py + dy * STUB)
            sch.add_wire((px, py), (ex, ey))
            if dx == 1:
                rot = 0
            elif dx == -1:
                rot = 180
            elif dy == -1:
                rot = 90
            else:
                rot = 270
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
    for (a, b, ref, net) in segments:
        for pt, owners in points.items():
            if pt in (a, b):
                continue
            if min(a[0], b[0]) <= pt[0] <= max(a[0], b[0]) and min(a[1], b[1]) <= pt[1] <= max(a[1], b[1]):
                errors.append(f"stub {ref}/{net} {a}->{b} passes over {pt} {owners}")
    if errors:
        print("\n".join(errors))
        sys.exit("geometry errors")

    for (tx, ty), text, size in TEXTS:
        sch.add_text(text, position=(snap(tx), snap(ty)), size=size)

    sch.save(str(SCH))
    import os
    if not os.environ.get("NO_POST"):
        postprocess(SCH, dnp_refs)
    (HW / "tools" / "bom_from_generator.json").write_text(json.dumps(bom, indent=1), encoding="utf-8")
    print(f"wrote {SCH} with {len(P)} parts ({len(dnp_refs)} DNP), {len(segments)} labelled pins")


def _accepts_tb(sch):
    try:
        import inspect
        inspect.signature(sch.set_title_block)
        return True
    except Exception:
        return False


def postprocess(path: Path, dnp_refs):
    """Fix label justification for 180/270 deg, hide sourcing fields, set DNP attributes."""
    txt = path.read_text(encoding="utf-8")

    # 0) kicad-sch-api 0.5.x re-serialises KiCad 10 'private' KLC properties as
    #    (property "private" "KLC_S3.3" free text ...), which eeschema cannot parse.
    #    Rewrite them to the KiCad 10 form (property private "KLC_S3.3" "free text") so the
    #    embedded symbol matches the library copy (no lib_symbol_mismatch).
    def fix_private(m):
        text = m.group(2).strip().replace("\\", "\\\\").replace('"', '\\"')
        return f'(property private "{m.group(1)}" "{text}"\n'
    txt = re.sub(r'\(property "private" "([^"]+)" ([^\n"]*)\n', fix_private, txt)

    # 1) labels at 180/270 must be right-justified so the text points away from the stub
    def fix_label(m):
        block = m.group(0)
        if re.search(r"\(at [-\d.]+ [-\d.]+ (180|270)\)", block):
            block = block.replace("(justify left bottom)", "(justify right bottom)")
        return block
    txt = re.sub(r"\(label \"[^\"]*\"\n(?:\t\t.*\n)*?\t\)", fix_label, txt)

    # 2) walk top-level placed symbols; set dnp, hide MPN/Manufacturer/LCSC/Notes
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
        block = txt[start:end]
        ref = re.search(r'\(property "Reference" "([^"]+)"', block)
        ref = ref.group(1) if ref else ""
        if ref in dnp_refs:
            if "(dnp " in block:
                block = re.sub(r"\(dnp (yes|no)\)", "(dnp yes)", block, count=1)
            else:
                block = block.replace("(on_board yes)", "(on_board yes)\n\t\t(dnp yes)", 1)
        block = _hide_props(block, ["MPN", "Manufacturer", "LCSC", "Notes", "Footprint", "Datasheet"])
        out.append(block)
        i = end
    path.write_text("".join(out), encoding="utf-8")


def _hide_props(block, names):
    for name in names:
        m = re.search(r'\(property "%s" ' % re.escape(name), block)
        if not m:
            continue
        s = m.start()
        e = _match_paren(block, s)
        prop = block[s:e]
        if "(hide yes)" not in prop:
            if "(effects" in prop:
                ps = prop.index("(effects")
                pe = _match_paren(prop, ps)
                prop = prop[:pe - 1] + "\t(hide yes)\n\t\t\t" + prop[pe - 1:]
            block = block[:s] + prop + block[e:]
    return block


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
