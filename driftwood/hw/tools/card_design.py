"""Nova video card: universal TI FPD-Link III interposer for the Ocean's centre display link.

Sits on the Nova Core's J11 (Hirose DF40, 80 pins) and cuts into the ICC -> display HSD cable (the green one)
the same way the OceanLink Pulse does, plus the display wake line on cable #28: J4 pin 1 listens to the wire and,
while Nova has the screen, holds it at 12 V (see the mcu sheet notes). Edit this file, then run card_build.py.

How it works with every TI FPD-Link III part the Ocean might use (UB925/927/929 single-link, UB941AS/947/949
dual-link on the ICC; UB926/928/940/948 in the display):
* Relays off (no power, card fault, supervisor says so): the ICC's HSD pins connect straight to the display's.
  This path is copper and relay contacts only, so it works with any link at all.
* Relays on (Nova on screen): the ICC's link lands on our DS90UB940N, which keeps the ICC happy and measures the
  ICC's pixel clock and link mode (FREQUENCY_COUNTER 0x1B, DUAL_RX_STS); the display's link comes from our
  DS90UB941AS, fed by the SMARC's MIPI DSI. The 941AS detects single/dual-link and the older UB926/928 by itself.
* The DIP switch only covers what cannot be detected; the card MCU reads it at power-up and writes the chips'
  registers. Defaults (all off) = twisted pair, 5 Mbps back channel, auto link mode, takeover allowed.
"""
import customsym
from gen import Part, Sheet
from parts import R, C

customsym.build()
SHEETS = []
FIT = 'C'          # one build


def sheet(name, title):
    s = Sheet(name, title)
    SHEETS.append(s)
    return s


def U(lib, value, fp, pins, lcsc, mpn, mfr, ref='U?', note=''):
    return Part(ref, lib, value, fp, pins, lcsc=lcsc, mpn=mpn, mfr=mfr, fit=FIT, note=note)


def r(val, a, b, size='0402'):
    p = R('R?', val, a, b, FIT)
    return p


def c(val, a, b='GND', size='0402'):
    return C('C?', val, a, b, size, FIT)


def caps(sh, net, spec):
    for val, size, n in spec:
        for _ in range(n):
            sh.add(c(val, net, 'GND', size))


# =====================================================================================
# 1. Interface to the Nova Core (J1 mates J11)
# =====================================================================================
it = sheet('interface', 'Interface to the Nova Core (J11) and power')
it.note('J1 is the receptacle for the Nova Core J11 plug (DF40C-80DP); pin n mates pin n. 3.0 mm stack.\n'
        'J1 is on the underside, turned so that each J1 pad lies over the J11 pad with the same number (card_layout.py;\n'
        'fab.py runs matecheck.py, which compares the two boards pad by pad, by position and by net).\n'
        'The Nova Core names the video pairs LVDS0_x / LVDS1_x (SMARC LCD0/LCD1). On a SMARC module with MIPI DSI on\n'
        'those pins (SMARC 2.1 alternate function) they carry DSI0/DSI1: lanes 0-3 on LVDSx_0..3, clock on LVDSx_CK.\n'
        'Choose a module that outputs DSI there. Only DSI0 (4 lanes, 6 Gbps) is used: enough for 1080p60 and 1920x1200;\n'
        'the LCD1/DSI1 pins are left open. V5 feeds the 1.1/1.2/1.8 V bucks and the relay coils; V3V3M is the 3.3 V rail.\n'
        'Pin 78 WAKE_ON (card -> Nova Core, 3.3 V logic): asks the Nova Core for the display wake supply. Pin 77 WAKE_12V\n'
        '(Nova Core -> card): switched 12 V from the Nova Core\'s TPS1H000-Q1, limited to about 145 mA there, so the\n'
        'connector pin (0.3 A rating) never carries more. GND on both sides of pin 77 (pins 75 and 79).')
odd = ['GND', 'DSI0_D0P', 'DSI0_D0N', 'GND', 'DSI0_D1P', 'DSI0_D1N', 'GND', 'DSI0_D2P', 'DSI0_D2N', 'GND',
       'DSI0_CLKP', 'DSI0_CLKN', 'GND', 'DSI0_D3P', 'DSI0_D3N', 'GND', 'USB_VID_P', 'USB_VID_N', 'GND',
       'V5', 'V5', 'V5', 'GND', 'V3V3', 'V3V3', 'GND', 'VID_SEL', 'VID_ACTIVE', 'VID_LOCK', 'CARD_RST_N',
       'CARD_INT_N', 'CARD_SCL', 'CARD_SDA', 'GND', None, None, None, 'GND', 'WAKE_12V', 'GND']
