"""Nova Box: Ocean Live's AI box. A small SMARC 2.1 carrier, cut down from the Nova Core (design.py): no video
cards. The same proven blocks and JLC parts; LTE kept (the Nova Core's M.2 Cat-4 modem).

  12 V (fuse tap on an always-live fuse) -> protection -> 5 V main (TPS54560B), switched by the supervisor
                                         -> always-on 5 V / 3.3 V (LMR36510 + ME6211) for the supervisor
  SMARC module (target Geniatech SOM-3568-SMARC now; any SMARC 2.1 module with an OTG port, e.g. an RK3588 one)
  USB-C to the ICC = the module's OTG port (device): Nova Link (adb + screen) and the "car is on" signal (VBUS)
  USB-A host for an accessory (USB stick, OBD by wire), current-limited
  LTE Cat-4: M.2 Key B Quectel EM05-G on the module's USB1 + nano-SIM, so the box is online without a phone hotspot
  CAN: four channels, any bus (CAN FD to 5 Mbit/s): the module's CAN0/CAN1 + two MCP2518FD on SPI0, so Android
       sees SocketCAN can0..can3 (CoastPlay's car features: seat heat, defrost, windows, unlocks, CoastKey)

Edit this file, then run box_build.py.
"""
import csv
import os

import customsym
from gen import Part, Sheet
from parts import R, C, NFET

customsym.build()
HERE = os.path.dirname(os.path.abspath(__file__))
SHEETS = []
FIT = 'B'   # one build


def sheet(name, title):
    s = Sheet(name, title)
    SHEETS.append(s)
    return s


def U(lib, value, fp, pins, lcsc, mpn, mfr, ref='U?', note=''):
    return Part(ref, lib, value, fp, pins, lcsc=lcsc, mpn=mpn, mfr=mfr, fit=FIT, note=note)


def r(a, b, val):
    return R('R?', val, a, b, FIT)


def c(a, b, val, size='0402'):
    return C('C?', val, a, b, size, FIT)


def cap_bank(sh, net, spec):
    for val, size, n in spec:
        for _ in range(n):
            sh.add(c(net, 'GND', val, size))


def zener(k, a, volts):
    lcsc = {'10V': 'C2103', '15V': 'C2104'}[volts]
    return Part('D?', 'Device:D_Zener_Small', f'BZT52C{volts[:-1]}', 'Diode_SMD:D_SOD-123',
                {'1': k, '2': a}, lcsc=lcsc, mpn=f'BZT52C{volts[:-1]}', mfr='CJ', fit=FIT)


# =====================================================================================
# 1. Power
# =====================================================================================
pw = sheet('power', 'Power: 12 V in, 5 V main (switched), always-on 3.3 V')
pw.note('J1: 12 V from a fuse tap on an ALWAYS-LIVE fuse (3 A fuse in the tap), so the box can finish a clean\n'
        'Android shutdown after the car turns off. Off, it draws under 100 uA (LMR36510 + ME6211 + supervisor in stop).\n'
        'The car being on is read from the ICC\'s USB port (VBUS on J5), not from the 12 V.')
pw.add(Part('J1', 'Connector_Generic_MountingPin:Conn_02x03_Odd_Even_MountingPin', 'Power 12 V',
            'Connector_Molex:Molex_Micro-Fit_3.0_43045-0610_2x03-1MP_P3.00mm_Horizontal',
            {'1': 'V12_RAW', '3': 'V12_RAW', '2': None, '4': 'GND', '6': 'GND', '5': None, 'MP': 'GND'},
            lcsc='C7545789', mpn='430450610', mfr='Molex', fit=FIT),
       Part('F1', 'Device:Polyfuse_Small', '7A hold', 'Fuse:Fuse_2920_7451Metric', {'1': 'V12_RAW', '2': 'V12_F'},
            lcsc='C910848', mpn='BSMD2920-700-12V', mfr='BHFUSE', fit=FIT,
            note='The Nova Core part. Resettable backstop; the 3 A fuse in the tap is the primary protection'),
       Part('D?', 'Device:D_TVS', 'SMCJ28CA', 'Diode_SMD:D_SMC', {'1': 'V12_F', '2': 'GND'},
            lcsc='C408368', mpn='SMCJ28CA', mfr='TWGMC', fit=FIT, note='Bidirectional, 45 V clamp'),
       Part('Q1', 'Transistor_FET:Q_PMOS_GDS', 'AOD4185', 'Package_TO_SOT_SMD:TO-252-2',
            {'G': 'Q1_G', 'D': 'V12_F', 'S': 'V12'}, lcsc='C400894', mpn='AOD4185', mfr='AOS', fit=FIT,
            note='Reverse polarity: body diode conducts first, then the gate turns it fully on'),
       r('Q1_G', 'GND', '100k'), zener('V12', 'Q1_G', '15V'))
