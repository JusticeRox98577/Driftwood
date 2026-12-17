"""Nova Core board: the shared main board for Nova Flare (S), Quasar (P) and SuperNova (F).

Fit codes on every part: S = Nova Flare, P = Nova Quasar, F = SuperNova, '' = never fitted
(a footprint option). Edit this file, then run build.py to regenerate the KiCad schematics.
"""
import csv
import os

import customsym
from gen import Part, Sheet
from parts import R, C, NFET, PFET, load_switch

customsym.build()
HERE = os.path.dirname(os.path.abspath(__file__))
SHEETS = []


def sheet(name, title):
    s = Sheet(name, title)
    SHEETS.append(s)
    return s


def U(lib, value, fp, pins, lcsc, mpn, mfr, fit='SPF', ref='U?', note=''):
    return Part(ref, lib, value, fp, pins, lcsc=lcsc, mpn=mpn, mfr=mfr, fit=fit, note=note)


def cap_bank(sh, net, spec, fit='SPF'):
    for val, size, n in spec:
        for _ in range(n):
            sh.add(C('C?', val, net, 'GND', size, fit))


def zener(k, a, volts, fit='SPF'):
    lcsc = {'10V': 'C2103', '15V': 'C2104'}[volts]
    return Part('D?', 'Device:D_Zener_Small', f'BZT52C{volts[:-1]}', 'Diode_SMD:D_SOD-123',
                {'1': k, '2': a}, lcsc=lcsc, mpn=f'BZT52C{volts[:-1]}', mfr='CJ', fit=fit)


def tvs28(net, fit='SPF'):
    return Part('D?', 'Device:D_TVS', 'SMCJ28CA', 'Diode_SMD:D_SMC', {'1': net, '2': 'GND'},
                lcsc='C408368', mpn='SMCJ28CA', mfr='TWGMC', fit=fit, note='Bidirectional, 45 V clamp')


def ss16(a, k, fit='SPF'):
    return Part('D?', 'Device:D_Schottky', 'SS16', 'Diode_SMD:D_SMA', {'1': k, '2': a},
                lcsc='C2481', mpn='SS16', mfr='MDD', fit=fit)


def level_detect(sh, raw, out, fit='SPF'):
    """12 V presence detector -> active-low logic at 3.3 V AON. Survives 45 V transients."""
    g = f'{out}_G'
    sh.add(R('R?', '100k', raw, g, fit), R('R?', '100k', g, 'GND', fit), zener(g, 'GND', '10V', fit),
           NFET('Q?', g, out, 'GND', fit), R('R?', '100k', out, 'V3V3_AON', fit))


# =====================================================================================
# 1. Power
# =====================================================================================
pw = sheet('power', 'Power: 12 V input, 5 V main, 3.3 V rails, always-on supply')
pw.note('Inputs (J1, Molex Micro-Fit 3.0): SW12 = switched 12 V from the ICC fuse tap (RF22). KL30 = constant 12 V,\n'
        'SuperNova only. WAKE = optional wake input (ICC connector wire 28 is the display wake line, docs 4.4; the\n'
        '12 V wake OUTPUT for that wire is on the video card J4, switched on the video sheet. Do not wire both).')
pw.add(Part('J1', 'Connector_Generic_MountingPin:Conn_02x03_Odd_Even_MountingPin', 'Power',
            'Connector_Molex:Molex_Micro-Fit_3.0_43045-0610_2x03-1MP_P3.00mm_Horizontal',
            {'1': 'SW12_RAW', '3': 'SW12_RAW', '2': 'KL30_RAW', '4': 'GND', '6': 'GND', '5': 'WAKE_RAW',
             'MP': 'GND'}, lcsc='C7545789', mpn='430450610', mfr='Molex'))
# switched 12 V: fuse, TVS, reverse-polarity P-FET
pw.add(Part('F1', 'Device:Polyfuse_Small', '7A hold', 'Fuse:Fuse_2920_7451Metric',
            {'1': 'SW12_RAW', '2': 'SW12_F'}, lcsc='C910848', mpn='BSMD2920-700-12V', mfr='BHFUSE',
            note='Resettable; the harness fuse tap is the primary protection'),
       tvs28('SW12_F'),
       Part('Q1', 'Transistor_FET:Q_PMOS_GDS', 'AOD4185', 'Package_TO_SOT_SMD:TO-252-2',
            {'G': 'Q1_G', 'D': 'SW12_F', 'S': 'V12_SW'}, lcsc='C400894', mpn='AOD4185', mfr='AOS',
            note='Reverse polarity: body diode conducts first, then the gate turns it fully on'),
       R('R?', '100k', 'Q1_G', 'GND'), zener('V12_SW', 'Q1_G', '15V'))
cap_bank(pw, 'V12_SW', [('10uF', '1206', 2), ('100nF', '0603', 1)])
pw.add(Part('C?', 'Device:C_Polarized_Small', '220uF/35V', 'Capacitor_SMD:CP_Elec_8x10',
            {'1': 'V12_SW', '2': 'GND'}, lcsc='C165523', mpn='BXJ35V220M8*10', mfr='Ymin',
            note='Bulk; damps the harness inductance'))
# 5 V main buck, 5 A (TPS54560B). fsw 400 kHz, L 6.8 uH, Cout ~100 uF effective.
# Type II compensation = TI's worked example for this exact conversion (TPS54560B datasheet SLVSF00 8.2.2.11:
# 12 V -> 5 V, 5 A, 400 kHz, Cout 87.4 uF derated, fc ~30 kHz): R4 16.9k, C5 4.7 nF, plus Cp 47 pF.
# Here Cout derates to ~70 uF (4x 22 uF 25 V + 2x 47 uF 6.3 V at 5 V), so fc lands ~35 kHz by Eq. 48 (< fsw/10),
# lower in practice because of the internal slope compensation.
pw.add(U('Regulator_Switching:TPS54560BDDA', 'TPS54560B', 'Package_SO:Texas_R-PDSO-G8_EP2.95x4.9mm_Mask2.4x3.1mm_ThermalVias',
         {'VIN': 'V12_SW', 'EN': 'U5V_EN', 'RT/CLK': 'U5V_RT', 'FB': 'U5V_FB', 'COMP': 'U5V_COMP',
          'GND': 'GND', 'SW': 'V5_SW', 'BOOT': 'U5V_BOOT'}, 'C1850354', 'TPS54560BDDAR', 'TI'),
       R('R?', '220k', 'V12_SW', 'U5V_EN'), R('R?', '39k', 'U5V_EN', 'GND'),   # UVLO: on ~8 V, off ~7 V
       NFET('Q?', 'SUP_5V_OFF', 'U5V_EN'), R('R?', '100k', 'SUP_5V_OFF', 'V3V3_AON'),  # off until the supervisor allows
       R('R?', '243k', 'U5V_RT', 'GND'),                                        # 400 kHz
       C('C?', '100nF', 'U5V_BOOT', 'V5_SW'),
       Part('D?', 'Device:D_Schottky', 'B560C', 'Diode_SMD:D_SMC', {'1': 'V5_SW', '2': 'GND'},
            lcsc='C85100', mpn='B560C-13-F', mfr='Diodes'),
       Part('L?', 'Device:L', '6.8uH', 'Inductor_SMD:L_Bourns_SRP1245A', {'1': 'V5_SW', '2': 'V5'},
            lcsc='C2041326', mpn='SRP1265A-6R8M', mfr='Bourns', note='Isat 18 A. SRP1245A/1265A share the land pattern: confirm on the Bourns drawing'),
       R('R?', '16.9k', 'U5V_COMP', 'U5V_CZ'), C('C?', '4.7nF', 'U5V_CZ', 'GND'), C('C?', '47pF', 'U5V_COMP', 'GND'),
       R('R?', '52.3k', 'V5', 'U5V_FB'), R('R?', '10k', 'U5V_FB', 'GND'),        # 0.8 V * 6.23 = 4.98 V
       R('R?', '100k', 'V5', 'V5_ADC'), R('R?', '100k', 'V5_ADC', 'GND'))
cap_bank(pw, 'V12_SW', [('4.7uF', '1206', 2), ('100nF', '0603', 1)])
cap_bank(pw, 'V5', [('22uF', '0805', 4), ('47uF', '0805', 2), ('100nF', '0402', 1)])


def tps62130(sh, vin, vout, en, fit, tag):
    sh.add(U('Regulator_Switching:TPS62130', 'TPS62130', 'Package_DFN_QFN:VQFN-16-1EP_3x3mm_P0.5mm_EP1.68x1.68mm_ThermalVias',
             {'VIN': vin, 'EN': en, 'PG': None, 'FB': f'{tag}_FB', 'FSW': vin, 'DEF': 'GND',
              'SS/TR': f'{tag}_SS', 'VOS': vout, 'SW': f'{tag}_SW', 'GND': 'GND'},
             'C43590', 'TPS62130RGTR', 'TI', fit=fit, note='FSW high = 1.25 MHz'),
           Part('L?', 'Device:L', '2.2uH', 'Inductor_SMD:L_Changjiang_FNR4020S',
                {'1': f'{tag}_SW', '2': vout}, lcsc='C167825', mpn='FNR4020S2R2MT', mfr='Changjiang', fit=fit),
           R('R?', '316k', vout, f'{tag}_FB', fit), R('R?', '100k', f'{tag}_FB', 'GND', fit),  # 3.33 V
           C('C?', '3.3nF', f'{tag}_SS', 'GND', fit=fit), R('R?', '100k', en, 'GND', fit))
    cap_bank(sh, vin, [('10uF', '0603', 1), ('100nF', '0402', 1)], fit)
    cap_bank(sh, vout, [('22uF', '0805', 2)], fit)


tps62130(pw, 'V5', 'V3V3M', 'EN_3V3M', 'SPF', 'U33M')         # video card + general 3.3 V
tps62130(pw, 'V5', 'V3V3_WWAN', 'EN_WWAN', 'PF', 'U33W')     # M.2 Cat-4 modem only

# always-on: KL30 (SuperNova) or SW12 (Flare) -> 5 V AON (LMR36510, 26 uA Iq) -> 3.3 V AON (ME6211)
pw.add(Part('F2', 'Device:Polyfuse_Small', '0.5A', 'Fuse:Fuse_1206_3216Metric', {'1': 'KL30_RAW', '2': 'KL30_F'},
            lcsc='C42369219', mpn='1206L050/48NR', mfr='LUTE', fit='F'),
       tvs28('KL30_F', 'F'), ss16('KL30_F', 'V12_AON', 'F'), ss16('V12_SW', 'V12_AON'))
cap_bank(pw, 'V12_AON', [('4.7uF', '1206', 1), ('100nF', '0603', 1)])
pw.add(U('Regulator_Switching:LMR36510ADDA', 'LMR36510', 'Package_SO:Texas_HTSOP-8-1EP_3.9x4.9mm_P1.27mm_EP2.95x4.9mm_Mask2.4x3.1mm_ThermalVias',
         {'VIN': 'V12_AON', 'EN': 'V12_AON', 'PG': None, 'FB': 'UAON_FB', 'VCC': 'UAON_VCC',
          'BOOT': 'UAON_BOOT', 'SW': 'UAON_SW', 'PGND': 'GND', 'PAD': 'GND'}, 'C1858393', 'LMR36510ADDAR', 'TI'),
       C('C?', '1uF', 'UAON_VCC', 'GND'), C('C?', '100nF', 'UAON_BOOT', 'UAON_SW'),
       Part('L?', 'Device:L', '22uH', 'Inductor_SMD:L_Changjiang_FNR5040S', {'1': 'UAON_SW', '2': 'V5_AON'},
            lcsc='C167971', mpn='FNR5040S220MT', mfr='Changjiang'),
       R('R?', '100k', 'V5_AON', 'UAON_FB'), R('R?', '24.9k', 'UAON_FB', 'GND'))   # 1.0 V * 5.016 = 5.02 V
cap_bank(pw, 'V5_AON', [('22uF', '0805', 2)])
pw.add(U('Regulator_Linear:ME6211C33M5', 'ME6211C33', 'Package_TO_SOT_SMD:SOT-23-5',
         {'V_{IN}': 'V5_AON', 'CE': 'V5_AON', 'V_{SS}': 'GND', 'V_{OUT}': 'V3V3_AON'},
         'C82942', 'ME6211C33M5G-N', 'MICRONE'),
       C('C?', '1uF', 'V5_AON', 'GND'), C('C?', '1uF', 'V3V3_AON', 'GND'), C('C?', '4.7uF', 'V3V3_AON', 'GND', '0603'))