even = ['GND', 'CSI_CK_P', 'CSI_CK_N', 'GND', 'CSI_0_P', 'CSI_0_N', 'GND', 'CSI_1_P', 'CSI_1_N', 'GND',
        'CSI_2_P', 'CSI_2_N', 'GND', 'CSI_3_P', 'CSI_3_N', 'GND', 'GND', 'GND', 'GND',
        'V5', 'V5', 'V5', 'GND', 'V3V3', 'V3V3', 'GND', None, None, None, None, None, None, None, 'GND',
        None, None, None, 'GND', 'WAKE_ON', 'GND']
jp = {}
for i in range(40):
    jp[str(2 * i + 1)] = odd[i]
    jp[str(2 * i + 2)] = even[i]
it.add(Part('J1', 'Connector_Generic:Conn_02x40_Odd_Even', 'Nova Core J11',
            'Connector_Hirose_DF40:Hirose_DF40HC(3.0)-80DS-0.4V_2x40_P0.4mm', jp,
            lcsc='C2858577', mpn='DF40HC(3.0)-80DS-0.4V(51)', mfr='Hirose', fit=FIT))
caps(it, 'V5', [('22uF', '0805', 1), ('100nF', '0402', 1)])
caps(it, 'V3V3', [('22uF', '0805', 1), ('100nF', '0402', 1)])


def buck(sh, vout, rtop, rbot, tag):
    """TLV62569 from V5: Vout = 0.6 V x (1 + Rtop/Rbot)."""
    sh.add(U('Regulator_Switching:TLV62569DBV', 'TLV62569', 'Package_TO_SOT_SMD:SOT-23-5',
             {'EN': 'V5', 'GND': 'GND', 'SW': f'{tag}_SW', 'VIN': 'V5', 'FB': f'{tag}_FB'},
             'C141836', 'TLV62569DBVR', 'TI'),
           Part('L?', 'Device:L', '2.2uH', 'Inductor_SMD:L_Changjiang_FNR4020S', {'1': f'{tag}_SW', '2': vout},
                lcsc='C167825', mpn='FNR4020S2R2MT', mfr='Changjiang', fit=FIT),
           r(rtop, vout, f'{tag}_FB'), r(rbot, f'{tag}_FB', 'GND'))
    caps(sh, 'V5', [('10uF', '0603', 1)])
    caps(sh, vout, [('22uF', '0805', 2)])


buck(it, 'V1V8', '200k', '100k', 'U18')     # 1.80 V  DS90UB941AS VDD18
buck(it, 'V1V2', '100k', '100k', 'U12')     # 1.20 V  DS90UB940N VDD12 (FPD and CSI-2)
buck(it, 'V1V1', '100k', '120k', 'U11')     # 1.10 V  DS90UB941AS VDD11

# =====================================================================================
# 2. FPD-Link III: ICC side (DS90UB940N) and display side (DS90UB941AS)
# =====================================================================================
sd = sheet('serdes', 'FPD-Link III: DS90UB940N on the ICC side, DS90UB941AS to the display')
sd.note('DS90UB940N-Q1 (pin-compatible with the DS90UB948 except pins 20-43; IDX strap as before, address to be\n'
        'confirmed against SNLS641 on bring-up): terminates the ICC link while Nova is on screen, so the ICC never loses\n'
        'its display, measures the ICC pixel clock and link mode as the 948 did, and now also hands the ICC picture to\n'
        'the SMARC as MIPI CSI-2 (CSI0, 4 lanes, on J1 even pins 4-30 -> Nova Core J11 -> SMARC CSI1). CSI1 unused.\n'
        'Dual-link 1080x1920p60 (148.5 MHz) needs all 4 CSI lanes at 7 x PCLK = 1.04 Gbps each (README, CSI section).\n'
        'Pin 33 is VDD12_CSI1 on this part (VDD25_CAP on the 948): it is on V1V2 with its own 100 nF.\n'
        'Straps: MODE_SEL0 = 0, MODE_SEL1 = 0 (STP, 5 Mbps back channel); the card MCU must set the back channel to\n'
        'match the ICC serializer, plus CSI lane count and continuous clock, over I2C (firmware follow-up). Card 2 (J13)\n'
        'keeps CSI disabled: its CSI pins are open on the Nova Core.\n'
        'Unused GPIO1-3/5-9 (pins 8-15): 10k external pull-downs (RN201, RN202) as SNLS641 asks. D_GPIO0-3 (pins 16-19)\n'
        'have internal 3 uA pull-downs. Touch passthrough (2026-12-03): GPIO1-3 and D_GPIO3 also go to the card MCU through\n'
        '1k each (R410-R413, mcu sheet), so firmware can set any of them as a back-channel input and raise the ICC touch\n'
        'interrupt; GPIO0/PASS is already on PA6. D_GPIO2-0 (pins 17-19) stay open: walled in by V1V2 and the DSI lines.\n'
        'VDD12 decoupling: 100 nF + 10 nF at each of the 9 VDD12 pins, 1 uF per supply group, 2 x 10 uF bulk.\n'
        'DS90UB941AS (I2C 0x1A): 4-lane DSI (MODE_SEL0 = 3), clock from DSI, DSI disabled at reset (MODE_SEL1 = 1,\n'
        'as TI recommends: the MCU configures DSI, then enables it). Auto single/dual link and UB926/928 fallback.\n'
        'FPD-Link III pins are AC-coupled with 100 nF (STP value for every 92x/94x pair, TI tables 8-1 / 9-1).')