cap_bank(pw, 'V12', [('10uF', '1206', 2), ('100nF', '0603', 1)])
pw.add(Part('C?', 'Device:C_Polarized_Small', '220uF/35V', 'Capacitor_SMD:CP_Elec_8x10', {'1': 'V12', '2': 'GND'},
            lcsc='C165523', mpn='BXJ35V220M8*10', mfr='Ymin', fit=FIT, note='Bulk; damps the harness inductance'))
# 5 V main: the Nova Core's TPS54560B stage unchanged (TI's worked example, 400 kHz). Off until the supervisor allows.
pw.add(U('Regulator_Switching:TPS54560BDDA', 'TPS54560B', 'Package_SO:Texas_R-PDSO-G8_EP2.95x4.9mm_Mask2.4x3.1mm_ThermalVias',
         {'VIN': 'V12', 'EN': 'U5V_EN', 'RT/CLK': 'U5V_RT', 'FB': 'U5V_FB', 'COMP': 'U5V_COMP',
          'GND': 'GND', 'SW': 'V5_SW', 'BOOT': 'U5V_BOOT'}, 'C1850354', 'TPS54560BDDAR', 'TI'),
       r('V12', 'U5V_EN', '220k'), r('U5V_EN', 'GND', '39k'),          # UVLO: on ~8 V, off ~7 V
       NFET('Q?', 'SUP_5V_OFF', 'U5V_EN', 'GND', FIT), r('SUP_5V_OFF', 'V3V3_AON', '100k'),
       r('U5V_RT', 'GND', '243k'), c('U5V_BOOT', 'V5_SW', '100nF'),
       Part('D?', 'Device:D_Schottky', 'B560C', 'Diode_SMD:D_SMC', {'1': 'V5_SW', '2': 'GND'},
            lcsc='C85100', mpn='B560C-13-F', mfr='Diodes', fit=FIT),
       Part('L?', 'Device:L', '6.8uH', 'Inductor_SMD:L_Bourns_SRP1245A', {'1': 'V5_SW', '2': 'V5'},
            lcsc='C2041326', mpn='SRP1265A-6R8M', mfr='Bourns', fit=FIT),
       r('U5V_COMP', 'U5V_CZ', '16.9k'), c('U5V_CZ', 'GND', '4.7nF'), c('U5V_COMP', 'GND', '47pF'),
       r('V5', 'U5V_FB', '52.3k'), r('U5V_FB', 'GND', '10k'),            # 4.98 V
       r('V5', 'V5_ADC', '100k'), r('V5_ADC', 'GND', '100k'))
cap_bank(pw, 'V12', [('4.7uF', '1206', 2), ('100nF', '0603', 1)])
cap_bank(pw, 'V5', [('22uF', '0805', 4), ('47uF', '0805', 2), ('100nF', '0402', 1)])
# always-on 5 V / 3.3 V for the supervisor
pw.add(U('Regulator_Switching:LMR36510ADDA', 'LMR36510', 'Package_SO:Texas_HTSOP-8-1EP_3.9x4.9mm_P1.27mm_EP2.95x4.9mm_Mask2.4x3.1mm_ThermalVias',
         {'VIN': 'V12', 'EN': 'V12', 'PG': None, 'FB': 'UAON_FB', 'VCC': 'UAON_VCC',
          'BOOT': 'UAON_BOOT', 'SW': 'UAON_SW', 'PGND': 'GND', 'PAD': 'GND'}, 'C1858393', 'LMR36510ADDAR', 'TI'),
       c('UAON_VCC', 'GND', '1uF'), c('UAON_BOOT', 'UAON_SW', '100nF'),
       Part('L?', 'Device:L', '22uH', 'Inductor_SMD:L_Changjiang_FNR5040S', {'1': 'UAON_SW', '2': 'V5_AON'},
            lcsc='C167971', mpn='FNR5040S220MT', mfr='Changjiang', fit=FIT),
       r('V5_AON', 'UAON_FB', '100k'), r('UAON_FB', 'GND', '24.9k'))
cap_bank(pw, 'V5_AON', [('22uF', '0805', 2)])
pw.add(U('Regulator_Linear:ME6211C33M5', 'ME6211C33', 'Package_TO_SOT_SMD:SOT-23-5',
         {'V_{IN}': 'V5_AON', 'CE': 'V5_AON', 'V_{SS}': 'GND', 'V_{OUT}': 'V3V3_AON'}, 'C82942', 'ME6211C33M5G-N', 'MICRONE'),
       c('V5_AON', 'GND', '1uF'), c('V3V3_AON', 'GND', '1uF'), c('V3V3_AON', 'GND', '4.7uF', '0603'))