# switched CAN supplies, off while parked (transceivers draw ~2.5 mA each)
load_switch(pw, 'CAN5', 'V5_AON', 'V5_CAN', 'CAN_PWR_EN')
load_switch(pw, 'CAN3', 'V3V3_AON', 'V3V3_CAN', 'CAN_PWR_EN')
cap_bank(pw, 'V5_CAN', [('10uF', '0603', 1)])
cap_bank(pw, 'V3V3_CAN', [('10uF', '0603', 1)])
# 1.8 V for the SMARC-side level shifter; on only while the module is powered
pw.add(U('Regulator_Linear:XC6206PxxxMR', 'XC6206P182', 'Package_TO_SOT_SMD:SOT-23-3',
         {'VI': 'V5', 'VO': 'V1V8', 'GND': 'GND'}, 'C21659', 'XC6206P182MR', 'Torex'),
       C('C?', '1uF', 'V5', 'GND'), C('C?', '1uF', 'V1V8', 'GND'))
# 12 V battery measurement (SuperNova): gated precision divider, same parts as Nova Light
pw.add(PFET('Q?', 'QMEAS_G', 'KL30_F', 'KL30_MEAS', 'F'),
       R('R?', '100k', 'KL30_F', 'QMEAS_G', 'F'), R('R?', '150k', 'QMEAS_G', 'QMEAS_D', 'F'),
       zener('KL30_F', 'QMEAS_G', '10V', 'F'), NFET('Q?', 'MEAS_EN', 'QMEAS_D', 'GND', 'F'),
       R('R?', '100k', 'MEAS_EN', 'GND'),
       R('R?', '160k 0.1%', 'KL30_MEAS', 'VBAT_ADC', 'F'), R('R?', '20k 0.1%', 'VBAT_ADC', 'GND', 'F'),
       C('C?', '100nF', 'VBAT_ADC', 'GND'),
       R('R?', '200k', 'V12_SW', 'SW12_ADC'), R('R?', '15k', 'SW12_ADC', 'GND'), C('C?', '100nF', 'SW12_ADC', 'GND'))
level_detect(pw, 'V12_SW', 'SW12_DET_N')
level_detect(pw, 'WAKE_RAW', 'SUP_WAKE_N')

# =====================================================================================
# 2. Supervisor
# =====================================================================================
sv = sheet('supervisor', 'Supervisor MCU: power, CAN, safety rules, transmit gate')
sv.note('STM32G0B1 on the always-on 3.3 V rail. It alone decides: 5 V on/off, CAN power, video mux (VID_SEL),\n'
        'video path vs passive bypass (VID_ACTIVE), and its half of the CAN transmit gate (TX_EN_SUP).\n'
        'Reverse gear -> VID_SEL=0 within 100 ms. Missed SMARC heartbeat on USART1 for 500 ms -> VID_SEL=0.\n'
        'Firmware pin map: USART1 PB6/PB7 (SMARC), USART2 PA2/PA3 (nRF9151), SPI1 PA5/6/7 (CAN), I2C2 PB10/11 (card).\n'
        'PA9/PA10 carry UCPD dead-battery pull-downs until firmware disables them; only used for outputs that idle low.')
sv.add(U('MCU_ST_STM32G0:STM32G0B1CBTx', 'STM32G0B1CBT6', 'Package_QFP:LQFP-48_7x7mm_P0.5mm', {
    'PC13': 'SMARC_RST_N', 'PC14': 'SUP_WAKE_N', 'PC15': 'SW12_DET_N',
    'VBAT': 'V3V3_AON', 'VREF+': 'V3V3_AON', 'VDD': 'V3V3_AON', 'VSS': 'GND',
    'PF0': 'NRF_DISABLE', 'PF1': 'LED_STATUS', 'PF2': 'SUP_NRST',
    'PA0': 'VBAT_ADC', 'PA1': 'SW12_ADC', 'PA2': 'SUP_TX_NRF', 'PA3': 'NRF_TX_SUP', 'PA4': 'V5_ADC',
    'PA5': 'CAN_SCK', 'PA6': 'CAN_MISO', 'PA7': 'CAN_MOSI',
    'PB0': 'CAN1_CS_N', 'PB1': 'CAN2_CS_N', 'PB2': 'CAN3_CS_N', 'PB12': 'CAN4_CS_N',
    'PB10': 'CARD_SCL', 'PB11': 'CARD_SDA',
    'PB13': 'CAN1_INT_N', 'PB14': 'CAN2_INT_N', 'PB15': 'CAN3_INT_N', 'PA8': 'CAN4_INT_N',
    'PA9/UCPD1_DBCC1': 'NRF_RESET', 'PC6': 'SUP_5V_OFF', 'PC7': 'EN_3V3M', 'PA10/UCPD1_DBCC2': 'NRF_WAKE',
    'PA9/PA11': 'CARD_INT_N', 'PA10/PA12': 'SMARC_SLEEP_N', 'PA13': 'SUP_SWDIO', 'PA14': 'SUP_SWCLK',
    'PA15': 'SMARC_PWRBTN_N', 'PD0': 'VID_SEL', 'PD1': 'VID_ACTIVE', 'PD2': 'VID_LOCK', 'PD3': 'CARD_RST_N',
    'PB3': 'TX_EN_SUP', 'PB4': 'CAN_PWR_EN', 'PB5': 'MEAS_EN', 'PB6': 'SUP_TX_SMARC', 'PB7': 'SMARC_TX_SUP',
    'PB8': 'NRF_GPIO_EN', 'PB9': 'EN_WWAN'}, 'C2847904', 'STM32G0B1CBT6', 'ST'))
cap_bank(sv, 'V3V3_AON', [('100nF', '0402', 3), ('4.7uF', '0603', 1)])
sv.add(C('C?', '100nF', 'SUP_NRST', 'GND'),
       Part('J?', 'Connector:Conn_ARM_SWD_TagConnect_TC2030-NL', 'SWD supervisor',
            'Connector:Tag-Connect_TC2030-IDC-NL_2x03_P1.27mm_Vertical',
            {'VCC': 'V3V3_AON', 'SWDIO': 'SUP_SWDIO', '~{RESET}': 'SUP_NRST', 'SWCLK': 'SUP_SWCLK',
             'GND': 'GND', 'SWO': None}, note='Pads only; no part placed'),
       Part('D?', 'Device:LED_Small', 'green', 'LED_SMD:LED_0603_1608Metric', {'2': 'LED_STATUS_R', '1': 'GND'},
            lcsc='C12624', mpn='KT-0603G', mfr='Hubei KENTO'),
       R('R?', '1k', 'LED_STATUS', 'LED_STATUS_R'),
       R('R?', '100k', 'VID_SEL', 'GND'), R('R?', '100k', 'VID_ACTIVE', 'GND'),   # stock display by default
       R('R?', '100k', 'TX_EN_SUP', 'GND'), R('R?', '100k', 'NRF_RESET', 'GND'), R('R?', '100k', 'NRF_DISABLE', 'GND'),
       R('R?', '4.7k', 'CARD_SCL', 'V3V3_AON'), R('R?', '4.7k', 'CARD_SDA', 'V3V3_AON'),
       R('R?', '10k', 'CARD_INT_N', 'V3V3_AON'), R('R?', '10k', 'VID_LOCK', 'GND'),
       R('R?', '10k', 'SMARC_TX_SUP', 'V3V3_AON'))

# =====================================================================================
# 3. CAN: four listen-only channels (same parts as Nova Light) + the transmit gate
# =====================================================================================
cn = sheet('can', 'CAN: four channels, listen-only by default, gated transmit')
cn.note('Every channel is the Nova Light circuit: MCP2518FD + CA-IF1051 + 40 MHz crystal + PESD1CAN.\n'
        'Transmit needs ALL of: the TX link fitted (SuperNova, the command bus only), the S-select link on TX_GATE_S,\n'
        'and the gate: TX_EN_SUP AND TX_EN_NRF, through a 74LVC1G123 one-shot that ends after ~2.2 s.\n'
        'Which bus is the command bus is decided in phase 0b; move the two 0R links to that channel.')
for ch in (1, 2, 3, 4):
    n = f'CAN{ch}'
    tx_fit = 'F' if ch == 1 else ''
    cn.add(U('Interface_CAN_LIN:MCP2517FD-xSL', 'MCP2518FD', 'Package_SO:SOIC-14_3.9x8.7mm_P1.27mm', {
        'TXCAN': f'{n}_TXCAN', 'RXCAN': f'{n}_RXD', 'CLKO/SOF': None, '~{INT}': f'{n}_INT_N',
        'OSC2': f'{n}_OSC2', 'OSC1': f'{n}_OSC1', 'VSS': 'GND', '~{INT1}/GPIO1': None,
        '~{INT0}/GPIO0/XSTBY': None, 'SCK': 'CAN_SCK', 'SDI': 'CAN_MOSI', 'SDO': 'CAN_MISO',
        '~{CS}': f'{n}_CS_N', 'VDD': 'V3V3_CAN'}, 'C626759', 'MCP2518FDT-H/SL', 'Microchip'),
        Part('Y?', 'Device:Crystal_GND24', '40MHz', 'Crystal:Crystal_SMD_3225-4Pin_3.2x2.5mm',
             {'1': f'{n}_OSC1', '3': f'{n}_OSC2', 'G': 'GND'}, lcsc='C18209102', mpn='K3A400000810', mfr='KYX'),
        C('C?', '10pF', f'{n}_OSC1', 'GND'), C('C?', '10pF', f'{n}_OSC2', 'GND'),
        C('C?', '100nF', 'V3V3_CAN', 'GND'),
        R('R?', '10k', f'{n}_CS_N', 'V3V3_CAN'), R('R?', '10k', f'{n}_INT_N', 'V3V3_CAN'),
        U('Interface_CAN_LIN:TJA1051T-3', 'CA-IF1051VS', 'Package_SO:SOIC-8_3.9x4.9mm_P1.27mm', {
            'TXD': f'{n}_TXD', 'GND': 'GND', 'VCC': 'V5_CAN', 'RXD': f'{n}_RXD', 'VIO': 'V3V3_CAN',
            'CANL': f'{n}_L', 'CANH': f'{n}_H', 'S': f'{n}_S'}, 'C5121952', 'CA-IF1051VS', 'Chipanalog',
          note='Pin-compatible with TJA1051T/3. S high = silent (receive only)'),
        C('C?', '100nF', 'V5_CAN', 'GND'), C('C?', '100nF', 'V3V3_CAN', 'GND'),
        R('R?', '0R', f'{n}_TXCAN', f'{n}_TXD', tx_fit, note='TX link: fit only on the command bus of a SuperNova'),
        R('R?', '10k', f'{n}_TXD', 'V3V3_CAN'),                       # recessive when the link is open
        R('R?', '0R', f'{n}_S', 'V3V3_CAN', 'SP' if ch == 1 else 'SPF', note='S strap: silent'),
        R('R?', '0R', f'{n}_S', 'TX_GATE_S', 'F' if ch == 1 else '', note='S strap: gated'),
        Part('D?', 'nova:PESD1CAN', 'PESD1CAN', 'Package_TO_SOT_SMD:SOT-23',
             {'1': f'{n}_L', '2': f'{n}_H', '3': 'GND'}, lcsc='C15771', mpn='PESD1CAN,215', mfr='Nexperia'))
# the gate (SuperNova)
cn.add(U('74xGxx:74LVC1G08', '74LVC1G08', 'Package_TO_SOT_SMD:SOT-23-5',
         {'1': 'TX_EN_SUP', '2': 'TX_EN_NRF', '4': 'TX_AND', 'GND': 'GND', 'VCC': 'V3V3_AON'},
         'C282347', '74LVC1G08GV,125', 'Nexperia', fit='F'),
       R('R?', '100k', 'TX_EN_NRF', 'GND'),
       U('74xGxx:74LVC1G123', '74LVC1G123', 'Package_SO:VSSOP-8_2.3x2mm_P0.5mm',
         {'~{A}': 'GND', 'B': 'TX_AND', '~{CLR}': 'TX_AND', 'Q': 'TX_PULSE', 'Cext': 'TX_CEXT',
          'RCext': 'TX_RCEXT', 'GND': 'GND', 'VCC': 'V3V3_AON'}, 'C352969', 'SN74LVC1G123DCUR', 'TI', fit='F',
         note='Q high for tw = Rext*Cext = 100k*22uF ~ 2.2 s after both enables rise; CLR drops it at once'),
       R('R?', '100k', 'V3V3_AON', 'TX_RCEXT', 'F'), C('C?', '22uF', 'TX_CEXT', 'TX_RCEXT', '0805', 'F'),
       U('74xGxx:74LVC1G04', '74LVC1G04', 'Package_TO_SOT_SMD:SOT-23-5',
         {'2': 'TX_PULSE', '4': 'TX_GATE_DRV', 'GND': 'GND', 'VCC': 'V3V3_AON'}, 'C7827', 'SN74LVC1G04DBVR', 'TI',
         fit='F'),
       R('R?', '10k', 'TX_GATE_DRV', 'TX_GATE_S', 'F'), R('R?', '100k', 'TX_GATE_S', 'V3V3_CAN'))
cap_bank(cn, 'V3V3_AON', [('100nF', '0402', 3)], 'F')