sd.add(U('nova:DS90UB940N', 'DS90UB940N-Q1', 'Package_DFN_QFN:QFN-64-1EP_9x9mm_P0.5mm_EP7.15x7.15mm_ThermalVias', {
    'LOCK': 'DES_LOCK', 'CAP_I2S': 'DES_CAPI2S', 'VDDIO': 'V3V3', 'BISTC/INTB_IN': 'DES_BISTC', 'BISTEN': 'GND',
    'VDDL12_0': 'V1V2', 'GPIO0/PASS': 'DES_PASS', 'GPIO1': 'DES_GPIO1', 'GPIO3': 'DES_GPIO3', 'GPIO2': 'DES_GPIO2',
    'GPIO5_REG': 'DES_GPIO5', 'GPIO6_REG': 'DES_GPIO6', 'GPIO8_REG': 'DES_GPIO8', 'GPIO7_REG': 'DES_GPIO7',
    'GPIO9': 'DES_GPIO9', 'D_GPIO3': 'DES_DGPIO3', 'D_GPIO2': None,
    'D_GPIO1': None, 'D_GPIO0': None, 'VDD12_CSI0': 'V1V2',
    'CSI0_CLK-': 'CSI_CK_N', 'CSI0_CLK+': 'CSI_CK_P', 'CSI0_D0-': 'CSI_0_N', 'CSI0_D0+': 'CSI_0_P',
    'CSI0_D1-': 'CSI_1_N', 'CSI0_D1+': 'CSI_1_P', 'CSI0_D2-': 'CSI_2_N', 'CSI0_D2+': 'CSI_2_P',
    'CSI0_D3-': 'CSI_3_N', 'CSI0_D3+': 'CSI_3_P', 'VDD33_B': 'V3V3',
    'VDDP12_CSI': 'V1V2', 'VDD12_CSI1': 'V1V2', 'CSI1_CLK-': None, 'CSI1_CLK+': None, 'CSI1_D0-': None,
    'CSI1_D0+': None, 'CSI1_D1-': None, 'CSI1_D1+': None, 'CSI1_D2-': None, 'CSI1_D2+': None, 'CSI1_D3-': None,
    'CSI1_D3+': None, 'VDDL12_1': 'V1V2',
    'I2C_SCL': 'SD_SCL', 'I2C_SDA': 'SD_SDA', 'IDX': 'DES_IDX', 'PDB': 'DES_PDB', 'RES0': None,
    'MODE_SEL1': 'DES_MS1', 'VDDP12_CH0': 'V1V2', 'VDDR12_CH0': 'V1V2', 'RIN0+': 'DES_RIN0P', 'RIN0-': 'DES_RIN0N',
    'CMF': 'DES_CMF', 'VDD33_A': 'V3V3', 'VDDR12_CH1': 'V1V2', 'RIN1+': 'DES_RIN1P', 'RIN1-': 'DES_RIN1N',
    'VDDP12_CH1': 'V1V2', 'MODE_SEL0': 'DES_MS0', 'CMLOUTP': 'DES_CMLP', 'CMLOUTN': 'DES_CMLN', 'RES1': None,
    'GND': 'GND'}, 'C2652188', 'DS90UB940NTNKDTQ1', 'TI',
    note='LCSC stock 2026-12-02: 7 x KDTQ1 (C2652188) + 2 x KDRQ1, short of 10 cards: '
         'rest via JLC Global Sourcing or consigned'))