# 1.8 V for the SMARC side of the level shifter; on only while the module is powered
pw.add(U('Regulator_Linear:XC6206PxxxMR', 'XC6206P182', 'Package_TO_SOT_SMD:SOT-23-3',
         {'VI': 'V5', 'VO': 'V1V8', 'GND': 'GND'}, 'C21659', 'XC6206P182MR', 'Torex'),
       c('V5', 'GND', '1uF'), c('V1V8', 'GND', '1uF'))
# 12 V measurement (battery protection: the supervisor keeps the box off below ~11.8 V)
pw.add(r('V12', 'V12_ADC', '200k'), r('V12_ADC', 'GND', '15k'), c('V12_ADC', 'GND', '100nF'))

# =====================================================================================
# 2. Supervisor
# =====================================================================================
sv = sheet('supervisor', 'Supervisor: on with the car, clean shutdown, off under 100 uA')
sv.note('STM32G0B1 on the always-on 3.3 V (the Nova Core\'s part and pin style). Car on = VBUS from the ICC on J5\n'
        '(CAR_VBUS_SNS). Then: 5 V on (SUP_5V_OFF low), power button pulse. Car off: ask Android to shut down\n'
        '(UART, then power button), wait for it (V5 load drops / heartbeat stops, max 30 s), then 5 V off.\n'
        'Never on below 11.8 V (V12_ADC), so a weak 12 V battery is left alone. USART1 PB6/PB7 to the module.')
sv.add(U('MCU_ST_STM32G0:STM32G0B1CBTx', 'STM32G0B1CBT6', 'Package_QFP:LQFP-48_7x7mm_P0.5mm', {
    'PC13': 'SMARC_RST_N', 'PC14': None, 'PC15': None, 'VBAT': 'V3V3_AON', 'VREF+': 'V3V3_AON', 'VDD': 'V3V3_AON',
    'VSS': 'GND', 'PF0': None, 'PF1': 'LED_STATUS', 'PF2': 'SUP_NRST',
    'PA0': 'CAR_VBUS_SNS', 'PA1': 'V12_ADC', 'PA2': None, 'PA3': None, 'PA4': 'V5_ADC',
    'PA5': None, 'PA6': None, 'PA7': None, 'PB0': None, 'PB1': None, 'PB2': None, 'PB12': None,
    'PB10': None, 'PB11': None, 'PB13': None, 'PB14': None, 'PB15': None, 'PA8': None,
    'PA9/UCPD1_DBCC1': None, 'PC6': 'SUP_5V_OFF', 'PC7': None, 'PA10/UCPD1_DBCC2': None,
    'PA9/PA11': None, 'PA10/PA12': 'SMARC_SLEEP_N', 'PA13': 'SUP_SWDIO', 'PA14': 'SUP_SWCLK',
    'PA15': 'SMARC_PWRBTN_N', 'PD0': None, 'PD1': None, 'PD2': None, 'PD3': None,
    'PB3': None, 'PB4': 'USBA_EN', 'PB5': None, 'PB6': 'SUP_TX_SMARC', 'PB7': 'SMARC_TX_SUP',
    'PB8': None, 'PB9': 'EN_WWAN'}, 'C2847904', 'STM32G0B1CBT6', 'ST'))
cap_bank(sv, 'V3V3_AON', [('100nF', '0402', 3), ('4.7uF', '0603', 1)])
sv.add(c('SUP_NRST', 'GND', '100nF'),
       Part('J?', 'Connector:Conn_ARM_SWD_TagConnect_TC2030-NL', 'SWD supervisor',
            'Connector:Tag-Connect_TC2030-IDC-NL_2x03_P1.27mm_Vertical',
            {'VCC': 'V3V3_AON', 'SWDIO': 'SUP_SWDIO', '~{RESET}': 'SUP_NRST', 'SWCLK': 'SUP_SWCLK',
             'GND': 'GND', 'SWO': None}, fit='', note='Pads only; no part placed'),
       Part('D?', 'Device:LED_Small', 'green', 'LED_SMD:LED_0603_1608Metric', {'2': 'LED_STATUS_R', '1': 'GND'},
            lcsc='C12624', mpn='KT-0603G', mfr='Hubei KENTO', fit=FIT),
       r('LED_STATUS', 'LED_STATUS_R', '1k'),
       r('USBA_EN', 'GND', '100k'), r('SMARC_TX_SUP', 'V3V3_AON', '10k'))

# =====================================================================================
# 3. SMARC module
# =====================================================================================
sm = sheet('smarc', 'SMARC 2.1 compute module')
sm.note('Any SMARC 2.1 module with an OTG USB port and Android (now: Geniatech SOM-3568-SMARC with Wi-Fi/BT; an RK3588\n'
        'SMARC module drops in). Module I/O is 1.8 V; POWER_BTN#, RESET_IN#, SLEEP# tolerate 1.8-5 V and are driven\n'
        'open-drain by the supervisor. Wi-Fi/BT antennas: U.FL on the module edge, pigtails to the case.\n'
        'USB3 (S68/S69, OTG, VBUS detect S37) = the ICC link on J5. USB0 (P60/P61, host) = the USB-A port.')