# =====================================================================================
# 4. Harness: car CAN in, Nova Light out
# =====================================================================================
hn = sheet('harness', 'Car harness in, Nova Light pass-through out')
hn.note('Same 11-pin JST GH as Nova Light J5, same pin-out (light/design-v0.1.md section 7.1): 1 = 12V (OBD 16),\n'
        '2 = GND (OBD 4), 3 = GND (OBD 5), 4-11 = CAN1..4 H/L. All pins pass straight from J2 to J3, so the Light\n'
        'sees exactly what it saw before. The board takes no power from this harness.\n'
        'Route CANx_H/L as 120-ohm pairs straight through; the transceiver taps must be stubs under 30 mm.')
hp = {'1': 'HARN_12V', '2': 'GND', '3': 'GND', '4': 'CAN1_H', '5': 'CAN1_L', '6': 'CAN2_H', '7': 'CAN2_L',
      '8': 'CAN3_H', '9': 'CAN3_L', '10': 'CAN4_H', '11': 'CAN4_L', 'MP': 'GND'}
for ref, name, fit in (('J2', 'Car harness', 'SPF'), ('J3', 'To Nova Light', 'SP')):
    hn.add(Part(ref, 'Connector_Generic_MountingPin:Conn_01x11_MountingPin', name,
                'Connector_JST:JST_GH_SM11B-GHS-TB_1x11-1MP_P1.25mm_Horizontal', hp,
                lcsc='C595172', mpn='SM11B-GHS-TB(LF)(SN)', mfr='JST', fit=fit))

# =====================================================================================
# 5. SMARC module
# =====================================================================================
sm = sheet('smarc', 'SMARC 2.1 compute module')
sm.note('Any SMARC 2.1 module with dual-channel LVDS, 4x USB 2.0, Wi-Fi/BT and Android (target: Rockchip RK3568, 4 GB).\n'
        'Module I/O is 1.8 V. POWER_BTN#, RESET_IN#, SLEEP# tolerate 1.8-5 V and are driven open-drain by the\n'
        'supervisor. UARTs cross to 3.3 V through the TXS0108E. BOOT_SEL all open = boot from module eMMC.\n'
        'FORCE_RECOV# button = USB recovery flashing through the USB-C port (SMARC USB3, S68/S69).')
smarc = {r['pin']: r for r in csv.DictReader(open(os.path.join(HERE, '..', 'lib', 'smarc_pinout.csv')))}
spins = {}
for pin, r in smarc.items():
    sig = r['signal']
    if r['type'] == 'gnd':
        spins[pin] = 'GND'
    elif sig == 'VDD_IN':
        spins[pin] = 'V5'
    else:
        spins[pin] = None
spins.update({
    # USB-C service port on SMARC USB3 (S68/S69, OTG-capable, VBUS detect S37): the Geniatech SOM-3568-SMARC
    # has its OTG port (adb, Rockchip recovery flashing) there; its USB0 (P60/P61) is host-only.
    'S68': 'USB0_P', 'S69': 'USB0_N', 'S37': 'USB0_VBUS_DET',
    'P65': 'WWAN_USB_P', 'P66': 'WWAN_USB_N', 'P69': 'USB_VID_P', 'P70': 'USB_VID_N',
    'P108': 'M2_FCPO_N', 'P109': 'M2_RESET', 'P110': 'M2_WDIS_N', 'P111': 'M2_WAKE_N',
    'P123': 'SMARC_BOOT0_N', 'P127': 'SMARC_RST_N', 'P128': 'SMARC_PWRBTN_N',
    'P129': 'SMARC_SER0_TX', 'P130': 'SMARC_SER0_RX', 'P134': 'SMARC_SER1_TX', 'P135': 'SMARC_SER1_RX',
    'P136': 'SMARC_SER2_TX', 'P137': 'SMARC_SER2_RX',
    'S108': 'LVDS1_CK_P', 'S109': 'LVDS1_CK_N', 'S111': 'LVDS1_0_P', 'S112': 'LVDS1_0_N',
    'S114': 'LVDS1_1_P', 'S115': 'LVDS1_1_N', 'S117': 'LVDS1_2_P', 'S118': 'LVDS1_2_N',
    'S120': 'LVDS1_3_P', 'S121': 'LVDS1_3_N',
    # LCD1 control pins for the second video card (J13, sheet 12), as LCD0's go to J11
    'S107': 'LCD1_BKLT_EN', 'S116': 'LCD1_VDD_EN', 'S122': 'LCD1_BKLT_PWM',
    'S125': 'LVDS0_0_P', 'S126': 'LVDS0_0_N', 'S128': 'LVDS0_1_P', 'S129': 'LVDS0_1_N',
    'S131': 'LVDS0_2_P', 'S132': 'LVDS0_2_N', 'S134': 'LVDS0_CK_P', 'S135': 'LVDS0_CK_N',
    'S137': 'LVDS0_3_P', 'S138': 'LVDS0_3_N',
    'S127': 'LCD0_BKLT_EN', 'S133': 'LCD0_VDD_EN', 'S141': 'LCD0_BKLT_PWM',
    'S149': 'SMARC_SLEEP_N', 'S155': 'SMARC_RECOV_N',
    # expansion connector (sheet 10): the last free USB 2.0 port, SER3 and the general-purpose I2C bus.
    # Since J13 (sheet 12) USB0 feeds the hub U1205: port 1 -> fingers (EXP_USB), port 2 -> J13 (USB_VID2)
    'P60': 'HUB_USB_P', 'P61': 'HUB_USB_N', 'P140': 'SMARC_SER3_TX', 'P141': 'SMARC_SER3_RX',
    'S48': 'SMARC_I2C_GP_CK', 'S49': 'SMARC_I2C_GP_DAT',
    # MIPI CSI-2 input (sheet 13): the 4-lane CSI RX of the Geniatech SOM-3568-SMARC (SMARC CSI1 pins) from card 1's
    # DS90UB940N-Q1 (J11 even pins). Card 2 (J13) has no CSI lanes to go to: see the sheet 13 note.
    'P3': 'CSI_CK_P', 'P4': 'CSI_CK_N', 'P7': 'CSI_0_P', 'P8': 'CSI_0_N', 'P10': 'CSI_1_P', 'P11': 'CSI_1_N',
    'P13': 'CSI_2_P', 'P14': 'CSI_2_N', 'P16': 'CSI_3_P', 'P17': 'CSI_3_N'})
sm.add(Part('J4', 'nova:SMARC_MXM3', 'SMARC 2.1', 'nova:SMARC_MXM3_Foxconn_AS0B826-S43B', spins,
            lcsc='C5743964', mpn='AS0B826-S43B-7H', mfr='Foxconn', note='1.5 mm stack: no top-side parts under the module'))
for i in range(4):
    sm.add(Part(f'H{i + 1}', 'Mechanical:MountingHole_Pad', 'SMARC standoff M2.5', 'nova:SMT_Nut_M2.5_SMTSO2515',
                {'1': 'GND'}, lcsc='C2915629', mpn='SMTSO2515CTJ', mfr='Sinhoo'))
cap_bank(sm, 'V5', [('22uF', '0805', 4), ('100nF', '0402', 4)])
sm.add(U('Logic_LevelTranslator:TXS0108EPW', 'TXS0108E', 'Package_SO:TSSOP-20_4.4x6.5mm_P0.65mm', {
    'VCCA': 'V1V8', 'VCCB': 'V3V3_AON', 'OE': 'V1V8', 'GND': 'GND',
    'A1': 'SMARC_SER0_TX', 'B1': 'SMARC_TX_SUP', 'A2': 'SMARC_SER0_RX', 'B2': 'SUP_TX_SMARC',
    'A3': 'SMARC_SER2_TX', 'B3': 'NRF_CON_RX', 'A4': 'SMARC_SER2_RX', 'B4': 'NRF_CON_TX',
    'A5': None, 'B5': None, 'A6': None, 'B6': None, 'A7': None, 'B7': None, 'A8': None, 'B8': None},
    'C17206', 'TXS0108EPWR', 'TI'),
    C('C?', '100nF', 'V1V8', 'GND'), C('C?', '100nF', 'V3V3_AON', 'GND'),
    R('R?', '0R', 'SMARC_BOOT0_N', 'GND', '', note='Fit to change boot source'),
    Part('SW?', 'Switch:SW_Push', 'RECOVERY', 'Button_Switch_SMD:SW_Push_1P1T_XKB_TS-1187A',
         {'1': 'SMARC_RECOV_N', '2': 'GND'}, lcsc='C318884', mpn='TS-1187A-B-A-B', mfr='XKB'),
    Part('J?', 'Connector_Generic:Conn_01x03', 'Android console 1.8V',
         'Connector_PinHeader_1.27mm:PinHeader_1x03_P1.27mm_Vertical',
         {'1': 'SMARC_SER1_TX', '2': 'SMARC_SER1_RX', '3': 'GND'}, fit='', note='Pads only'))

# =====================================================================================
# 6. USB-C service port (SMARC USB0: adb, flashing)
# =====================================================================================
ub = sheet('usb', 'USB-C service port')
ub.add(Part('J5', 'Connector:USB_C_Receptacle_USB2.0_16P', 'USB-C service',
            'Connector_USB:USB_C_Receptacle_HRO_TYPE-C-31-M-12',
            {'GND': 'GND', 'VBUS': 'USBC_VBUS', 'CC1': 'USBC_CC1', 'CC2': 'USBC_CC2', 'D+': 'SVC_USB_P',
             'D-': 'SVC_USB_N', 'SBU1': None, 'SBU2': None, 'SHIELD': 'GND'},
            lcsc='C165948', mpn='TYPE-C-31-M-12', mfr='Korean Hroparts'),
       R('R?', '5.1k', 'USBC_CC1', 'GND'), R('R?', '5.1k', 'USBC_CC2', 'GND'),   # device (UFP)
       Part('U?', 'Power_Protection:USBLC6-2SC6', 'USBLC6-2SC6', 'Package_TO_SOT_SMD:SOT-23-6',
            {'I/O1': 'SVC_USB_P', 'I/O2': 'SVC_USB_N', 'GND': 'GND', 'VBUS': 'USBC_VBUS'},
            lcsc='C7519', mpn='USBLC6-2SC6', mfr='ST'),
       R('R?', '1k', 'USBC_VBUS', 'SVC_VBUS_R'), C('C?', '100nF', 'USBC_VBUS', 'GND'))
ub.note('Service port only: VBUS from the laptop is sensed, never connected to the board 5 V.\n'
        'Since 2026-12-02 the SMARC OTG port reaches J5 through the USB switch U1301 (sheet 13), which selects J5 by\n'
        'default (S low), so recovery flashing always works. VBUS detect goes through D1301 (OR with the car port).')

# =====================================================================================
# 7. M.2 Key B: LTE Cat-4 (Quectel EM05-G), Quasar and SuperNova
# =====================================================================================
m2 = sheet('wwan', 'M.2 Key B LTE Cat-4 modem (Quasar, SuperNova)')
m2.note('Quectel EM05-G (M.2 3042, USB 2.0). Card is fitted at final assembly, not by JLC.\n'
        'FULL_CARD_POWER_OFF# accepts 1.19-4.4 V high: driven straight from SMARC GPIO0 (1.8 V).\n'
        'RESET# is a 1.8 V input that must never see 3.3 V push-pull: open-collector NPN, 150-460 ms pulse.\n'
        'Antennas (main, diversity, GNSS) plug onto the card itself.')
mrows = list(csv.DictReader(open(os.path.join(HERE, '..', 'lib', 'm2_keyb_pinout.csv'))))
m2pins = {}
for r in mrows:
    p = int(r['pin'])
    if 12 <= p <= 19:
        continue
    sig = r['signal']
    m2pins[str(p)] = 'V3V3_WWAN' if sig == '3.3V' else ('GND' if sig == 'GND' else None)
m2pins.update({'6': 'M2_FCPO_N', '7': 'WWAN_USB_P', '9': 'WWAN_USB_N', '8': 'M2_WDIS_N',
               '10': 'M2_LED_N', '23': 'M2_WAKE_N', '26': 'M2_WDIS2_N', '30': 'M2_SIM_RST_M',
               '32': 'M2_SIM_CLK_M', '34': 'M2_SIM_IO_M', '36': 'M2_SIM_VDD', '67': 'M2_RESET_N',
               'MP': 'GND'})
m2.add(Part('J6', 'nova:M2_KEYB', 'M.2 Key B', 'nova:M.2_KeyB_LOTES_APCI0078-P002A', m2pins,
            lcsc='C841648', mpn='APCI0078-P002A', mfr='LOTES', fit='PF'),
       Part('H5', 'Mechanical:MountingHole_Pad', 'M.2 42mm nut', 'nova:SMT_Nut_M2_SMTSO2015',
            {'1': 'GND'}, lcsc='C2916320', mpn='SMTSO2015CTJ', mfr='Sinhoo', fit='PF'),
       Part('C?', 'Device:C_Polarized_Small', '220uF/6.3V', 'Capacitor_Tantalum_SMD:CP_EIA-3528-21_Kemet-B',
            {'1': 'V3V3_WWAN', '2': 'GND'}, lcsc='C79111', mpn='6TPE220MAZB', mfr='Panasonic', fit='PF',
            note='Polymer, 35 mOhm: holds up the 2 A transmit bursts'),
       Part('D?', 'Device:D_TVS', 'SMF5.0A', 'Diode_SMD:D_SOD-123F', {'1': 'GND', '2': 'V3V3_WWAN'},
            lcsc='C193402', mpn='SMF5.0A', mfr='MDD', fit='PF'))