sd.add(c('100nF', 'DES_CAPI2S'), c('100nF', 'V1V2'), c('100nF', 'DES_CMF'),   # 2nd: VDD12_CSI1 (pin 33)
       r('100R', 'DES_CMLP', 'DES_CMLN'),                          # channel monitor termination
       r('10k', 'DES_BISTC', 'GND'), r('10k', 'DES_PDB', 'GND'),
       r('10k', 'DES_MS0', 'GND'), r('10k', 'DES_MS1', 'GND'),
       r('73.2k', 'V3V3', 'DES_IDX'), r('15k', 'DES_IDX', 'GND'))  # IDX mode 1 = 0x2E
caps(sd, 'V1V2', [('100nF', '0402', 8), ('1uF', '0402', 2), ('10uF', '0603', 1)])
caps(sd, 'V3V3', [('100nF', '0402', 3), ('1uF', '0402', 1)])

sd.add(U('nova:DS90UB941AS', 'DS90UB941AS-Q1', 'Package_DFN_QFN:QFN-64-1EP_9x9mm_P0.5mm_EP7.5x7.5mm_ThermalVias', {
    'DSI1_D2N': None, 'DSI1_D2P': None, 'DSI1_D1N': None, 'DSI1_D1P': None,
    'DSI1_D0N': None, 'DSI1_D0P': None, 'DSI1_CLKN': None, 'DSI1_CLKP': None,
    'VDD11_L': 'V1V1', 'REM_INTB': None, 'REFCLK1': 'GND', 'VDD11_A': 'V1V1', 'RES2': None, 'GPIO0': None,
    'GPIO1': None, 'VDDIO': 'V3V3', 'VDD11_P0': 'V1V1', 'MODE_SEL0': 'SER_MS0', 'IDX': 'SER_IDX', 'LFT': 'SER_LFT',
    'VDD11_HS1': 'V1V1', 'DOUT1-': 'SER_DOUT1N', 'DOUT1+': 'SER_DOUT1P', 'VDD18': 'V1V8', 'VDD11_S': 'V1V1',
    'DOUT0-': 'SER_DOUT0N', 'DOUT0+': 'SER_DOUT0P', 'VDD11_HS0': 'V1V1', 'RES0': 'GND', 'INTB': 'SER_INT_N',
    'PDB': 'SER_PDB', 'MODE_SEL1': 'SER_MS1', 'GPIO7_REG': None, 'GPIO8_REG': None, 'GPIO6_REG': None,
    'GPIO5_REG': None, 'GPIO2': None, 'GPIO3': None, 'RES1': None, 'REFCLK0': 'GND', 'D_GPIO3': None,
    'D_GPIO2': None, 'D_GPIO1': None, 'D_GPIO0': None, 'I2C_SCL': 'SD_SCL', 'I2C_SDA': 'SD_SDA',
    'LFDSI': 'SER_LFDSI', 'VDD11_P1': 'V1V1', 'DSI0_D3N': 'DSI0_D3N', 'DSI0_D3P': 'DSI0_D3P',
    'DSI0_D2N': 'DSI0_D2N', 'DSI0_D2P': 'DSI0_D2P', 'DSI0_D1N': 'DSI0_D1N', 'DSI0_D1P': 'DSI0_D1P',
    'DSI0_D0N': 'DSI0_D0N', 'DSI0_D0P': 'DSI0_D0P', 'DSI0_CLKN': 'DSI0_CLKN', 'DSI0_CLKP': 'DSI0_CLKP',
    'DSI1_D3N': None, 'DSI1_D3P': None, 'VDD11_DSI': 'V1V1', 'GND': 'GND'},
    'C32710520', 'DS90UB941ASRTDRQ1', 'TI'))
sd.add(c('10nF', 'SER_LFT'), c('10nF', 'SER_LFDSI'),
       r('4.7k', 'SER_INT_N', 'V3V3'), r('10k', 'SER_PDB', 'GND'),
       r('51.1k', 'V1V8', 'SER_MS0'), r('40.2k', 'SER_MS0', 'GND'),     # MODE_SEL0 = 3: 4 DSI lanes
       r('73.2k', 'V1V8', 'SER_MS1'), r('20k', 'SER_MS1', 'GND'),       # MODE_SEL1 = 1: DSI clock, STP, DSI off
       r('10k', 'V1V8', 'SER_IDX'),                                     # IDX mode 7 = 0x1A (pull-down open)
       r('2.2k', 'SD_SCL', 'V3V3'), r('2.2k', 'SD_SDA', 'V3V3'))