smarc = {row['pin']: row for row in csv.DictReader(open(os.path.join(HERE, '..', 'lib', 'smarc_pinout.csv')))}
spins = {}
for pin, row in smarc.items():
    spins[pin] = 'GND' if row['type'] == 'gnd' else ('V5' if row['signal'] == 'VDD_IN' else None)
spins.update({
    'S68': 'ICC_USB_P', 'S69': 'ICC_USB_N', 'S37': 'ICC_VBUS_DET',
    'P60': 'USBA_USB_P', 'P61': 'USBA_USB_N', 'P65': 'WWAN_USB_P', 'P66': 'WWAN_USB_N',
    'P108': 'M2_FCPO_N', 'P109': 'M2_RESET', 'P110': 'M2_WDIS_N', 'P111': 'M2_WAKE_N',
    'P143': 'CAN0_TXD', 'P144': 'CAN0_RXD', 'P145': 'CAN1_TXD', 'P146': 'CAN1_RXD', 'P115': 'CAN_STB',
    'P43': 'SPI0_CS0_N', 'P31': 'SPI0_CS1_N', 'P44': 'SPI0_CK', 'P45': 'SPI0_DIN', 'P46': 'SPI0_DO',
    'P116': 'CAN2_INT_1V8_N', 'P117': 'CAN3_INT_1V8_N',
    'P123': 'SMARC_BOOT0_N', 'P127': 'SMARC_RST_N', 'P128': 'SMARC_PWRBTN_N',
    'P129': 'SMARC_SER0_TX', 'P130': 'SMARC_SER0_RX', 'P134': 'SMARC_SER1_TX', 'P135': 'SMARC_SER1_RX',
    'S149': 'SMARC_SLEEP_N', 'S155': 'SMARC_RECOV_N'})
sm.add(Part('J4', 'nova:SMARC_MXM3', 'SMARC 2.1', 'nova:SMARC_MXM3_Foxconn_AS0B826-S43B', spins,
            lcsc='C5743964', mpn='AS0B826-S43B-7H', mfr='Foxconn', fit=FIT,
            note='1.5 mm stack: no top-side parts under the module'))
for i in range(4):
    sm.add(Part(f'H{i + 1}', 'Mechanical:MountingHole_Pad', 'SMARC standoff M2.5', 'nova:SMT_Nut_M2.5_SMTSO2515',
                {'1': 'GND'}, lcsc='C2915629', mpn='SMTSO2515CTJ', mfr='Sinhoo', fit=FIT))
cap_bank(sm, 'V5', [('22uF', '0805', 4), ('100nF', '0402', 4)])
sm.add(U('Logic_LevelTranslator:TXS0108EPW', 'TXS0108E', 'Package_SO:TSSOP-20_4.4x6.5mm_P0.65mm', {
    'VCCA': 'V1V8', 'VCCB': 'V3V3_AON', 'OE': 'V1V8', 'GND': 'GND',
    'A1': 'SMARC_SER0_TX', 'B1': 'SMARC_TX_SUP', 'A2': 'SMARC_SER0_RX', 'B2': 'SUP_TX_SMARC',
    'A3': None, 'B3': None, 'A4': None, 'B4': None, 'A5': None, 'B5': None, 'A6': None, 'B6': None,
    'A7': None, 'B7': None, 'A8': None, 'B8': None}, 'C17206', 'TXS0108EPWR', 'TI'),
    c('V1V8', 'GND', '100nF'), c('V3V3_AON', 'GND', '100nF'),
    R('R?', '0R', 'SMARC_BOOT0_N', 'GND', '', note='Fit to change boot source'),
    Part('SW?', 'Switch:SW_Push', 'RECOVERY', 'Button_Switch_SMD:SW_Push_1P1T_XKB_TS-1187A',
         {'1': 'SMARC_RECOV_N', '2': 'GND'}, lcsc='C318884', mpn='TS-1187A-B-A-B', mfr='XKB', fit=FIT),
    Part('J?', 'Connector_Generic:Conn_01x03', 'Android console 1.8V',
         'Connector_PinHeader_1.27mm:PinHeader_1x03_P1.27mm_Vertical',
         {'1': 'SMARC_SER1_TX', '2': 'SMARC_SER1_RX', '3': 'GND'}, fit='', note='Pads only'))