cap_bank(m2, 'V3V3_WWAN', [('1uF', '0402', 1), ('100nF', '0402', 1), ('33pF', '0402', 1), ('10pF', '0402', 1)], 'PF')
m2.add(R('R?', '10k', 'M2_WDIS_N', 'V1V8', 'PF'), R('R?', '10k', 'M2_WDIS2_N', 'V1V8', 'PF'),
       R('R?', '10k', 'M2_WAKE_N', 'V1V8', 'PF'),
       Part('Q?', 'Transistor_BJT:MMBT3904', 'MMBT3904', 'Package_TO_SOT_SMD:SOT-23',
            {'B': 'M2_RESET_B', 'E': 'GND', 'C': 'M2_RESET_N'}, lcsc='C20526', mpn='MMBT3904', mfr='CJ', fit='PF'),
       R('R?', '10k', 'M2_RESET', 'M2_RESET_B', 'PF'), R('R?', '100k', 'M2_RESET_B', 'GND', 'PF'),
       Part('D?', 'Device:LED_Small', 'green LTE', 'LED_SMD:LED_0603_1608Metric', {'1': 'M2_LED_N', '2': 'M2_LED_A'},
            lcsc='C12624', mpn='KT-0603G', mfr='Hubei KENTO', fit='PF'),
       R('R?', '1k', 'V3V3_WWAN', 'M2_LED_A', 'PF'))
for sig in ('RST', 'CLK', 'IO'):
    m2.add(R('R?', '22R', f'M2_SIM_{sig}_M', f'M2_SIM_{sig}', 'PF'))
m2.add(Part('J7', 'Connector:SIM_Card_Shielded', 'Nano-SIM (LTE)', 'Connector_Card:nanoSIM_GCT_SIM8060-6-0-14-00',
            {'VCC': 'M2_SIM_VDD', 'RST': 'M2_SIM_RST', 'CLK': 'M2_SIM_CLK', 'GND': 'GND', 'VPP': None,
             'I/O': 'M2_SIM_IO', 'SH': 'GND'}, lcsc='C6296715', mpn='SIM8060-6-0-14-00-A', mfr='GCT', fit='PF'),
       Part('U?', 'Power_Protection:TPD4E05U06DQA', 'TPD4E05U06', 'Package_SON:USON-10_2.5x1.0mm_P0.5mm',
            {'D1+': 'M2_SIM_RST', 'D1-': 'M2_SIM_CLK', 'D2+': 'M2_SIM_IO', 'D2-': 'M2_SIM_VDD', 'GND': 'GND'},
            lcsc='C138714', mpn='TPD4E05U06DQAR', mfr='TI', fit='PF'),
       C('C?', '100nF', 'M2_SIM_VDD', 'GND', fit='PF'))

# =====================================================================================
# 8. nRF9151: the Nova Light radio, SuperNova only
# =====================================================================================
nr = sheet('nrf9151', 'nRF9151 LTE-M + GNSS (SuperNova)')
nr.note('Same radio as Nova Light; runs the Light firmware with CAN frames arriving from the supervisor on UART1\n'
        'instead of SPI. VDD from the always-on 5 V through a 22 ohm ferrite (HDG Table 1). VDD_GPIO = 3.3 V,\n'
        'switched on by the supervisor at least 6 ms after VDD and ENABLE (HDG sequencing rule).\n'
        'LTE pi-match fitted 0R/DNP; tune with a VNA on the chosen antenna. GNSS uses an active antenna,\n'
        'biased only while COEX0 (GNSS active) is high.\n'
        'VALUES FROM NORDIC HTML DOCS (PDF unreachable): check against the PS PDF and HDG before ordering.')
nr.add(U('MCU_Nordic:nRF9151-LAxx', 'nRF9151-LACA', 'Package_LGA:Nordic_nRF9151-LAxx_LGA-80-33EP_12.1x11.1mm_P0.5mm', {
    'GND': 'GND', 'VDD': 'NRF_VDD', 'VDD_GPIO': 'NRF_VIO', 'DEC0': 'NRF_DEC0', 'ENABLE': 'NRF_ENABLE',
    '~{RESET}': 'NRF_NRST_PIN', 'SWDIO': 'NRF_SWDIO', 'SWDCLK': 'NRF_SWDCLK',
    'SIM_RST': 'NRF_SIM_RST', 'SIM_IO': 'NRF_SIM_IO', 'SIM_CLK': 'NRF_SIM_CLK', 'SIM_1V8': 'NRF_SIM_VDD',
    'ANT': 'NRF_ANT', 'GPS': 'NRF_GPS', 'AUX': None, 'VIO': None,
    'P0.28': 'SUP_TX_NRF_R', 'P0.29': 'NRF_TX_SUP', 'P0.26': 'NRF_CON_RX', 'P0.27': 'NRF_CON_TX',
    'P0.10': 'TX_EN_NRF', 'P0.11': 'NRF_WAKE_R',
    'COEX0': 'NRF_COEX0', 'COEX1': 'NRF_COEX1', 'COEX2': 'NRF_COEX2',
    'MAGPIO0': None, 'MAGPIO1': None, 'MAGPIO2': None, 'SDATA': None, 'SCLK': None,
    'AIN7/P0.20': None, 'TRACECLK/P0.21': None, 'TRACEDATA0/P0.22': None, 'TRACEDATA1/P0.23': None,
    'TRACEDATA2/P0.24': None, 'TRACEDATA3/P0.25': None, 'P0.30': None, 'P0.31': None,
    'P0.00': None, 'P0.01': None, 'P0.02': None, 'P0.03': None, 'P0.04': None, 'P0.05': None,
    'P0.06': None, 'P0.07': None, 'P0.08': None, 'P0.09': None, 'P0.12': None,
    'AIN0/P0.13': None, 'AIN1/P0.14': None, 'AIN2/P0.15': None, 'AIN3/P0.16': None,
    'AIN4/P0.17': None, 'AIN5/P0.18': None, 'AIN6/P0.19': None},
    'C22397843', 'NRF9151-LACA-R7', 'Nordic', fit='F', note='Not stocked at LCSC: Global Sourcing or consign. X-ray.'))
nr.add(Part('FB?', 'Device:FerriteBead_Small', '22R@100MHz', 'Inductor_SMD:L_0603_1608Metric',
            {'1': 'V5_AON', '2': 'NRF_VDD'}, lcsc='C710389', mpn='BLM18SD220SN1D', mfr='Murata', fit='F'),
       C('C?', '47uF', 'NRF_VDD', 'GND', '0805', 'F'), C('C?', '10uF', 'NRF_VDD', 'GND', '0603', 'F'),
       C('C?', '4.7uF', 'NRF_VIO', 'GND', '0603', 'F'), C('C?', '100nF', 'NRF_VIO', 'GND', fit='F'),
       C('C?', '4.7uF', 'NRF_DEC0', 'GND', '0603', 'F'))
load_switch(nr, 'NIO', 'V3V3_AON', 'NRF_VIO', 'NRF_GPIO_EN', 'F')
# ENABLE: high >= 0.89*VDD (4.45 V at 5 V VDD), so pulled up to VDD; supervisor can only pull it low
nr.add(R('R?', '10k', 'NRF_VDD', 'NRF_ENABLE', 'F'), C('C?', '10nF', 'NRF_ENABLE', 'GND', fit='F'),
       NFET('Q?', 'NRF_DISABLE', 'NRF_ENABLE', 'GND', 'F'),
       R('R?', '1k', 'NRF_NRST_PIN', 'NRF_RESET_N', 'F'), C('C?', '100nF', 'NRF_RESET_N', 'GND', fit='F'),
       NFET('Q?', 'NRF_RESET', 'NRF_RESET_N', 'GND', 'F'),
       Part('J?', 'Connector:Conn_ARM_SWD_TagConnect_TC2030-NL', 'SWD nRF9151',
            'Connector:Tag-Connect_TC2030-IDC-NL_2x03_P1.27mm_Vertical',
            {'VCC': 'NRF_VIO', 'SWDIO': 'NRF_SWDIO', '~{RESET}': 'NRF_RESET_N', 'SWCLK': 'NRF_SWDCLK',
             'GND': 'GND', 'SWO': None}, fit='F', note='Pads only'),
       # supervisor -> nRF lines get 1k so an unpowered VDD_GPIO is not back-fed hard
       R('R?', '1k', 'SUP_TX_NRF', 'SUP_TX_NRF_R', 'F'), R('R?', '1k', 'NRF_WAKE', 'NRF_WAKE_R', 'F'),
       R('R?', '100k', 'NRF_COEX0', 'GND', 'F'), R('R?', '100k', 'NRF_COEX1', 'GND', 'F'),
       R('R?', '100k', 'NRF_COEX2', 'GND', 'F'), R('R?', '100k', 'NRF_TX_SUP', 'V3V3_AON', 'F'))
# LTE antenna: pi network (series 0R, shunts DNP) to U.FL
nr.add(C('C?', '10pF', 'NRF_ANT', 'GND', fit='', note='Pi shunt 1, tune'),
       R('R?', '0R', 'NRF_ANT', 'NRF_ANT_M', 'F', note='Pi series, tune'),
       C('C?', '10pF', 'NRF_ANT_M', 'GND', fit='', note='Pi shunt 2, tune'),
       Part('J8', 'Connector:Conn_Coaxial', 'LTE-M antenna', 'Connector_Coaxial:U.FL_Hirose_U.FL-R-SMT-1_Vertical',
            {'In': 'NRF_ANT_M', 'Ext': 'GND'}, lcsc='C88374', mpn='U.FL-R-SMT-1(80)', mfr='Hirose', fit='F'))
# GNSS: active antenna with 3.3 V bias switched by COEX0
nr.add(C('C?', '33pF', 'NRF_GPS', 'GNSS_RF', fit='F', note='DC block: nRF GPS pin is DC-grounded'),
       Part('L?', 'Device:L_Small', '22nH', 'Inductor_SMD:L_0402_1005Metric', {'1': 'GNSS_RF', '2': 'GNSS_BIAS_R'},
            lcsc='C12670', mpn='LQG15HS22NJ02D', mfr='Murata', fit='F',
            note='RF choke for antenna bias; SRF 1.9 GHz, above GPS L1 (1.575 GHz)'),
       R('R?', '10R', 'GNSS_BIAS_R', 'GNSS_BIAS', 'F'), C('C?', '100nF', 'GNSS_BIAS', 'GND', fit='F'),
       Part('J9', 'Connector:Conn_Coaxial', 'GNSS antenna', 'Connector_Coaxial:U.FL_Hirose_U.FL-R-SMT-1_Vertical',
            {'In': 'GNSS_RF', 'Ext': 'GND'}, lcsc='C88374', mpn='U.FL-R-SMT-1(80)', mfr='Hirose', fit='F'))
load_switch(nr, 'GPS', 'V3V3_AON', 'GNSS_BIAS', 'NRF_COEX0', 'F')
# SIM (1.8 V class C only)
nr.add(Part('J10', 'Connector:SIM_Card_Shielded', 'Nano-SIM (LTE-M)', 'Connector_Card:nanoSIM_GCT_SIM8060-6-0-14-00',
            {'VCC': 'NRF_SIM_VDD', 'RST': 'NRF_SIM_RST', 'CLK': 'NRF_SIM_CLK', 'GND': 'GND', 'VPP': None,
             'I/O': 'NRF_SIM_IO', 'SH': 'GND'}, lcsc='C6296715', mpn='SIM8060-6-0-14-00-A', mfr='GCT', fit='F'),
       Part('U?', 'Power_Protection:TPD4E05U06DQA', 'TPD4E05U06', 'Package_SON:USON-10_2.5x1.0mm_P0.5mm',
            {'D1+': 'NRF_SIM_RST', 'D1-': 'NRF_SIM_CLK', 'D2+': 'NRF_SIM_IO', 'D2-': 'NRF_SIM_VDD', 'GND': 'GND'},
            lcsc='C138714', mpn='TPD4E05U06DQAR', mfr='TI', fit='F'),
       C('C?', '100nF', 'NRF_SIM_VDD', 'GND', fit='F'))