caps(sd, 'V1V1', [('100nF', '0402', 9), ('1uF', '0402', 2), ('10uF', '0603', 1)])
caps(sd, 'V1V8', [('100nF', '0402', 2), ('1uF', '0402', 1), ('10uF', '0603', 1)])
caps(sd, 'V3V3', [('100nF', '0402', 2)])
for k in (0, 1):    # AC coupling, 100 nF X7R 0402, at the chips
    sd.add(c('100nF', f'DES_RIN{k}P', f'DES_L{k}P'), c('100nF', f'DES_RIN{k}N', f'DES_L{k}N'),
           c('100nF', f'SER_DOUT{k}P', f'SER_L{k}P'), c('100nF', f'SER_DOUT{k}N', f'SER_L{k}N'))
# 2026-12-02 review: external pull-downs on the unused 940N GPIOs and per-pin VDD12 decoupling (added last so
# no earlier reference moves)
_g = ['DES_GPIO5', 'DES_GPIO2', 'DES_GPIO3', 'DES_GPIO1', 'DES_GPIO9', 'DES_GPIO7', 'DES_GPIO8', 'DES_GPIO6']
# U201 pins 11..8 and 15..12: the arrays sit turned 180 degrees right beside those pins. D_GPIO0-3 (pins 16-19)
# keep the internal pull-downs; D_GPIO3 (pin 16) goes to the card MCU (2026-12-03, touch passthrough, end of the mcu sheet).
for i in range(2):
    sd.add(Part('RN?', 'Device:R_Pack04', '4x10k', 'Resistor_SMD:R_Array_Convex_4x0402',
                {'1': _g[4 * i], '2': _g[4 * i + 1], '3': _g[4 * i + 2], '4': _g[4 * i + 3],
                 '5': 'GND', '6': 'GND', '7': 'GND', '8': 'GND'},
                lcsc='C25725', mpn='4D02WGJ0103TCE', mfr='UNI-ROYAL', fit=FIT, note='Pull-downs on unused 940N GPIOs'))
caps(sd, 'V1V2', [('10nF', '0402', 9), ('1uF', '0402', 2), ('10uF', '0603', 1)])

# =====================================================================================
# 3. HSD connectors and the bypass / takeover relays
# =====================================================================================
rl = sheet('relays', 'HSD connectors, bypass and takeover relays')
rl.note('J2 takes a short HSD lead to the ICC socket the display cable came out of; J3 takes the car\'s display cable.\n'
        'Code Z (water blue) HSD plugs mate with every coding. Both displays: pair A = pins 2/4\n'
        '(A+ = 4, A- = 2), pair B = pins 1/3 (B+ = 3, B- = 1). Here L0 = pair B (+3/-1), L1 = pair A (+4/-2).\n'
        'Document revisions disagree on pair names and polarity. The HSD pairing here is checked 1:1 against the car\n'
        'wiring notes and the bypass passes all four pins straight through. On the display side the 941AS corrects a\n'
        'swapped dual link by itself (DUAL_CTL1 0x5B bit 6 DUAL_SWAP). The 940N has NO port-swap or P/N-invert register:\n'
        'if the ICC pairs were really crossed there is no software escape on the ICC side (no 0R cross-over options:\n'
        'the stubs are not worth it at 2.6 Gbps).\n'
        'The car's HSD cables use several codings; code Z mates with all of them.\n'
        'Relays released (no coil current): ICC pins -> NC contacts -> display pins, a straight copper path.\n'
        'Relays energised: ICC pair k -> DS90UB940N RINk, DS90UB941AS DOUTk -> display pair k.\n'
        'Coils energise only when VID_ACTIVE AND VID_SEL (both from the supervisor) AND CARD_READY (card MCU) are high,\n'
        'so reverse gear (supervisor drops VID_SEL) always returns the factory picture, whatever the card MCU does.')