# =====================================================================================
# 4. USB: C to the ICC (device), A for an accessory (host)
# =====================================================================================
ub = sheet('usb', 'USB-C to the ICC (Nova Link), USB-A accessory port')
ub.note('J5 USB-C to the car\'s console port: the box is the device (5.1k on CC1/CC2); the ICC is the host.\n'
        'VBUS from the car is only sensed: 1k + 100k to the module\'s VBUS detect (S37), and 20k/39k (3.3 V) to the\n'
        'supervisor as "car on". It never powers the board. Also the Rockchip recovery-flashing port.\n'
        'J6 USB-A host: VBUS from V5 through TPS2553, 43.2k = 0.61 A nominal (0.55 min), enabled by the supervisor.')
ub.add(Part('J5', 'Connector:USB_C_Receptacle_USB2.0_16P', 'USB-C to ICC', 'Connector_USB:USB_C_Receptacle_HRO_TYPE-C-31-M-12',
            {'GND': 'GND', 'VBUS': 'ICC_VBUS', 'CC1': 'ICC_CC1', 'CC2': 'ICC_CC2', 'D+': 'ICC_USB_P',
             'D-': 'ICC_USB_N', 'SBU1': None, 'SBU2': None, 'SHIELD': 'GND'},
            lcsc='C165948', mpn='TYPE-C-31-M-12', mfr='Korean Hroparts', fit=FIT),
       r('ICC_CC1', 'GND', '5.1k'), r('ICC_CC2', 'GND', '5.1k'),
       Part('U?', 'Power_Protection:USBLC6-2SC6', 'USBLC6-2SC6', 'Package_TO_SOT_SMD:SOT-23-6',
            {'I/O1': 'ICC_USB_P', 'I/O2': 'ICC_USB_N', 'GND': 'GND', 'VBUS': 'ICC_VBUS'},
            lcsc='C7519', mpn='USBLC6-2SC6', mfr='ST', fit=FIT),
       c('ICC_VBUS', 'GND', '100nF'),
       r('ICC_VBUS', 'ICC_VBUS_DET', '1k'), r('ICC_VBUS_DET', 'GND', '100k'),
       r('ICC_VBUS', 'CAR_VBUS_SNS', '20k'), r('CAR_VBUS_SNS', 'GND', '39k'))
ub.add(Part('J6', 'Connector:USB3_A', 'USB-A accessory', 'Connector_USB:USB_A_Receptacle_XKB_U231-091N-4BLRA00-S',
            {'1': 'USBA_VBUS', '2': 'USBA_USB_N', '3': 'USBA_USB_P', '4': 'GND', '5': None, '6': None, '7': 'GND',
             '8': None, '9': None, 'SH': 'GND'}, lcsc='C2880618', mpn='U231-091N-4BLRA00-S', mfr='XKB', fit=FIT,
            note='The Nova Core part: USB 3 A receptacle used at USB 2.0 (SS pins open)'),
       Part('U?', 'Power_Protection:USBLC6-2SC6', 'USBLC6-2SC6', 'Package_TO_SOT_SMD:SOT-23-6',
            {'I/O1': 'USBA_USB_P', 'I/O2': 'USBA_USB_N', 'GND': 'GND', 'VBUS': 'USBA_VBUS'},
            lcsc='C7519', mpn='USBLC6-2SC6', mfr='ST', fit=FIT),
       U('nova:TPS2553', 'TPS2553', 'Package_TO_SOT_SMD:SOT-23-6',
         {'IN': 'V5', 'EN': 'USBA_EN', 'ILIM': 'USBA_ILIM', 'OUT': 'USBA_VBUS', 'FAULT': 'USBA_FLT_N', 'GND': 'GND'},
         'C55266', 'TPS2553DBVR', 'TI', note='Accessory VBUS switch, 0.55-0.67 A'),
       r('USBA_ILIM', 'GND', '43.2k'), r('USBA_FLT_N', 'V3V3_AON', '100k'),
       c('V5', 'GND', '1uF'), c('USBA_VBUS', 'GND', '22uF', '0805'), c('USBA_VBUS', 'GND', '22uF', '0805'))


# =====================================================================================
# 4b. CAN: four channels, any bus (Android SocketCAN can0..can3)
# =====================================================================================
cn = sheet('can', 'CAN: four channels, any bus, CAN FD to 5 Mbit/s')
cn.note('Four channels, all the same transceiver (TCAN1044AV: classic CAN and CAN FD to 5 Mbit/s), so any J9 pair can go\n'
        'on any of the car\'s buses. Android: can0 / can1 = the module\'s own CAN (SMARC CAN0 P143/P144, CAN1 P145/P146,\n'
        '1.8 V); can2 / can3 = two MCP2518FD on SPI0 (CS0 P43, CS1 P31, INT GPIO8/9 = P116/P117, driver mcp251xfd), at\n'
        '3.3 V through a TXS0108E. Every bit rate and listen-only mode is set in software (ip link ... bitrate/dbitrate).\n'
        'Termination: none fitted (the car\'s buses are already terminated). Each channel has DNP pads for a split\n'
        '120-ohm termination (2 x 60.4R + 4.7 nF) for a bench or an unterminated bus.\n'
        'Power: V5 (switched) for all transceivers, V3V3_CAN (its own LDO on V5) for the MCP2518FDs; all off with the box.\n'
        'STB: can0/can1 share GPIO7 (P115, pulled low = normal); can2/can3 tied to normal.\n'
        'J9 (10-pin Micro-Fit; the power plug is 6-pin, so they cannot be swapped): 1/6 CAN0 H/L, 2/7 CAN1 H/L,\n'
        '3/8 CAN2 H/L, 4/9 CAN3 H/L, 5/10 GND. Route each pair as 120-ohm differential, stubs under 30 mm.\n'
        'Check the module routes CAN0/CAN1 and SPI0 (Geniatech SOM-3568-SMARC: confirm in its pin list).')