# =====================================================================================
# 9. Video card connector
# =====================================================================================
vd = sheet('video', 'Video card connector')
vd.note('Hirose DF40 80-pin plug to the video card (FPD-Link III serdes, relays for the passive bypass, and the\n'
        'display wake line on cable #28: the card listens to it and, while Nova has the screen, holds it at 12 V).\n'
        'VID_ACTIVE low or card unpowered = passive bypass: ICC drives the display directly (factory behaviour).\n'
        'VID_SEL: 0 = ICC picture, 1 = Nova picture. Touch reaches the SMARC as USB HID on USB_VID.\n'
        'Route LVDS and USB as 100/90-ohm pairs; DF40 pins are rated 0.3 A each.\n'
        'Pin n of J11 mates pin n of the card\'s J1: tools/matecheck.py compares the two boards pad by pad (fab.py runs it).')
vd.note('Display wake supply for cable #28 (docs/nova-design.md 4.4). The card asks with WAKE_ON (pin 78, 3.3 V logic,\n'
        'high only while its relays are energised AND its MCU enables it; 100k pull-down here, so no card = off).\n'
        'U901 TPS1H000-Q1 switches V12_SW (the protected switched 12 V) to WAKE_12V (pin 77). Current limit\n'
        '0.8 V x 600 / 3.3k = 145 mA (116-176 mA), so the 0.3 A connector pin and the wire are safe in a short to ground;\n'
        'DELAY pulled up = auto-retry (40 ms on, 1 s off) while the fault lasts. DIAG_EN low: no diagnostics, full\n'
        'protection. The card adds the series Schottky and the TVS at its J4. Pins 75/79 beside pin 77 are GND.\n'
        'Load assumed <= 100 mA [verify on a bench display].\n'
        'Voltage rating: U901 is the lowest-rated part on V12_SW (40 V operating, 42 V for 400 ms). D101 (SMCJ28CA)\n'
        'starts to conduct at 31-34 V and reaches its 45 V clamp only at 33 A (short surges). In a suppressed load dump\n'
        '(35 V class, ISO 16750-2 test B) the rail stays near 35 V: inside the rating, the same basis as the 35 V bulk\n'
        'capacitor C104. An unsuppressed load dump (87 V class) is outside what this board is built for. A 24 V TVS\n'
        'would not help: it would conduct through the whole of a 35 V load dump and through a 24 V jump start.\n'
        'WAKE_12V is in net class Wake12V (0.15 mm clearance, like V12_SW); the DF40 pads themselves are 0.17 mm apart.')
vodd = ['GND', 'LVDS0_0_P', 'LVDS0_0_N', 'GND', 'LVDS0_1_P', 'LVDS0_1_N', 'GND', 'LVDS0_2_P', 'LVDS0_2_N', 'GND',
        'LVDS0_CK_P', 'LVDS0_CK_N', 'GND', 'LVDS0_3_P', 'LVDS0_3_N', 'GND', 'USB_VID_P', 'USB_VID_N', 'GND',
        'V5', 'V5', 'V5', 'GND', 'V3V3M', 'V3V3M', 'GND', 'VID_SEL', 'VID_ACTIVE', 'VID_LOCK', 'CARD_RST_N',
        'CARD_INT_N', 'CARD1_SCL', 'CARD1_SDA', 'GND', 'LCD0_VDD_EN', 'LCD0_BKLT_EN', 'LCD0_BKLT_PWM', 'GND',
        'WAKE_12V', 'GND']
# Even pins 3-29 carried LVDS1 until 2026-12-02; the card never used them (its DSI1 inputs are open) and LCD1/DSI1
# now goes to the second card position J13 (sheet 12).
veven = ['GND', None, None, 'GND', None, None, 'GND', None, None, 'GND',
         None, None, 'GND', None, None, 'GND', 'GND', 'GND', 'GND',
         'V5', 'V5', 'V5', 'GND', 'V3V3M', 'V3V3M', 'GND', None, None, None, None, None, None, None, 'GND',
         None, None, None, 'GND', 'WAKE_ON', 'GND']