for ref, name, side in (('J2', 'To ICC', 'ICC'), ('J3', 'Display cable', 'DSP')):
    rl.add(Part(ref, 'nova:HSD_4P', name, 'nova:HSD_Rosenberger_D4S20L-40MA5_Horizontal',
                {'P3': f'{side}_L0P', 'P1': f'{side}_L0N', 'P4': f'{side}_L1P', 'P2': f'{side}_L1N', 'SHIELD': 'GND'},
                lcsc='C3173738', mpn='D4S20L-40MA5-Z', mfr='Rosenberger', fit=FIT,
                note='Code Z = universal coding'))
for k in (0, 1):
    for side, other in (('ICC', 'DES'), ('DSP', 'SER')):
        rl.add(Part('K?', 'Relay:Omron_G6K-2', 'G6K-2F 5V', 'Relay_SMD:Relay_DPDT_Omron_G6K-2F',
                    {'11': f'{side}_L{k}P', '21': f'{side}_L{k}N', '12': f'BYP_L{k}P', '22': f'BYP_L{k}N',
                     '14': f'{other}_L{k}P', '24': f'{other}_L{k}N', 'A1': 'V5', 'A2': 'RLY_COIL_N'},
                    lcsc='C397196', mpn='G6K-2F DC5', mfr='Omron', fit=FIT),
               Part('D?', 'Device:D_Small', '1N4148W', 'Diode_SMD:D_SOD-123', {'1': 'V5', '2': 'RLY_COIL_N'},
                    lcsc='C81598', mpn='1N4148W', mfr='Changjiang', fit=FIT))
rl.add(U('74xGxx:74LVC1G11', '74LVC1G11', 'Package_TO_SOT_SMD:SOT-363_SC-70-6',
         {'1': 'VID_ACTIVE', '3': 'VID_SEL', '6': 'CARD_READY', '4': 'RLY_ON', '5': 'V3V3', '2': 'GND'},
         'C282348', '74LVC1G11GW', 'Nexperia', note='3-input AND'),
       Part('Q?', 'Transistor_FET:AO3400A', 'AO3400A', 'Package_TO_SOT_SMD:SOT-23',
            {'G': 'RLY_ON', 'D': 'RLY_COIL_N', 'S': 'GND'}, lcsc='C20917', mpn='AO3400A', mfr='AOS', fit=FIT),
       r('100k', 'VID_ACTIVE', 'GND'), r('100k', 'VID_SEL', 'GND'), r('100k', 'CARD_READY', 'GND'),
       r('100k', 'RLY_ON', 'GND'), c('100nF', 'V3V3'))

# =====================================================================================
# 4. Card MCU: configuration, DIP switch, display wake line (cable #28), touch to the SMARC over USB
# =====================================================================================
mc = sheet('mcu', 'Card MCU, DIP switch, display wake line (#28), USB HID to the SMARC')
mc.note('STM32G0B1 (same part as the supervisor). I2C1 PB8/PB9 = target on the Nova Core card bus (supervisor);\n'
        'I2C2 PB10/PB11 = controller for the two FPD-Link chips. USB FS (PA11/PA12, crystal-less) = touch HID to the SMARC.\n'
        'DIP SW1 (on = closed to GND): 1 coax cable, 2 20 Mbps back channel, 3 force single link to the display\n'
        '(UB926/928 compatible), 4 takeover disabled (factory picture only). All off = auto, works with every TI 92x/94x.\n'
        'J4 on cable #28, the display wake line (splice leads, like the Pulse). Pin 1 = the #28 wire, pin 4 = its own ground.\n'
        'Listening: TAP_A/B/C enter through a resistor + clamp diodes (12 V is clamped). TAP_A (the wake wire) has 100k and\n'
        '1 nF at the pin and nothing else on it: the card takes 85 uA from the wire at 12 V (0.12 mA at 16 V), also when\n'
        'it is unpowered, and puts no bias on it, so an undriven wire reads 0 V. The MCU reads TAP_A on PA3 (ADC) / PB3;\n'
        'with 12 V on the wire the pin sits at about 3.5 V (3.3 V + the BAT54S at 85 uA) and reads high.\n'
        'TAP_B/C (spare inputs) keep 10k (3.3 V/5 V logic, I2C, UART) and carry the listen-only CAN receiver\n'
        '(B = CAN-H, C = CAN-L; TXD and S tied high: it cannot drive a bus). It holds B and C near 2.5 V when open.')