cn.add(r('CAN_STB', 'GND', '10k'),
       U('Regulator_Linear:ME6211C33M5', 'ME6211C33', 'Package_TO_SOT_SMD:SOT-23-5',
         {'V_{IN}': 'V5', 'CE': 'V5', 'V_{SS}': 'GND', 'V_{OUT}': 'V3V3_CAN'}, 'C82942', 'ME6211C33M5G-N', 'MICRONE',
         note='3.3 V for the two MCP2518FDs and their transceivers (~30 mA)'),
       c('V5', 'GND', '1uF'), c('V3V3_CAN', 'GND', '4.7uF', '0603'),
       U('Logic_LevelTranslator:TXS0108EPW', 'TXS0108E', 'Package_SO:TSSOP-20_4.4x6.5mm_P0.65mm', {
           'VCCA': 'V1V8', 'VCCB': 'V3V3_CAN', 'OE': 'V1V8', 'GND': 'GND',
           'A1': 'SPI0_CK', 'B1': 'CANS_SCK', 'A2': 'SPI0_DO', 'B2': 'CANS_MOSI', 'A3': 'SPI0_DIN', 'B3': 'CANS_MISO',
           'A4': 'SPI0_CS0_N', 'B4': 'CAN2_CS_N', 'A5': 'SPI0_CS1_N', 'B5': 'CAN3_CS_N',
           'A6': 'CAN2_INT_1V8_N', 'B6': 'CAN2_INT_N', 'A7': 'CAN3_INT_1V8_N', 'B7': 'CAN3_INT_N',
           'A8': None, 'B8': None}, 'C17206', 'TXS0108EPWR', 'TI', note='SPI at up to 10 MHz; no pull-ups under 50k on it'),
       c('V1V8', 'GND', '100nF'), c('V3V3_CAN', 'GND', '100nF'))


def can_channel(n, txd, rxd, vio, stb):
    cn.add(U('Interface_CAN_LIN:TJA1051T-3', 'TCAN1044AV', 'Package_SO:SOIC-8_3.9x4.9mm_P1.27mm', {
        'TXD': txd, 'GND': 'GND', 'VCC': 'V5', 'RXD': rxd, 'VIO': vio,
        'CANL': f'{n}_L', 'CANH': f'{n}_H', 'S': stb}, 'C3234993', 'TCAN1044AVDRQ1', 'TI',
        note='Same pinout as TJA1051T/3 (pin 8 = STB); VIO 1.65-5.5 V; CAN FD 5 Mbit/s'),
        c('V5', 'GND', '100nF'), c(vio, 'GND', '100nF'),
        r(txd, vio, '10k'),   # recessive until the controller drives it
        Part('D?', 'nova:PESD1CAN', 'PESD1CAN', 'Package_TO_SOT_SMD:SOT-23',
             {'1': f'{n}_L', '2': f'{n}_H', '3': 'GND'}, lcsc='C15771', mpn='PESD1CAN,215', mfr='Nexperia', fit=FIT),
        Part('R?', 'Device:R_Small', '60R4', 'Resistor_SMD:R_0402_1005Metric', {'1': f'{n}_H', '2': f'{n}_TERM'},
             mpn='RC0402FR-0760R4L', mfr='YAGEO', fit='', note='Split termination: fit only on an unterminated bus'),
        Part('R?', 'Device:R_Small', '60R4', 'Resistor_SMD:R_0402_1005Metric', {'1': f'{n}_L', '2': f'{n}_TERM'},
             mpn='RC0402FR-0760R4L', mfr='YAGEO', fit='', note='Split termination: fit only on an unterminated bus'),
        C('C?', '4.7nF', f'{n}_TERM', 'GND', '0402', ''))