# 2026-12-02: J11 even pins 4-30 carry the card's MIPI CSI-2 output (DS90UB940N-Q1 CSI0) to the SMARC CSI input,
# one pair between each two ground pins, in the order of the SMARC P row: CLK 4/6, D0 10/12, D1 16/18, D2 22/24,
# D3 28/30 (P on the lower pin). J13 keeps these pins open (veven2 is built from veven, not veven1).
veven1 = list(veven)
for pin, net in ((4, 'CSI_CK_P'), (6, 'CSI_CK_N'), (10, 'CSI_0_P'), (12, 'CSI_0_N'), (16, 'CSI_1_P'), (18, 'CSI_1_N'),
                 (22, 'CSI_2_P'), (24, 'CSI_2_N'), (28, 'CSI_3_P'), (30, 'CSI_3_N')):
    veven1[pin // 2 - 1] = net
vp = {}
for i in range(40):
    vp[str(2 * i + 1)] = vodd[i]
    vp[str(2 * i + 2)] = veven1[i]
vd.add(Part('J11', 'Connector_Generic:Conn_02x40_Odd_Even', 'Video card', 'Connector_Hirose_DF40:Hirose_DF40C-80DP-0.4V_2x40-1MP_P0.4mm',
            vp, lcsc='C294544', mpn='DF40C-80DP-0.4V(51)', mfr='Hirose'))
cap_bank(vd, 'V5', [('10uF', '0603', 1), ('100nF', '0402', 1)])
cap_bank(vd, 'V3V3M', [('10uF', '0603', 1), ('100nF', '0402', 1)])
# Display wake supply (cable #28) for the video card: current-limited high-side switch on the switched 12 V.
# Added after every other part on this sheet so the earlier references keep their numbers.
vd.add(U('nova:TPS1H000', 'TPS1H000-Q1',
         'Package_SO:Texas_DGN0008D_VSSOP-8-1EP_3x3mm_P0.65mm_EP2x2.94mm_Mask1.57x1.89mm',
         {'IN': 'WAKE_ON', 'DIAG_EN': 'GND', 'FAULT': None, 'CL': 'WAKE_CL', 'DELAY': 'WAKE_DLY', 'GND': 'GND',
          'OUT': 'WAKE_12V', 'VS': 'V12_SW', 'PAD': 'GND'},
         'C2653764', 'TPS1H000AQDGNRQ1', 'TI', note='40 V, 1 ohm high-side switch, adjustable current limit'),
       R('R?', '3.3k', 'WAKE_CL', 'GND', note='Current limit 145 mA'),
       R('R?', '100k', 'V12_SW', 'WAKE_DLY', note='DELAY pulled up: auto-retry'),
       R('R?', '100k', 'WAKE_ON', 'GND'),
       C('C?', '100nF', 'V12_SW', 'GND', '0603'))

# =====================================================================================
# 10. Expansion connector: gold fingers on the top edge for add-on boards (SuperNova)
# =====================================================================================
# New sheet after the video sheet, so no earlier reference changes its number.
ex = sheet('expansion', 'Expansion connector (gold fingers). NOT PCI Express')
ex.note('THE PINOUT IS NOT PCI EXPRESS. Only the shape is (PCIe x4 card edge, 2 x 32 contacts, 1.0 mm pitch, key between\n'
        '11 and 12). Never plug a PC card into an add-on socket or this board into a PC slot: 12 V lands on the wrong contacts.\n'
        'B row = top side, A row = bottom side. The Nova Core carries the fingers (J12), the add-on carries the socket.\n'
        'Contacts: B1 B2 B3 A2 A3 = EXP_12V. B5 B6 A5 A6 = EXP_5V. B8 A8 = EXP_3V3. B10 = V3V3_EXP (small always-on 3.3 V).\n'
        'A13/A14 = USB 2.0 N/P (SMARC USB0, host). B16/B17 = UART TX/RX (SMARC SER3). B19/B20 = I2C SCL/SDA (SMARC I2C_GP).\n'
        'B22/B23 = management SCL/SDA (ID EEPROM 24C02 at 0x50). B24 = INT#. B25 = RST#. B31 = PRSNT# (short pad).\n'
        'A1 = GND (short pad). 16 contacts reserved, no copper. Every other contact = GND.')
ex.note('Safety rule: no car CAN, no CAN transmit enable, no video control, no reset, power or debug line of this board is\n'
        'on the connector. An add-on can only ask Android (USB, UART, I2C). The supervisor alone switches the four rails,\n'
        'through U1001 (TCA9539 at 0x74 on its I2C2 bus, always-on 3.3 V). The add-on has NO wire to that bus: its ID EEPROM\n'
        'is read by bit-banging two expander pins (EXP_MGMT_SCL/SDA), so an add-on cannot switch its own rails on or talk\n'
        'to the video card. U1001 RESET = SUP_NRST: a supervisor reset or watchdog bite drops every rail.\n'
        'Hardware interlock: each enable passes 10k and is clamped to ground by a 2N7002 whose gate is EXP_PRSNT_N\n'
        '(10k pull-up to V3V3_AON). The expander only reads that node through 100k (R1033), so a wrongly driven\n'
        'pin P00 leaves at least 3.0 V on the gates. No add-on seated = no rail, whatever the firmware says.\n'
        'The add-on joins B31 to A1 (0.33 mA flows in that loop while it is seated).')
ex.note('Limits as fitted (one resistor each; raise only after the 5 V budget is measured and F1 hot derating and the\n'
        'RF22 tap fuse are known): EXP_12V 1.0 A (U1002 TPS1H200A-Q1, 0.8 V x 2500 / 2k, +/-15 %, latches off after about\n'
        '3.6 ms in limit: 0.4 ms + 10 nF x 1.45 V / 4.5 uA; toggle the enable to retry). EXP_5V 0.52 A (U1003 TPS2553,\n'
        '51.1k; 49.9k = 475-565 mA in the datasheet). EXP_3V3 about 0.27 A (U1004 TPS2553, 100k). V3V3_EXP 50 mA budget\n'
        '(U1005 XC6206 behind a load switch from V5_AON; a short there cannot pull down V3V3_AON).\n'
        'Every EXP rail is an OUTPUT only: D1001 (SS34) blocks an add-on that has its own 12 V, D1002 (B5819W, before the\n'
        'regulator so the output stays 3.3 V) blocks back-feed into V5_AON, the TPS2553 blocks reverse current when off\n'
        '(1 uA) and trips at +135 mV when on. EXP_12V is the raw switched car supply minus about 0.5 V: up to 35 V in a\n'
        'load dump. Add-on rules: 12 V input rated 40 V with its own TVS; input capacitance at most 100 uF on 12 V,\n'
        '47 uF on 5 V, 10 uF on 3.3 V; never drive a pin while its rail is off; pull-up on RST# 10k to EXP_3V3.')
ex.note('Signals die with the add-on rail: U1006 (PCA9306, I2C) and U1007/U1008 (SN74LVC1T45, UART) sit between the\n'
        '1.8 V module pins and EXP_3V3 (ports high-impedance when either supply is off). U501 is not used for this.\n'
        'On the Android I2C bus addresses 0x50 and 0x57 are taken by SMARC EEPROMs: add-ons keep off them.\n'
        'ESD: three TPD4E05U06 behind the fingers (no diode to a supply rail). 100R in the slow lines, 22R in both I2C buses.\n'
        'The USB pair runs on the bottom side; its ESD part U1009 is on top and hangs on two via stubs (1.6 mm).\n'
        'Unused expander pins P12..P17 are tied to GND: firmware must leave them as inputs.')
ex.add(Part('J12', 'nova:EXP_FINGERS', 'Expansion fingers', 'nova:Expansion_GoldFingers_2x32_P1.0mm',
            {k: v[1] for k, v in customsym.EXP_PINS.items()}, fit='',
            note='Board copper, no part. ENIG + gold fingers + 30 degree bevel. NOT PCI Express'))
XF = 'F'
# the supervisor's I/O expander: the only thing between the supervisor and the add-on's power and management pins
ex.add(U('Interface_Expansion:PCA9539xPW', 'TCA9539', 'Package_SO:TSSOP-24_4.4x7.8mm_P0.65mm', {
    '~{INT}': 'CARD_INT_N', 'A0': 'GND', 'A1': 'GND', '~{RESET}': 'SUP_NRST', 'SCL': 'CARD_SCL', 'SDA': 'CARD_SDA',
    'V_{DD}': 'V3V3_AON', 'V_{SS}': 'GND',
    'IO0_0': 'EXP_PRSNT_SENSE', 'IO0_1': 'EXP_INT_N_I', 'IO0_2': 'EXP_RST_N_I', 'IO0_3': 'EXP_AON_EN',
    'IO0_4': 'EXP_5V_EN', 'IO0_5': 'EXP_3V3_EN', 'IO0_6': 'EXP_12V_EN', 'IO0_7': 'EXP_FAULT_N',
    'IO1_0': 'EXP_MGMT_SCL_I', 'IO1_1': 'EXP_MGMT_SDA_I',
    'IO1_2': 'GND', 'IO1_3': 'GND', 'IO1_4': 'GND', 'IO1_5': 'GND', 'IO1_6': 'GND', 'IO1_7': 'GND'},
    'C131972', 'TCA9539PWR', 'TI', fit=XF, note='I2C 0x74. RESET pin: outputs become inputs when the supervisor resets'),
    C('C?', '100nF', 'V3V3_AON', 'GND', fit=XF))
# 12 V: current-limited high-side switch, then a series Schottky so the rail is an output only
ex.add(U('nova:TPS1H000', 'TPS1H200A-Q1',
         'Package_SO:Texas_DGN0008D_VSSOP-8-1EP_3x3mm_P0.65mm_EP2x2.94mm_Mask1.57x1.89mm',
         {'IN': 'EXP_12V_ON', 'DIAG_EN': 'EXP_12V_ON', 'FAULT': 'EXP_FAULT_N', 'CL': 'EXP_12V_CL', 'DELAY': 'EXP_12V_DLY',
          'GND': 'GND', 'OUT': 'EXP_12V_SW', 'VS': 'V12_SW', 'PAD': 'GND'},
         'C2653785', 'TPS1H200AQDGNRQ1', 'TI', fit=XF, note='40 V, 200 mOhm high-side switch, same pinout as U901'),
       R('R?', '2k', 'EXP_12V_CL', 'GND', XF, note='Current limit 1.0 A'),
       C('C?', '10nF', 'EXP_12V_DLY', 'GND', fit=XF, note='Latch-off delay about 3.2 ms'),
       C('C?', '100nF', 'V12_SW', 'GND', '0603', XF),
       Part('D?', 'Device:D_Schottky', 'SS34', 'Diode_SMD:D_SMA', {'1': 'EXP_12V', '2': 'EXP_12V_SW'},
            lcsc='C8678', mpn='SS34', mfr='MDD', fit=XF, note='Blocks back-feed from an add-on with its own 12 V'),
       C('C?', '100nF', 'EXP_12V', 'GND', '0603', XF))
# 5 V and 3.3 V: TPS2553 (blocks reverse current), limit set by one resistor each
for tag, vin, rlim in (('5V', 'V5', '51.1k'), ('3V3', 'V3V3M', '100k')):
    ex.add(U('nova:TPS2553', 'TPS2553', 'Package_TO_SOT_SMD:SOT-23-6',
             {'IN': vin, 'EN': f'EXP_{tag}_ON', 'ILIM': f'EXP_{tag}_ILIM', 'OUT': f'EXP_{tag}', 'FAULT': 'EXP_FAULT_N',
              'GND': 'GND'}, 'C55266', 'TPS2553DBVR', 'TI', fit=XF),
           R('R?', rlim, f'EXP_{tag}_ILIM', 'GND', XF, note='Current limit'),
           C('C?', '10uF', vin, 'GND', '0603', XF), C('C?', '10uF', f'EXP_{tag}', 'GND', '0603', XF))
# small always-on 3.3 V: load switch from V5_AON, Schottky, own regulator
load_switch(ex, 'EXPA', 'V5_AON', 'EXP_AON_SW', 'EXP_AON_ON', XF)
ex.add(Part('D?', 'Device:D_Schottky', 'B5819W', 'Diode_SMD:D_SOD-123', {'1': 'EXP_AON_D', '2': 'EXP_AON_SW'},
            lcsc='C8598', mpn='B5819W SL', mfr='CJ', fit=XF, note='Blocks back-feed into V5_AON'),
       U('Regulator_Linear:XC6206PxxxMR', 'XC6206P332', 'Package_TO_SOT_SMD:SOT-23-3',
         {'VI': 'EXP_AON_D', 'VO': 'V3V3_EXP', 'GND': 'GND'}, 'C5446', 'XC6206P332MR-G', 'Torex', fit=XF),
       C('C?', '1uF', 'EXP_AON_D', 'GND', fit=XF), C('C?', '1uF', 'V3V3_EXP', 'GND', fit=XF))
# enables: expander pin -> 10k -> switch, 100k pull-down, clamp FET driven by the presence line
for tag in ('12V', '5V', '3V3', 'AON'):
    ex.add(R('R?', '10k', f'EXP_{tag}_EN', f'EXP_{tag}_ON', XF),
           NFET('Q?', 'EXP_PRSNT_N_I', f'EXP_{tag}_ON', 'GND', XF))
    if tag != 'AON':                      # the load switch brings its own pull-down
        ex.add(R('R?', '100k', f'EXP_{tag}_ON', 'GND', XF))
ex.add(R('R?', '10k', 'EXP_PRSNT_N_I', 'V3V3_AON', XF, note='No add-on = high = all rails clamped off'),
       R('R?', '100R', 'EXP_PRSNT_N', 'EXP_PRSNT_N_I', XF),
       R('R?', '100k', 'EXP_FAULT_N', 'V3V3_AON', XF),
       R('R?', '100k', 'EXP_INT_N_I', 'V3V3_EXP', XF), R('R?', '100R', 'EXP_INT_N', 'EXP_INT_N_I', XF),
       R('R?', '100k', 'EXP_RST_N_I', 'GND', XF, note='Reset asserted until the add-on rail and its pull-up are up'),
       R('R?', '100R', 'EXP_RST_N', 'EXP_RST_N_I', XF),
       R('R?', '4.7k', 'EXP_MGMT_SCL_I', 'V3V3_EXP', XF), R('R?', '4.7k', 'EXP_MGMT_SDA_I', 'V3V3_EXP', XF),
       R('R?', '22R', 'EXP_MGMT_SCL', 'EXP_MGMT_SCL_I', XF), R('R?', '22R', 'EXP_MGMT_SDA', 'EXP_MGMT_SDA_I', XF))
# Android side: level shifters between the 1.8 V module pins and EXP_3V3
ex.add(U('Interface:PCA9306DC', 'PCA9306', 'Package_SO:VSSOP-8_2.3x2mm_P0.5mm',
         {'GND': 'GND', 'VREF1': 'V1V8', 'SCL1': 'SMARC_I2C_GP_CK', 'SDA1': 'SMARC_I2C_GP_DAT',
          'SCL2': 'EXP_GP_SCL_I', 'SDA2': 'EXP_GP_SDA_I', 'VREF2': 'EXP_GP_REF', 'EN': 'EXP_GP_REF'},
         'C33196', 'PCA9306DCUR', 'TI', fit=XF, note='Pull-ups on the 1.8 V side are on the SMARC module'),
       R('R?', '200k', 'EXP_GP_REF', 'EXP_3V3', XF), C('C?', '100nF', 'EXP_GP_REF', 'GND', fit=XF),
       R('R?', '4.7k', 'EXP_GP_SCL_I', 'EXP_3V3', XF), R('R?', '4.7k', 'EXP_GP_SDA_I', 'EXP_3V3', XF),
       R('R?', '22R', 'EXP_GP_SCL', 'EXP_GP_SCL_I', XF), R('R?', '22R', 'EXP_GP_SDA', 'EXP_GP_SDA_I', XF),
       U('Logic_LevelTranslator:SN74LVC1T45DBV', 'SN74LVC1T45', 'Package_TO_SOT_SMD:SOT-23-6',
         {'VCCA': 'V1V8', 'A': 'SMARC_SER3_TX', 'DIR': 'V1V8', 'B': 'EXP_UART_TX_I', 'VCCB': 'EXP_3V3', 'GND': 'GND'},
         'C7843', 'SN74LVC1T45DBVR', 'TI', fit=XF, note='A to B: Android to add-on'),
       U('Logic_LevelTranslator:SN74LVC1T45DBV', 'SN74LVC1T45', 'Package_TO_SOT_SMD:SOT-23-6',
         {'VCCA': 'V1V8', 'A': 'SMARC_SER3_RX', 'DIR': 'GND', 'B': 'EXP_UART_RX_I', 'VCCB': 'EXP_3V3', 'GND': 'GND'},
         'C7843', 'SN74LVC1T45DBVR', 'TI', fit=XF, note='B to A: add-on to Android'),
       C('C?', '100nF', 'V1V8', 'GND', fit=XF), C('C?', '100nF', 'EXP_3V3', 'GND', fit=XF),
       R('R?', '100k', 'EXP_UART_RX_I', 'EXP_3V3', XF, note='UART idle level when nothing drives the line'),
       R('R?', '100R', 'EXP_UART_TX_I', 'EXP_UART_TX', XF), R('R?', '100R', 'EXP_UART_RX', 'EXP_UART_RX_I', XF))
# ESD right behind the fingers
for a, b, c, d in (('EXP_USB_N', 'EXP_USB_P', 'EXP_UART_TX', 'EXP_UART_RX'),
                   ('EXP_GP_SCL', 'EXP_GP_SDA', 'EXP_MGMT_SCL', 'EXP_MGMT_SDA'),
                   ('EXP_INT_N', 'EXP_RST_N', 'EXP_PRSNT_N', None)):
    ex.add(Part('U?', 'Power_Protection:TPD4E05U06DQA', 'TPD4E05U06', 'Package_SON:USON-10_2.5x1.0mm_P0.5mm',
                {'D1+': a, 'D1-': b, 'D2+': c, 'D2-': d, 'GND': 'GND', '10': a, '9': b, '7': c, '6': d},
                lcsc='C138714', mpn='TPD4E05U06DQAR', mfr='TI', fit=XF,
                note='Flow-through: each line enters at pin 1/2/4/5 and leaves at the pad opposite (10/9/7/6)'))
# Added after every other part on this sheet so the earlier references keep their numbers.
# The expander reads the presence node through 100k: P00 driven low by mistake cannot open the clamps
# (10k pull-up against 100k leaves 3.0 V on the four gates).
ex.add(R('R?', '100k', 'EXP_PRSNT_N_I', 'EXP_PRSNT_SENSE', XF,
         note='Keeps expander pin P00 from overriding the presence interlock'))

# =====================================================================================
# 11. Fan header: 12 V for the case fan (2026-12-01)
# =====================================================================================
# New last sheet, so no earlier reference changes its number (J1101, F1101).
fn = sheet('fan', 'Fan header: switched 12 V for the 40 mm case fan')
fn.note('J1101 feeds the 40 x 40 x 10 mm 12 V fan on the printed case\'s fan bridge (hw/enclosure). Pin 1 = +12 V (red),\n'
        'pin 2 = GND (black). Supply: V12_SW, the protected switched 12 V, so the fan stops when the car sleeps.\n'
        'It is not on 5 V on purpose: the 5 V converter is already near its limit.\n'
        'F1101 (PTC, 0.2 A hold, 0.46 A trip, 60 V) is in series and sits right at V12_SW, so the whole FAN_12V track is\n'
        'protected: a pinched fan lead or a stalled fan trips it, and it resets once the fault is gone. A 40 mm 12 V fan\n'
        'takes 0.05 to 0.1 A. 60 V: a short during a 35 V load dump puts the whole rail across the tripped PTC.\n'
        'No diode across the fan pins: the fan is never switched here (V12_SW only goes off slowly, behind 220 uF and\n'
        'the other caps on the rail), and a brushless fan commutates its own coils with its own driver.\n'
        'The fan sees what V12_SW sees: up to 35 V for 400 ms in a suppressed load dump. Buy a fan rated for it or\n'
        'accept the risk (it is a fan, not the board).')
fn.add(Part('F?', 'Device:Polyfuse_Small', '0.2A hold', 'Fuse:Fuse_1206_3216Metric', {'1': 'V12_SW', '2': 'FAN_12V'},
            lcsc='C47345581', mpn='1206L020/60NR', mfr='LUTE', note='PTC: 0.2 A hold, 0.46 A trip, 60 V'),
       Part('J?', 'Connector_Generic_MountingPin:Conn_01x02_MountingPin', 'Fan 12V',
            'Connector_JST:JST_PH_B2B-PH-SM4-TB_1x02-1MP_P2.00mm_Vertical',
            {'1': 'FAN_12V', '2': 'GND', 'MP': 'GND'}, lcsc='C160352', mpn='B2B-PH-SM4-TB(LF)(SN)', mfr='JST',
            note='JST PH 2.0 mm, vertical SMD. Mates PHR-2. Pin 1 = +12 V'))

# =====================================================================================
# 12. Second video card position J13: DSI1 (SMARC LCD1) to the driver display (2026-12-02)
# =====================================================================================
# New last sheet, so no earlier reference changes its number.
v2 = sheet('video2', 'Second video card (J13): DSI1 to the driver display, I2C switch, USB hub')
v2.note('J13 takes the SAME video card as J11 (same gerbers, same BOM): pin n of J13 has the function of pin n of J11,\n'
        'with the second display\'s signals. LVDS1_x = SMARC LCD1 pins S108-S121, which carry MIPI DSI1 on a module\n'
        'with the SMARC 2.1 alternate function (lanes 0-3 on LVDS1_0..3, clock on LVDS1_CK). The card uses DSI0 of its\n'
        'DS90UB941AS, so J13 puts DSI1 on the pins where J11 has LCD0. LCD1_VDD_EN/BKLT_EN/BKLT_PWM (S116/S107/S122)\n'
        'go to pins 69/71/73 as LCD0\'s do on J11 (the card leaves them open today). SuperNova only (fit F).\n'
        'Card 2 is the same card with the same fixed I2C addresses, so it gets its own bus behind an I2C switch.')
vodd2 = ['GND', 'LVDS1_0_P', 'LVDS1_0_N', 'GND', 'LVDS1_1_P', 'LVDS1_1_N', 'GND', 'LVDS1_2_P', 'LVDS1_2_N', 'GND',
         'LVDS1_CK_P', 'LVDS1_CK_N', 'GND', 'LVDS1_3_P', 'LVDS1_3_N', 'GND', 'USB_VID2_P', 'USB_VID2_N', 'GND',
         'V5', 'V5', 'V5', 'GND', 'V3V3M', 'V3V3M', 'GND', 'VID2_SEL', 'VID2_ACTIVE', 'VID2_LOCK', 'CARD2_RST_N',
         'CARD2_INT_N', 'CARD2_SCL', 'CARD2_SDA', 'GND', 'LCD1_VDD_EN', 'LCD1_BKLT_EN', 'LCD1_BKLT_PWM', 'GND',
         'WAKE2_12V', 'GND']
veven2 = [n if n != 'WAKE_ON' else 'WAKE2_ON' for n in veven]
vp2 = {}
for i in range(40):
    vp2[str(2 * i + 1)] = vodd2[i]
    vp2[str(2 * i + 2)] = veven2[i]
v2.add(Part('J13', 'Connector_Generic:Conn_02x40_Odd_Even', 'Video card 2 (driver display)',
            'Connector_Hirose_DF40:Hirose_DF40C-80DP-0.4V_2x40-1MP_P0.4mm',
            vp2, lcsc='C294544', mpn='DF40C-80DP-0.4V(51)', mfr='Hirose', fit='F'))
cap_bank(v2, 'V5', [('10uF', '0603', 1), ('100nF', '0402', 1)], 'F')
cap_bank(v2, 'V3V3M', [('10uF', '0603', 1), ('100nF', '0402', 1)], 'F')
# display wake supply for card 2: the U901 circuit again
v2.add(U('nova:TPS1H000', 'TPS1H000-Q1',
         'Package_SO:Texas_DGN0008D_VSSOP-8-1EP_3x3mm_P0.65mm_EP2x2.94mm_Mask1.57x1.89mm',
         {'IN': 'WAKE2_IN', 'DIAG_EN': 'GND', 'FAULT': None, 'CL': 'WAKE2_CL', 'DELAY': 'WAKE2_DLY', 'GND': 'GND',
          'OUT': 'WAKE2_12V', 'VS': 'V12_SW', 'PAD': 'GND'},
         'C2653764', 'TPS1H000AQDGNRQ1', 'TI', fit='F', note='Card 2 display wake, as U901'),
       R('R?', '3.3k', 'WAKE2_CL', 'GND', 'F', note='Current limit 145 mA'),
       R('R?', '100k', 'V12_SW', 'WAKE2_DLY', 'F', note='DELAY pulled up: auto-retry'),
       R('R?', '100k', 'WAKE2_IN', 'GND', 'F'),
       C('C?', '100nF', 'V12_SW', 'GND', '0603', 'F'))
v2.note('I2C: U1202 TCA9546A (0x70) on the supervisor\'s card bus (CARD_SCL/SDA, I2C2). Channel 0 = CARD1_SCL/SDA (J11),\n'
        'channel 1 = CARD2_SCL/SDA (J13); 4.7k pull-ups on each channel. RESET = SUP_NRST: a supervisor reset opens all\n'
        'channels. Flare/Quasar: no switch; the two 0R links (fit S/P) join CARD_SCL/SDA straight to J11 as before.\n'
        'Firmware: write 0x01 to 0x70 before talking to card 1, 0x02 for card 2 (on Flare/Quasar 0x70 does not answer).\n'
        'Card MCU I2C addresses must stay clear of 0x70, 0x74 and 0x75 (on the root bus with the channel open).')
v2.add(U('Interface_Expansion:TCA9546APW', 'TCA9546A', 'Package_SO:TSSOP-16_4.4x5mm_P0.65mm',
         {'1': 'GND', '2': 'GND', '13': 'GND', '3': 'SUP_NRST', '14': 'CARD_SCL', '15': 'CARD_SDA',
          '4': 'CARD1_SDA', '5': 'CARD1_SCL', '6': 'CARD2_SDA', '7': 'CARD2_SCL',
          '9': None, '10': None, '11': None, '12': None, '8': 'GND', '16': 'V3V3_AON'},
         'C201653', 'TCA9546APWR', 'TI', fit='F', note='I2C 0x70. Ch0 = card 1 (J11), ch1 = card 2 (J13)'),
       C('C?', '100nF', 'V3V3_AON', 'GND', fit='F'),
       R('R?', '4.7k', 'CARD1_SCL', 'V3V3_AON', 'F'), R('R?', '4.7k', 'CARD1_SDA', 'V3V3_AON', 'F'),
       R('R?', '4.7k', 'CARD2_SCL', 'V3V3_AON', 'F'), R('R?', '4.7k', 'CARD2_SDA', 'V3V3_AON', 'F'),
       R('R?', '0R', 'CARD_SCL', 'CARD1_SCL', 'SP', note='No I2C switch on Flare/Quasar: card 1 on the root bus'),
       R('R?', '0R', 'CARD_SDA', 'CARD1_SDA', 'SP', note='No I2C switch on Flare/Quasar: card 1 on the root bus'))
v2.note('Card 2 control lines: U1203 TCA9539 (0x75: A0 high) on the root card bus, beside U1001 (0x74). Its INT joins\n'
        'CARD_INT_N (open drain, wired-OR with card 1 and U1001). RESET = SUP_NRST: a supervisor reset or watchdog bite\n'
        'turns every pin into an input, and the 100k pull-downs then drop VID2_SEL_X and VID2_ACTIVE.\n'
        'P00 VID2_SEL_X (out), P01 VID2_ACTIVE (out), P02 CARD2_RST_N (out), P03 VID2_LOCK (in), P04 CARD2_INT_N (in).\n'
        'Since 2026-12-02 (sheet 13): P05 CAR_USB_SEL (out), P06 DONGLE_EN (out), P07 DONGLE_FLT_N (in), P10 UWB_RST_N\n'
        '(out, open = module runs), P11 UWB_IRQ (in), P12 CAR_VBUS_SNS (in), P13 WAKE2_IN (input; output low = card 2 wake off, see sheet 13).\n'
        'P14..P17 unused, tied to GND: leave as inputs.\n'
        'VID2_SEL = VID_SEL AND VID2_SEL_X (U1204): card 2 can show the Nova picture only while the supervisor holds\n'
        'card 1\'s VID_SEL high, so reverse gear and the missed-heartbeat rule (VID_SEL low) put the factory picture back on\n'
        'BOTH displays in hardware, whatever the expander or its I2C bus does.')
v2.add(U('Interface_Expansion:PCA9539xPW', 'TCA9539', 'Package_SO:TSSOP-24_4.4x7.8mm_P0.65mm', {
    '~{INT}': 'CARD_INT_N', 'A0': 'V3V3_AON', 'A1': 'GND', '~{RESET}': 'SUP_NRST', 'SCL': 'CARD_SCL', 'SDA': 'CARD_SDA',
    'V_{DD}': 'V3V3_AON', 'V_{SS}': 'GND',
    'IO0_0': 'VID2_SEL_X', 'IO0_1': 'VID2_ACTIVE', 'IO0_2': 'CARD2_RST_N', 'IO0_3': 'VID2_LOCK',
    'IO0_4': 'CARD2_INT_N', 'IO0_5': 'CAR_USB_SEL', 'IO0_6': 'DONGLE_EN', 'IO0_7': 'DONGLE_FLT_N',
    'IO1_0': 'UWB_RST_N', 'IO1_1': 'UWB_IRQ', 'IO1_2': 'CAR_VBUS_SNS', 'IO1_3': 'WAKE2_IN', 'IO1_4': 'GND', 'IO1_5': 'GND',
    'IO1_6': 'GND', 'IO1_7': 'GND'},
    'C131972', 'TCA9539PWR', 'TI', fit='F', note='I2C 0x75. Card 2 control lines'),
    C('C?', '100nF', 'V3V3_AON', 'GND', fit='F'),
    U('74xGxx:74LVC1G08', '74LVC1G08', 'Package_TO_SOT_SMD:SOT-23-5',
      {'1': 'VID_SEL', '2': 'VID2_SEL_X', '4': 'VID2_SEL', 'GND': 'GND', 'VCC': 'V3V3_AON'},
      'C282347', '74LVC1G08GV,125', 'Nexperia', fit='F'),
    C('C?', '100nF', 'V3V3_AON', 'GND', fit='F'),
    R('R?', '100k', 'VID2_SEL_X', 'GND', 'F'), R('R?', '100k', 'VID2_ACTIVE', 'GND', 'F', note='Stock display by default'),
    R('R?', '10k', 'CARD2_INT_N', 'V3V3_AON', 'F'), R('R?', '10k', 'VID2_LOCK', 'GND', 'F'))
v2.note('USB: the SMARC has no free USB port left, so SMARC USB0 (P60/P61, until now the expansion fingers only) feeds\n'
        'U1205, a WCH CH334P 4-port USB 2.0 hub (HS upstream, 12 MHz crystal, internal LDO from V5, internal load caps).\n'
        'Port 1 = EXP_USB to the fingers (unchanged for add-ons, now behind the hub), port 2 = USB_VID2 to J13 (card 2\n'
        'touch HID, full speed), port 3 = DONGLE_USB to the CarPlay dongle USB-A J1302 (carusb sheet). Port 4 unused. RESET#/CDP and PGANG left open (internal pull-ups: default\n'
        'configuration). Card 1 stays on its own SMARC port (USB_VID). SuperNova only, like the expansion connector.')
v2.add(Part('U?', 'nova:CH334P', 'CH334P', 'Package_DFN_QFN:WCH_QFN-16-1EP_3x3mm_P0.5mm_EP1.8x1.8mm',
            {'1': 'HUB_XO', '2': 'HUB_XI', '3': None, '4': None, '5': 'DONGLE_USB_N', '6': 'DONGLE_USB_P',
             '7': 'USB_VID2_N', '8': 'USB_VID2_P', '9': 'EXP_USB_N', '10': 'EXP_USB_P',
             '11': 'HUB_USB_N', '12': 'HUB_USB_P', '13': None, '14': None, '15': 'V5', '16': 'HUB_VDD33', '17': 'GND'},
            lcsc='C5373042', mpn='CH334P', mfr='WCH', fit='F', note='USB 2.0 HS 4-port hub'),
       Part('Y?', 'Device:Crystal_GND24', '12MHz', 'Crystal:Crystal_SMD_3225-4Pin_3.2x2.5mm',
            {'1': 'HUB_XI', '3': 'HUB_XO', 'G': 'GND'}, lcsc='C70565', mpn='X322512MOB4SI', mfr='YXC', fit='F',
            note='12 pF load crystal, no load capacitors: CH334 has them inside on XI and XO (value not given by WCH)'),
       C('C?', '1uF', 'V5', 'GND', fit='F'), C('C?', '1uF', 'HUB_VDD33', 'GND', fit='F'),
       C('C?', '100nF', 'HUB_VDD33', 'GND', fit='F'))

# =====================================================================================
# 13. Car USB device port, CarPlay dongle port, UWB module, CSI input (2026-12-02)
# =====================================================================================
# New last sheet, so no earlier reference changes its number.
u3 = sheet('carusb', 'Car USB device port, dongle host port, UWB (DWM3001C), CSI video input')
u3.note('Car USB (device role): the only SMARC port with device mode is the OTG port (S68/S69, USB0_P/N, the Geniatech\n'
        'USB3_OTG0), already used by the service USB-C J5. P60/P61 (behind the hub) is host only, so the hub stays.\n'
        'U1301 TS3USB221A (USB 2.0 2:1 switch, 6 GHz, 3 pF) shares the OTG port: S low = J5 (service, the default by\n'
        'R1301 100k pull-down, also on Flare/Quasar where nothing drives it), S high = J1301 (car). OE tied low.\n'
        'CAR_USB_SEL = U1203 P05. VBUS detect (S37): D1301 BAT54C ORs both VBUS lines through 1k each; 100k pull-down.\n'
        'CAR_VBUS_SNS (U1203 P12, 20k/39k = 3.3 V) tells the supervisor that the car port is plugged in.\n'
        'J1301 is a USB-C receptacle (same part as J5), not a locking header: the car end is a standard USB-C cable to the\n'
        'car\'s USB port, and the plug is held by the case wall. UFP: 5.1k on CC1/CC2. VBUS from the car is sensed only.\n'
        'Fit: switch, diode and pull-downs on every variant (J5 needs them); the car port itself SuperNova only (F).')
FU = 'F'
u3.add(U('nova:TS3USB221A', 'TS3USB221A', 'Package_DFN_QFN:Texas_UQFN-10_1.5x2mm_P0.5mm',
         {'1': 'SVC_USB_P', '2': 'SVC_USB_N', '3': 'CAR_USB_P', '4': 'CAR_USB_N', '5': 'GND', '6': 'GND',
          '7': 'USB0_N', '8': 'USB0_P', '9': 'CAR_USB_SEL', '10': 'V3V3_AON'},
         'C128396', 'TS3USB221ARSER', 'TI', note='USB 2.0 2:1 switch. S low = J5 service, high = J1301 car'),
       C('C?', '100nF', 'V3V3_AON', 'GND'),
       R('R?', '100k', 'CAR_USB_SEL', 'GND', note='Service port by default'),
       Part('D?', 'Diode:BAT54C', 'BAT54C', 'Package_TO_SOT_SMD:SOT-23',
            {'1': 'SVC_VBUS_R', '2': 'CAR_VBUS_R', '3': 'USB0_VBUS_DET'}, lcsc='C37704', mpn='BAT54C,215',
            mfr='Nexperia', note='VBUS detect OR of J5 and J1301'),
       R('R?', '100k', 'USB0_VBUS_DET', 'GND'))
u3.add(Part('J?', 'Connector:USB_C_Receptacle_USB2.0_16P', 'USB-C car',
            'Connector_USB:USB_C_Receptacle_HRO_TYPE-C-31-M-12',
            {'GND': 'GND', 'VBUS': 'CAR_VBUS', 'CC1': 'CAR_CC1', 'CC2': 'CAR_CC2', 'D+': 'CAR_USB_P',
             'D-': 'CAR_USB_N', 'SBU1': None, 'SBU2': None, 'SHIELD': 'GND'},
            lcsc='C165948', mpn='TYPE-C-31-M-12', mfr='Korean Hroparts', fit=FU, note='To the car USB port (device)'),
       R('R?', '5.1k', 'CAR_CC1', 'GND', FU), R('R?', '5.1k', 'CAR_CC2', 'GND', FU),
       Part('U?', 'Power_Protection:USBLC6-2SC6', 'USBLC6-2SC6', 'Package_TO_SOT_SMD:SOT-23-6',
            {'I/O1': 'CAR_USB_P', 'I/O2': 'CAR_USB_N', 'GND': 'GND', 'VBUS': 'CAR_VBUS'},
            lcsc='C7519', mpn='USBLC6-2SC6', mfr='ST', fit=FU),
       R('R?', '1k', 'CAR_VBUS', 'CAR_VBUS_R', FU), C('C?', '100nF', 'CAR_VBUS', 'GND', fit=FU),
       R('R?', '20k', 'CAR_VBUS', 'CAR_VBUS_SNS', FU), R('R?', '39k', 'CAR_VBUS_SNS', 'GND', FU))
u3.note('CarPlay dongle (USB host): hub U1205 port 3 (DP3/DM3) -> U1303 USBLC6 -> J1302 USB-A. VBUS: U1304 TPS2553 from\n'
        'V5, limit 43.2k = 0.61 A nominal (TPS2553: 0.55 A min, 0.67 A max, so a 0.5 A device always gets 0.5 A), EN = DONGLE_EN (U1203 P06, 100k\n'
        'pull-down: off until the supervisor allows it), FAULT = DONGLE_FLT_N (U1203 P07). 2 x 22 uF + 100 nF on the\n'
        'output. Budget on V5: 0.5 A typical for a wireless CarPlay adapter, 0.67 A worst (limit). See hw/README.md.')
u3.add(Part('J?', 'Connector:USB3_A', 'USB-A dongle', 'Connector_USB:USB_A_Receptacle_XKB_U231-091N-4BLRA00-S',
            {'1': 'DONGLE_VBUS', '2': 'DONGLE_USB_N', '3': 'DONGLE_USB_P', '4': 'GND', '5': None, '6': None, '7': 'GND',
             '8': None, '9': None, 'SH': 'GND'},
            lcsc='C2880618', mpn='U231-091N-4BLRA00-S', mfr='XKB', fit=FU,
            note='USB 3 A receptacle used at USB 2.0 (SS pins open). CarPlay dongle'),
       Part('U?', 'Power_Protection:USBLC6-2SC6', 'USBLC6-2SC6', 'Package_TO_SOT_SMD:SOT-23-6',
            {'I/O1': 'DONGLE_USB_P', 'I/O2': 'DONGLE_USB_N', 'GND': 'GND', 'VBUS': 'DONGLE_VBUS'},
            lcsc='C7519', mpn='USBLC6-2SC6', mfr='ST', fit=FU),
       U('nova:TPS2553', 'TPS2553', 'Package_TO_SOT_SMD:SOT-23-6',
         {'IN': 'V5', 'EN': 'DONGLE_EN', 'ILIM': 'DONGLE_ILIM', 'OUT': 'DONGLE_VBUS', 'FAULT': 'DONGLE_FLT_N',
          'GND': 'GND'}, 'C55266', 'TPS2553DBVR', 'TI', fit=FU, note='Dongle VBUS switch, 0.55-0.67 A'),
       R('R?', '43.2k', 'DONGLE_ILIM', 'GND', FU, note='Current limit 0.55 A min, 0.67 A max'),
       R('R?', '100k', 'DONGLE_EN', 'GND', FU), R('R?', '10k', 'DONGLE_FLT_N', 'V3V3_AON', FU),
       C('C?', '10uF', 'V5', 'GND', '0603', FU),
       C('C?', '22uF', 'DONGLE_VBUS', 'GND', '0805', FU), C('C?', '22uF', 'DONGLE_VBUS', 'GND', '0805', FU),
       C('C?', '100nF', 'DONGLE_VBUS', 'GND', fit=FU))
u3.note('UWB: U1305 Qorvo DWM3001C (DW3110 UWB + nRF52833 + chip antenna), at the front edge, antenna end at the edge.\n'
        'Power: V3V3_AON (ME6211, 500 mA; the module takes 45 mA at most, under 1 uA asleep). Interface: the supervisor\n'
        'has no free UART or SPI pins (every STM32G0B1 pin is used), so the module is an I2C target (nRF52833 TWIS on\n'
        'P0.04 = SCL, P0.05 = SDA, firmware address 0x61: 0x60 is the ATECC608B) on the always-on card root bus CARD_SCL/SDA (I2C2, 4.7k\n'
        'pull-ups on the supervisor sheet). UWB_RST_N = U1203 P10 (module RESET has an internal pull-up: an expander\n'
        'in reset leaves the module running). UWB_IRQ = module P0.14 -> U1203 P11 (100k pull-down); the expander INT\n'
        'on CARD_INT_N wakes the supervisor. SWD on J1303 (Tag-Connect TC2030-NL pads only). Module I2C0 (pins 14/15,\n'
        'its own accelerometer) and USB are not connected. Antenna keep-out: rule area on all layers over the antenna\n'
        'and 10 mm each side (no copper, no parts); nothing metal above it (case window, see hw/enclosure/README.md).\n'
        'Not at LCSC in stock (C6796910, 0 pcs): consigned part / JLC global sourcing, like the HSD plugs.')
dwm = {'GND': 'GND', 'VDD': 'V3V3_AON', 'SWD_CLK': 'UWB_SWCLK', 'SWD_DIO': 'UWB_SWDIO', 'P0.04': 'CARD_SCL',
       'P0.05': 'CARD_SDA', 'P0.14': 'UWB_IRQ', 'RESET': 'UWB_RST_N'}
u3.add(Part('U?', 'nova:DWM3001C', 'DWM3001C', 'nova:Qorvo_DWM3001C_LCC-48',
            {**{n: None for n in ('P0.10', 'P0.09', 'P0.17', 'P0.22', 'P0.12', 'I2C0_SDA', 'I2C0_SCL', 'P0.21',
                                  'P0.20', 'VUSB', 'USB_N', 'USB_P', 'P0.11', 'P1.08', 'P0.06', 'P1.01', 'P0.13',
                                  'P1.09', 'P1.00', 'P1.05', 'DW_GP5', 'DW_GP6', 'P0.15', 'P0.28', 'P0.19', 'DW_GP1',
                                  'DW_GP0', 'P0.26', 'P0.23', 'P0.07', 'P0.27', 'P0.31', 'P0.30', 'DW_GP3', 'DW_GP2',
                                  'P0.02')}, **dwm},
            lcsc='C6796910', mpn='DWM3001CTR13', mfr='Qorvo', fit=FU,
            note='CONSIGNED / global sourcing (LCSC stock 0). UWB module'),
       C('C?', '10uF', 'V3V3_AON', 'GND', '0603', FU), C('C?', '100nF', 'V3V3_AON', 'GND', fit=FU),
       R('R?', '100k', 'UWB_IRQ', 'GND', FU),
       Part('J?', 'Connector:Conn_ARM_SWD_TagConnect_TC2030-NL', 'SWD UWB',
            'Connector:Tag-Connect_TC2030-IDC-NL_2x03_P1.27mm_Vertical',
            {'VCC': 'V3V3_AON', 'SWDIO': 'UWB_SWDIO', '~{RESET}': 'UWB_RST_N', 'SWCLK': 'UWB_SWCLK',
             'GND': 'GND', 'SWO': None}, fit=FU, note='Pads only'))
u3.note('Load shedding (supervisor, firmware): card 2\'s display wake switch U1201 (TPS1H000) now takes its IN from\n'
        'WAKE2_IN: card 2\'s WAKE2_ON through R1312 (1k), with U1203 P13 on the same node. P13 is left an input in\n'
        'normal running; set as an output low it holds U1201 off whatever card 2 asks (card 2\'s 3.3 V output into 1k:\n'
        '3.3 mA). Order on a 12 V sag or too much input current: DONGLE_EN low (P06), then P13 low and CARD2_RST_N low\n'
        '(P02), then card 1 overlays off (VID_SEL low).')
u3.add(R('R?', '1k', 'WAKE2_ON', 'WAKE2_IN', 'F', note='Lets U1203 P13 override card 2 wake request'))
u3.note('CSI video input (overlays): card 1 (J11) brings the ICC picture out of its DS90UB940N-Q1 as 4-lane MIPI CSI-2\n'
        '(J11 even pins 4-30) to the module\'s 4-lane CSI RX (P3/P4 clock, P7-P17 lanes 0-3). 1080x1920p60 at 148.5 MHz\n'
        'needs all four lanes (DS90UB940N: two FPD-Link lanes in -> four CSI lanes at 7 x PCLK = 1.04 Gbps each; two CSI\n'
        'lanes only up to 48 MHz), so the 2+2 split (second clock S8/S9) cannot serve both cards: J13\'s CSI pins stay\n'
        'open. CSI_* pairs: 100 ohm, length-matched (hw/README.md).')
u3.note('CC ESD (2026-12-02 review): U1306, a second USBLC6-2SC6, clamps CAR_CC1/CAR_CC2 at J1301 (D+/D-/VBUS are on\n'
        'U1302). TCA9546A U1202 channels 2 and 3 (SD2/SC2/SD3/SC3) are unused and left open: they are never enabled.')
u3.add(Part('U?', 'Power_Protection:USBLC6-2SC6', 'USBLC6-2SC6', 'Package_TO_SOT_SMD:SOT-23-6',
            {'I/O1': 'CAR_CC1', 'I/O2': 'CAR_CC2', 'GND': 'GND', 'VBUS': 'CAR_VBUS'},
            lcsc='C7519', mpn='USBLC6-2SC6', mfr='ST', fit=FU, note='ESD on the car port CC lines'))
u3.note('Nova Key secure element (owner-approved, 2026-12-02): U1307 Microchip ATECC608B on the supervisor\'s I2C2 root\n'
        'bus (CARD_SCL/SDA, its 4.7k pull-ups), default address 0x60 (7-bit). Bus map: 0x60 ATECC608B, 0x61 DWM3001C\n'
        '(firmware TWIS address, moved off 0x60), 0x70 TCA9546A, 0x74 TCA9539 U1001, 0x75 TCA9539 U1203; card MCUs\n'
        'must stay clear of all five. Supply V3V3_AON (always on: keys reachable while parked), 100 nF.\n'
        'Holds the board identity key (P-256, generated on chip) and the trusted phones\' public keys. The supervisor\n'
        'makes the unlock decision and drives the existing CAN transmit gate (no gate change). Lock command on I-CAN1\n'
        '(ICC A9 CAN-H, A16 CAN-L) brought to harness CH1 (CAN1, CA-IF1051: fine at 500 kbit/s classic CAN).')
u3.add(U('Security:ATECC608B-SSHDA', 'ATECC608B', 'Package_SO:SOIC-8_3.9x4.9mm_P1.27mm',
         {'GND': 'GND', 'SDA': 'CARD_SDA', 'SCL': 'CARD_SCL', 'VCC': 'V3V3_AON'},
         'C1518769', 'ATECC608B-SSHDA-T', 'Microchip', fit=FU, note='Nova Key secure element, I2C 0x60'),
       C('C?', '100nF', 'V3V3_AON', 'GND', fit=FU))