mc.note('Display wake output (DISP_WAKE = TAP_A, J4 pin 1): WAKE_ON = RLY_ON AND WAKE_EN (U403). RLY_ON is the relay\n'
        'gate\'s output (VID_ACTIVE AND VID_SEL AND CARD_READY), so the 12 V can only be on while the relays are\n'
        'energised, whatever the firmware does; WAKE_EN (PB6, 100k pull-down) lets the firmware turn it off. Off with the\n'
        'MCU in reset, with the card unpowered, and in the factory picture. WAKE_ON goes to the Nova Core (J1 pin 78),\n'
        'which switches and current-limits the 12 V (TPS1H000-Q1, about 145 mA, auto-retry) and returns it as WAKE_12V\n'
        '(pin 77). D405 (SS16) lets Nova only add 12 V: it never sinks the wire and the ICC\'s 12 V cannot feed back.\n'
        'D406 (SMF28A) clamps transients and ESD on the wire at the connector. Load assumed <= 100 mA [verify].')
mc.add(U('MCU_ST_STM32G0:STM32G0B1CBTx', 'STM32G0B1CBT6', 'Package_QFP:LQFP-48_7x7mm_P0.5mm', {
    'PC13': 'LED_CARD', 'PC14': None, 'PC15': None, 'VBAT': 'V3V3', 'VREF+': 'V3V3', 'VDD': 'V3V3', 'VSS': 'GND',
    'PF0': None, 'PF1': None, 'PF2': 'CARD_RST_N',
    'PA0': 'TAP_C_L', 'PA1': None, 'PA2': 'TAP_B_L', 'PA3': 'TAP_A_L', 'PA4': 'DES_PDB', 'PA5': 'DES_LOCK',
    'PA6': 'DES_PASS', 'PA7': 'SER_PDB', 'PB0': 'CARD_READY', 'PB1': 'VID_SEL', 'PB2': 'VID_ACTIVE',
    'PB10': 'SD_SCL', 'PB11': 'SD_SDA', 'PB12': 'DIP1', 'PB13': 'DIP2', 'PB14': 'DIP3', 'PB15': 'DIP4',
    'PA8': 'SER_INT_N', 'PA9/UCPD1_DBCC1': None, 'PC6': 'VID_LOCK', 'PC7': 'CARD_INT_N', 'PA10/UCPD1_DBCC2': None,
    'PA9/PA11': 'USB_VID_N', 'PA10/PA12': 'USB_VID_P', 'PA13': 'CARD_SWDIO', 'PA14': 'CARD_SWCLK', 'PA15': None,
    'PD0': 'TAP_CAN_RXD', 'PD1': 'CARD_BC0', 'PD2': 'CARD_BC1', 'PD3': 'CARD_BC2', 'PB3': 'TAP_A_L',
    'PB4': 'TAP_B_L', 'PB5': 'CARD_BC3',
    'PB6': 'WAKE_EN', 'PB7': None, 'PB8': 'CARD_SCL', 'PB9': 'CARD_SDA'}, 'C2847904', 'STM32G0B1CBT6', 'ST'))
caps(mc, 'V3V3', [('100nF', '0402', 3), ('4.7uF', '0603', 1)])
mc.add(c('100nF', 'CARD_RST_N'),
       Part('J?', 'Connector:Conn_ARM_SWD_TagConnect_TC2030-NL', 'SWD card',
            'Connector:Tag-Connect_TC2030-IDC-NL_2x03_P1.27mm_Vertical',
            {'VCC': 'V3V3', 'SWDIO': 'CARD_SWDIO', '~{RESET}': 'CARD_RST_N', 'SWCLK': 'CARD_SWCLK', 'GND': 'GND',
             'SWO': None}, note='Pads only; no part placed'),
       Part('D?', 'Device:LED_Small', 'green', 'LED_SMD:LED_0603_1608Metric', {'2': 'LED_CARD_R', '1': 'GND'},
            lcsc='C12624', mpn='KT-0603G', mfr='Hubei KENTO', fit=FIT),
       r('1k', 'LED_CARD', 'LED_CARD_R'),
       Part('SW1', 'Switch:SW_DIP_x04', 'Link options', 'Button_Switch_SMD:SW_DIP_SPSTx04_Slide_KingTek_DSHP04TS_W7.62mm_P1.27mm',
            {'1': 'DIP1', '2': 'DIP2', '3': 'DIP3', '4': 'DIP4', '5': 'GND', '6': 'GND', '7': 'GND', '8': 'GND'},
            lcsc='C40736', mpn='DSHP04TSGET', mfr='Kingtek', fit=FIT))