can_channel('CAN0', 'CAN0_TXD', 'CAN0_RXD', 'V1V8', 'CAN_STB')
can_channel('CAN1', 'CAN1_TXD', 'CAN1_RXD', 'V1V8', 'CAN_STB')
for n in ('CAN2', 'CAN3'):
    cn.add(U('Interface_CAN_LIN:MCP2517FD-xSL', 'MCP2518FD', 'Package_SO:SOIC-14_3.9x8.7mm_P1.27mm', {
        'TXCAN': f'{n}_TXD', 'RXCAN': f'{n}_RXD', 'CLKO/SOF': None, '~{INT}': f'{n}_INT_N',
        'OSC2': f'{n}_OSC2', 'OSC1': f'{n}_OSC1', 'VSS': 'GND', '~{INT1}/GPIO1': None,
        '~{INT0}/GPIO0/XSTBY': None, 'SCK': 'CANS_SCK', 'SDI': 'CANS_MOSI', 'SDO': f'{n}_SDO',
        '~{CS}': f'{n}_CS_N', 'VDD': 'V3V3_CAN'}, 'C626759', 'MCP2518FDT-H/SL', 'Microchip'),
        Part('Y?', 'Device:Crystal_GND24', '40MHz', 'Crystal:Crystal_SMD_3225-4Pin_3.2x2.5mm',
             {'1': f'{n}_OSC1', '3': f'{n}_OSC2', 'G': 'GND'}, lcsc='C18213370', mpn='K3A400001210', mfr='KYX',
             fit=FIT),
        c(f'{n}_OSC1', 'GND', '10pF'), c(f'{n}_OSC2', 'GND', '10pF'), c('V3V3_CAN', 'GND', '100nF'),
        r(f'{n}_CS_N', 'V3V3_CAN', '100k'),
        r(f'{n}_SDO', 'CANS_MISO', '33R'))   # SDO is tri-stated while CS is high; the series R also damps the edge
    can_channel(n, f'{n}_TXD', f'{n}_RXD', 'V3V3_CAN', 'GND')
cn.add(Part('J9', 'Connector_Generic:Conn_02x05_Odd_Even', 'Car CAN x4',
            'Connector_Molex:Molex_Micro-Fit_3.0_43045-1000_2x05_P3.00mm_Horizontal',
            {'1': 'CAN0_H', '6': 'CAN0_L', '2': 'CAN1_H', '7': 'CAN1_L', '3': 'CAN2_H', '8': 'CAN2_L',
             '4': 'CAN3_H', '9': 'CAN3_L', '5': 'GND', '10': 'GND'},
            lcsc='C122421', mpn='430451000', mfr='Molex', fit=FIT, note='Right-angle, through-hole'))


# =====================================================================================
# 5. LTE: M.2 Key B Cat-4 modem (the Nova Core's wwan sheet, unchanged parts)
# =====================================================================================
def tps62130(sh, vin, vout, en, tag):
    sh.add(U('Regulator_Switching:TPS62130', 'TPS62130', 'Package_DFN_QFN:VQFN-16-1EP_3x3mm_P0.5mm_EP1.68x1.68mm_ThermalVias',
             {'VIN': vin, 'EN': en, 'PG': None, 'FB': f'{tag}_FB', 'FSW': vin, 'DEF': 'GND',
              'SS/TR': f'{tag}_SS', 'VOS': vout, 'SW': f'{tag}_SW', 'GND': 'GND'},
             'C43590', 'TPS62130RGTR', 'TI', note='FSW high = 1.25 MHz'),
           Part('L?', 'Device:L', '2.2uH', 'Inductor_SMD:L_Changjiang_FNR4020S',
                {'1': f'{tag}_SW', '2': vout}, lcsc='C167825', mpn='FNR4020S2R2MT', mfr='Changjiang', fit=FIT),
           r(vout, f'{tag}_FB', '316k'), r(f'{tag}_FB', 'GND', '100k'),   # 3.33 V
           c(f'{tag}_SS', 'GND', '3.3nF'), r(en, 'GND', '100k'))
    cap_bank(sh, vin, [('10uF', '0603', 1), ('100nF', '0402', 1)])
    cap_bank(sh, vout, [('22uF', '0805', 2)])


m2 = sheet('wwan', 'LTE: M.2 Key B Cat-4 modem (Quectel EM05-G) + nano-SIM')
m2.note('Quectel EM05-G (M.2 3042, USB 2.0 on SMARC USB1 P65/P66). Card fitted at final assembly, not by JLC.\n'
        'Own 3.3 V (TPS62130), switched by the supervisor (EN_WWAN): off with the box, so it never drains the 12 V.\n'
        'FULL_CARD_POWER_OFF# accepts 1.19-4.4 V high: straight from SMARC GPIO0 (1.8 V). RESET#: open-collector NPN.\n'
        'Antennas (main, diversity, GNSS) plug onto the card; pigtails to the case. Budget: 2 A bursts on 3.3 V.')