for n in (1, 2, 3, 4):
    mc.add(r('10k', f'DIP{n}', 'V3V3'))
mc.add(Part('J4', 'Connector_Generic_MountingPin:Conn_01x04_MountingPin', 'Display wake #28',
            'Connector_JST:JST_GH_SM04B-GHS-TB_1x04-1MP_P1.25mm_Horizontal',
            {'1': 'TAP_A', '2': 'TAP_B', '3': 'TAP_C', '4': 'GND', 'MP': 'GND'},
            lcsc='C189895', mpn='SM04B-GHS-TB(LF)(SN)', mfr='JST', fit=FIT))
for t in ('A', 'B', 'C'):
    # TAP_A is the wake wire: 100k, so the card loads it with 85 uA at 12 V instead of 0.85 mA (1 nF at the pin below)
    mc.add(r('100k' if t == 'A' else '10k', f'TAP_{t}', f'TAP_{t}_L'),
           Part('D?', 'Diode:BAT54S', 'BAT54S', 'Package_TO_SOT_SMD:SOT-23',
                {'1': 'GND', '2': 'V3V3', '3': f'TAP_{t}_L'}, lcsc='C47546', mpn='BAT54S,215', mfr='Nexperia', fit=FIT))
mc.add(U('Interface_CAN_LIN:TJA1051T-3', 'CA-IF1051VS', 'Package_SO:SOIC-8_3.9x4.9mm_P1.27mm', {
    'TXD': 'V3V3', 'GND': 'GND', 'VCC': 'V5', 'RXD': 'TAP_CAN_RXD', 'VIO': 'V3V3', 'CANL': 'TAP_C', 'CANH': 'TAP_B',
    'S': 'V3V3'}, 'C5121952', 'CA-IF1051VS', 'Chipanalog',
    note='Silent mode, TXD high: receive only. On the spare inputs: its 2.5 V bias must not reach the wake wire'),
       c('100nF', 'V5'), c('100nF', 'V3V3'))
# Display wake output on cable #28 (J4 pin 1 = TAP_A). The 12 V switch and its current limit are on the Nova Core
# (design.py, video sheet); the card adds the interlock, the OR-ing diode and the clamp at the connector.
# Added after every other part on this sheet so the earlier references keep their numbers.
mc.add(U('74xGxx:74LVC1G11', '74LVC1G11', 'Package_TO_SOT_SMD:SOT-363_SC-70-6',
         {'1': 'RLY_ON', '3': 'WAKE_EN', '6': 'V3V3', '4': 'WAKE_ON', '5': 'V3V3', '2': 'GND'},
         'C282348', '74LVC1G11GW', 'Nexperia', note='Wake interlock: relays on AND firmware enable'),
       r('100k', 'WAKE_EN', 'GND'), c('100nF', 'V3V3'),
       Part('D?', 'Device:D_Schottky', 'SS16', 'Diode_SMD:D_SMA', {'1': 'TAP_A', '2': 'WAKE_12V'},
            lcsc='C2481', mpn='SS16', mfr='MDD', fit=FIT, note='Nova only adds 12 V to cable #28; 60 V, 1 A'),
       Part('D?', 'Device:D_Zener', 'SMF28A', 'Diode_SMD:D_SOD-123F', {'1': 'TAP_A', '2': 'GND'},
            lcsc='C353291', mpn='SMF28A', mfr='Jingdao', fit=FIT,
            note='TVS, unidirectional (cathode to the wire): 28 V stand-off, 45 V clamp, 200 W'),
       # read-back filter: with 100k in series the ADC needs a local charge store (sample cap about 5 pF)
       C('C?', '1nF', 'TAP_A_L', 'GND', '0402', FIT, note='Read-back filter with R406 (0.1 ms)'))
# 2026-12-03, touch passthrough: four MCU pins to 940N GPIOs that can be set as back-channel inputs (GPIO1-3, which
# keep their 10k pull-downs, and D_GPIO3), so the card can raise the ICC's touch interrupt on whichever one the ICC
# listens to while it answers the touch-controller reads the 940N forwards onto I2C2. GPIO0/PASS is on PA6 already.
# 1k in series limits the current if both sides ever drive. Added last so every earlier reference keeps its number.
for n, net in enumerate(('DES_DGPIO3', 'DES_GPIO1', 'DES_GPIO2', 'DES_GPIO3')):
    mc.add(r('1k', f'CARD_BC{n}', net))