tps62130(m2, 'V5', 'V3V3_WWAN', 'EN_WWAN', 'U33W')
mrows = list(csv.DictReader(open(os.path.join(HERE, '..', 'lib', 'm2_keyb_pinout.csv'))))
m2pins = {}
for row in mrows:
    pn = int(row['pin'])
    if 12 <= pn <= 19:
        continue
    sig = row['signal']
    m2pins[str(pn)] = 'V3V3_WWAN' if sig == '3.3V' else ('GND' if sig == 'GND' else None)
m2pins.update({'6': 'M2_FCPO_N', '7': 'WWAN_USB_P', '9': 'WWAN_USB_N', '8': 'M2_WDIS_N',
               '10': 'M2_LED_N', '23': 'M2_WAKE_N', '26': 'M2_WDIS2_N', '30': 'M2_SIM_RST_M',
               '32': 'M2_SIM_CLK_M', '34': 'M2_SIM_IO_M', '36': 'M2_SIM_VDD', '67': 'M2_RESET_N', 'MP': 'GND'})
m2.add(Part('J7', 'nova:M2_KEYB', 'M.2 Key B', 'nova:M.2_KeyB_LOTES_APCI0078-P002A', m2pins,
            lcsc='C841648', mpn='APCI0078-P002A', mfr='LOTES', fit=FIT),
       Part('H5', 'Mechanical:MountingHole_Pad', 'M.2 42mm nut', 'nova:SMT_Nut_M2_SMTSO2015',
            {'1': 'GND'}, lcsc='C2916320', mpn='SMTSO2015CTJ', mfr='Sinhoo', fit=FIT),
       Part('C?', 'Device:C_Polarized_Small', '220uF/6.3V', 'Capacitor_Tantalum_SMD:CP_EIA-3528-21_Kemet-B',
            {'1': 'V3V3_WWAN', '2': 'GND'}, lcsc='C79111', mpn='6TPE220MAZB', mfr='Panasonic', fit=FIT,
            note='Polymer, 35 mOhm: holds up the 2 A transmit bursts'),
       Part('D?', 'Device:D_TVS', 'SMF5.0A', 'Diode_SMD:D_SOD-123F', {'1': 'GND', '2': 'V3V3_WWAN'},
            lcsc='C193402', mpn='SMF5.0A', mfr='MDD', fit=FIT))
cap_bank(m2, 'V3V3_WWAN', [('1uF', '0402', 1), ('100nF', '0402', 1), ('33pF', '0402', 1), ('10pF', '0402', 1)])
m2.add(r('M2_WDIS_N', 'V1V8', '10k'), r('M2_WDIS2_N', 'V1V8', '10k'), r('M2_WAKE_N', 'V1V8', '10k'),
       Part('Q?', 'Transistor_BJT:MMBT3904', 'MMBT3904', 'Package_TO_SOT_SMD:SOT-23',
            {'B': 'M2_RESET_B', 'E': 'GND', 'C': 'M2_RESET_N'}, lcsc='C20526', mpn='MMBT3904', mfr='CJ', fit=FIT),
       r('M2_RESET', 'M2_RESET_B', '10k'), r('M2_RESET_B', 'GND', '100k'),
       Part('D?', 'Device:LED_Small', 'green LTE', 'LED_SMD:LED_0603_1608Metric', {'1': 'M2_LED_N', '2': 'M2_LED_A'},
            lcsc='C12624', mpn='KT-0603G', mfr='Hubei KENTO', fit=FIT),
       r('V3V3_WWAN', 'M2_LED_A', '1k'))
for sig in ('RST', 'CLK', 'IO'):
    m2.add(r(f'M2_SIM_{sig}_M', f'M2_SIM_{sig}', '22R'))
m2.add(Part('J8', 'Connector:SIM_Card_Shielded', 'Nano-SIM (LTE)', 'Connector_Card:nanoSIM_GCT_SIM8060-6-0-14-00',
            {'VCC': 'M2_SIM_VDD', 'RST': 'M2_SIM_RST', 'CLK': 'M2_SIM_CLK', 'GND': 'GND', 'VPP': None,
             'I/O': 'M2_SIM_IO', 'SH': 'GND'}, lcsc='C6296715', mpn='SIM8060-6-0-14-00-A', mfr='GCT', fit=FIT),
       Part('U?', 'Power_Protection:TPD4E05U06DQA', 'TPD4E05U06', 'Package_SON:USON-10_2.5x1.0mm_P0.5mm',
            {'D1+': 'M2_SIM_RST', 'D1-': 'M2_SIM_CLK', 'D2+': 'M2_SIM_IO', 'D2-': 'M2_SIM_VDD', 'GND': 'GND'},
            lcsc='C138714', mpn='TPD4E05U06DQAR', mfr='TI', fit=FIT),
       c('M2_SIM_VDD', 'GND', '100nF'))
