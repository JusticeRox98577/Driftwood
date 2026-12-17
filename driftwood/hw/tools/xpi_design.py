"""Nova Box (XPI-3576 edition): a small add-on board on the Geniatech XPI-3576's 40-pin header.

The XPI-3576 (Rockchip RK3576J, -40..85 C industrial, 12 V in, ~7 W, fanless, Android 14) is the computer. This board
adds only what the car needs:
  J1, the ONE car cable (12-pin Micro-Fit): 12 V from a fuse tap on an always-live fuse + four CAN buses
  12 V -> protection -> a high-side switch (the supervisor turns it on) -> J3 -> the XPI's own 12 V input
  always-on 5 V / 3.3 V (LMR36510 + ME6211) for the supervisor and the UWB module
  STM32G0B1 supervisor: turns the box on when the car wakes (CAN activity or the 12 V rising on the DC-DC), asks
    Android to shut down when the car sleeps, keeps everything off below 11.8 V
  four CAN channels, any bus, CAN FD to 5 Mbit/s: 4 x MCP2518FD on the header's SPI + 4 x TCAN1044AV
    (Android: SocketCAN can0..can3, driver mcp251xfd); the transceivers run from the XPI's 5 V on header pins 2/4
  UWB: a Qorvo DWM3001C module on this board, for CoastKey: always powered, UART to the XPI, wake line to the supervisor
The screen reaches the ICC through the XPI's USB-C (Nova Link over USB; Wi-Fi also works). This board does not touch USB.

HEADER PIN MAP IS PROVISIONAL: Raspberry Pi positions (Geniatech says the header is Pi-compatible). Confirm every signal
pin against Geniatech's XPI-3576 40-pin table before layout.
Edit this file, then run xpi_build.py.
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
pw = sheet('power', 'Power: 12 V in, switched 12 V to the XPI-3576, always-on 3.3 V')
pw.note('J1 is the only car cable: 12 V from a fuse tap on an ALWAYS-LIVE fuse (3 A fuse in the tap) + the four CAN buses.\n'
        'Q2 (P-FET high-side switch) gives the protected 12 V to the XPI-3576 on J3 when the supervisor sets XPI_PWR_EN;\n'
        'the XPI makes its own 5 V/3.3 V (about 0.6 A at 12 V flat out). Off, the add-on draws under 100 uA.')
pw.add(Part('J1', 'Connector_Generic:Conn_02x06_Odd_Even', 'Car: 12 V + CAN x4',
            'Connector_Molex:Molex_Micro-Fit_3.0_43045-1200_2x06_P3.00mm_Horizontal',
            {'1': 'V12_RAW', '7': 'V12_RAW', '2': 'CAN0_H', '8': 'CAN0_L', '3': 'CAN1_H', '9': 'CAN1_L',
             '4': 'CAN2_H', '10': 'CAN2_L', '5': 'CAN3_H', '11': 'CAN3_L', '6': 'GND', '12': 'GND'},
            lcsc='C277636', mpn='430451200', mfr='Molex', fit=FIT,
            note='1/7 = 12 V, 6/12 = GND, CAN pairs stacked (H top row, L bottom row)'),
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
# switched 12 V to the XPI-3576: P-FET high side, gate pulled down through 10k by the supervisor's N-FET (Vgs ~ -11 V),
# zener clamp on Vgs. Soft start: a Miller cap (47 nF + 1k, gate to drain, added at the end of this sheet) sets the
# output slew: at the plateau (Vgs ~ -3.7 V) the gate current is 8.3 V / 10k - 3.7 V / 100k = 0.79 mA, so
# dV/dt = 0.79 mA / 47 nF = 17 V/ms, 0 to 12 V in about 0.7 ms (a gate-source cap alone only delays turn-on; the
# output would still rise in ~4 us). The 1 uF gate-source cap keeps Q2 off when 12 V is first plugged in (the
# 47 nF to the still-0 V drain would otherwise pull the gate ~3.8 V below the source) and gives ~4 ms of delay.
pw.add(Part('Q2', 'Transistor_FET:Q_PMOS_GDS', 'AOD4185', 'Package_TO_SOT_SMD:TO-252-2',
            {'G': 'XPI_SW_G', 'S': 'V12', 'D': 'V12_XPI'}, lcsc='C400894', mpn='AOD4185', mfr='AOS', fit=FIT,
            note='High-side switch for the XPI-3576 (40 V, 40 A part; about 0.6 A here)'),
       r('V12', 'XPI_SW_G', '100k'), zener('V12', 'XPI_SW_G', '15V'), c('V12', 'XPI_SW_G', '1uF'),
       r('XPI_SW_G', 'XPI_SW_D', '10k'), NFET('Q?', 'XPI_PWR_EN', 'XPI_SW_D', 'GND', FIT),
       r('XPI_PWR_EN', 'GND', '100k'),
       Part('J3', 'Connector_Generic:Conn_02x02_Odd_Even', '12 V to XPI-3576',
            'Connector_Molex:Molex_Micro-Fit_3.0_43045-0400_2x02_P3.00mm_Horizontal',
            {'1': 'V12_XPI', '2': 'V12_XPI', '3': 'GND', '4': 'GND'}, lcsc='C122413', mpn='430450400', mfr='Molex',
            fit=FIT, note='Short lead to the XPI 12 V DC jack (5.5 x 2.1 mm plug). 1/2 = 12 V, 3/4 = GND'))
cap_bank(pw, 'V12_XPI', [('10uF', '1206', 1), ('100nF', '0603', 1)])
pw.add(r('V5', 'V5_ADC', '100k'), r('V5_ADC', 'GND', '100k'))   # the XPI's 5 V on the header: shows it is up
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
# 12 V measurement (battery protection: the supervisor keeps the box off below ~11.8 V)
pw.add(r('V12', 'V12_ADC', '200k'), r('V12_ADC', 'GND', '15k'), c('V12_ADC', 'GND', '100nF'))
# (added last so the earlier reference numbers stay put)
# Q2 soft start: Miller cap gate -> drain, 1k on the gate side (see above)
pw.add(r('XPI_SW_G', 'XPI_SW_M', '1k'), c('XPI_SW_M', 'V12_XPI', '47nF', '0603'))
# LMR36510 input caps at its VIN (2/3) and PGND (1) pins (data sheet 11.1): 100 nF next to the pins, 10 uF beside it
pw.add(c('V12', 'GND', '10uF', '1206'), c('V12', 'GND', '100nF', '0402_50V'))

# =====================================================================================
# 2. Supervisor
# =====================================================================================
sv = sheet('supervisor', 'Supervisor: on with the car, clean shutdown, off under 100 uA')
sv.note('STM32G0B1 on the always-on 3.3 V. Car awake = CAN0 traffic (its transceiver stays on the always-on rails in\n'
        'standby; a frame on the bus pulls CAN0_WAKE low) or the 12 V above ~13.2 V (the car\'s DC-DC charging).\n'
        'Then the XPI on (XPI_PWR_EN high). Car asleep: tell Android over the UART (Nova shuts it down), wait for the\n'
        'heartbeat to stop (max 30 s), then the XPI off. Never on below 11.8 V. USART1 PB6/PB7 to the header UART.')
sv.add(U('MCU_ST_STM32G0:STM32G0B1CBTx', 'STM32G0B1CBT6', 'Package_QFP:LQFP-48_7x7mm_P0.5mm', {
    'PC13': None, 'PC14': None, 'PC15': None, 'VBAT': 'V3V3_AON', 'VREF+': 'V3V3_AON', 'VDD': 'V3V3_AON',
    'VSS': 'GND', 'PF0': None, 'PF1': 'LED_STATUS', 'PF2': 'SUP_NRST',
    'PA0': 'CAN0_WAKE', 'PA1': 'V12_ADC', 'PA2': 'CAN0_STB', 'PA3': None, 'PA4': 'V5_ADC',
    'PA5': 'UWB_WAKE', 'PA6': None, 'PA7': None, 'PB0': None, 'PB1': None, 'PB2': None, 'PB12': None,
    'PB10': None, 'PB11': None, 'PB13': None, 'PB14': None, 'PB15': None, 'PA8': 'HOST_ALIVE',
    'PA9/UCPD1_DBCC1': None, 'PC6': 'XPI_PWR_EN', 'PC7': None, 'PA10/UCPD1_DBCC2': None,
    'PA9/PA11': None, 'PA10/PA12': None, 'PA13': 'SUP_SWDIO', 'PA14': 'SUP_SWCLK',
    'PA15': None, 'PD0': None, 'PD1': None, 'PD2': None, 'PD3': None,
    'PB3': None, 'PB4': None, 'PB5': None, 'PB6': 'SUP_TX_HOST', 'PB7': 'HOST_TX_SUP',
    'PB8': None, 'PB9': None}, 'C2847904', 'STM32G0B1CBT6', 'ST'))
cap_bank(sv, 'V3V3_AON', [('100nF', '0402', 3), ('4.7uF', '0603', 1)])
sv.add(c('SUP_NRST', 'GND', '100nF'),
       Part('J?', 'Connector:Conn_ARM_SWD_TagConnect_TC2030-NL', 'SWD supervisor',
            'Connector:Tag-Connect_TC2030-IDC-NL_2x03_P1.27mm_Vertical',
            {'VCC': 'V3V3_AON', 'SWDIO': 'SUP_SWDIO', '~{RESET}': 'SUP_NRST', 'SWCLK': 'SUP_SWCLK',
             'GND': 'GND', 'SWO': None}, fit='', note='Pads only; no part placed'),
       Part('D?', 'Device:LED_Small', 'green', 'LED_SMD:LED_0603_1608Metric', {'2': 'LED_STATUS_R', '1': 'GND'},
            lcsc='C12624', mpn='KT-0603G', mfr='Hubei KENTO', fit=FIT),
       r('LED_STATUS', 'LED_STATUS_R', '1k'),
       # the header side is unpowered while the ROCK is off: series 1k so neither side back-powers the other
       r('SUP_TX_HOST', 'HDR_UART_RX', '1k'), r('HDR_UART_TX', 'HOST_TX_SUP', '1k'), r('HOST_TX_SUP', 'V3V3_AON', '100k'),
       r('HDR_ALIVE', 'HOST_ALIVE', '1k'), r('HOST_ALIVE', 'GND', '100k'),
       r('CAN0_STB', 'V3V3_AON', '100k'))   # standby (listen for wake) until the supervisor says otherwise

# =====================================================================================
# 3. The 40-pin header (XPI-3576). PROVISIONAL pin map: Raspberry Pi positions; confirm with Geniatech's table.
# =====================================================================================
hd = sheet('header', 'XPI-3576 40-pin header')
hd.note('Socket on the underside of this board, onto the XPI-3576 pins. 5 V on 2/4 is the XPI\'s OUTPUT (feeds only the\n'
        'CAN parts here, ~150 mA). 3.3 V I/O. PROVISIONAL, Raspberry Pi positions: SPI 19/21/23 + CE0 24, CE1 26,\n'
        'cs-gpios 29/31; INT 7/13/16/18; UART on 8/10 to the supervisor; second UART on 32/33 to the UWB module;\n'
        'heartbeat 37, UWB reset 36. Confirm with Geniatech\'s XPI-3576 40-pin table before layout.')
hdr = {str(i): None for i in range(1, 41)}
for g in (6, 9, 14, 20, 25, 30, 34, 39):
    hdr[str(g)] = 'GND'
hdr.update({'2': 'V5', '4': 'V5',
            '19': 'SPI_MOSI', '21': 'SPI_MISO', '23': 'SPI_SCK', '24': 'CAN0_CS_N', '26': 'CAN1_CS_N',
            '29': 'CAN2_CS_N', '31': 'CAN3_CS_N',
            '7': 'CAN0_INT_N', '13': 'CAN1_INT_N', '16': 'CAN2_INT_N', '18': 'CAN3_INT_N',
            '8': 'HDR_UART_TX', '10': 'HDR_UART_RX',                     # to the supervisor
            '32': 'HDR_UWB_TX', '33': 'HDR_UWB_RX',                      # to the UWB module
            '37': 'HDR_ALIVE', '36': 'HDR_UWB_RESET_N'})
hd.add(Part('J2', 'Connector_Generic:Conn_02x20_Odd_Even', 'XPI-3576 header',
            'Connector_PinSocket_2.54mm:PinSocket_2x20_P2.54mm_Vertical_SMD', hdr,
            lcsc='C5249780', mpn='PM254VS-12-40-H85', mfr='BOOMELE', fit=FIT, note='Female 2x20, 8.5 mm, underside'))

# =====================================================================================
# 4. CAN: four channels, any bus
# =====================================================================================
cn = sheet('can', 'CAN: four channels, any bus, CAN FD to 5 Mbit/s')
cn.note('All four the same: MCP2518FD (SPI, 40 MHz crystal) + TCAN1044AV, so any J1 pair can go on any car bus; bit\n'
        'rate and listen-only are set in software. Android: can0..can3 (mcp251xfd). Controllers on V3V3_CAN (own LDO\n'
        'on the switched 5 V); transceivers 1-3 on the switched 5 V. CAN0\'s transceiver is on the always-on rails\n'
        'in standby (STB from the supervisor) so bus traffic wakes the box; 1k on its RXD to the controller.\n'
        'No termination fitted (the car\'s buses are terminated); DNP split 120-ohm pads per channel for the bench.')
cn.add(U('Regulator_Linear:ME6211C33M5', 'ME6211C33', 'Package_TO_SOT_SMD:SOT-23-5',
         {'V_{IN}': 'V5', 'CE': 'V5', 'V_{SS}': 'GND', 'V_{OUT}': 'V3V3_CAN'}, 'C82942', 'ME6211C33M5G-N', 'MICRONE',
         note='3.3 V for the four MCP2518FDs (~40 mA)'),
       c('V5', 'GND', '1uF'), c('V3V3_CAN', 'GND', '4.7uF', '0603'))
for ch in range(4):
    n = f'CAN{ch}'
    aon = ch == 0
    vcc, vio = ('V5_AON', 'V3V3_AON') if aon else ('V5', 'V3V3_CAN')
    rxd_x = 'CAN0_WAKE' if aon else f'{n}_RXD'
    cn.add(U('Interface_CAN_LIN:MCP2517FD-xSL', 'MCP2518FD', 'Package_SO:SOIC-14_3.9x8.7mm_P1.27mm', {
        'TXCAN': f'{n}_TXCAN', 'RXCAN': f'{n}_RXD', 'CLKO/SOF': None, '~{INT}': f'{n}_INT_N',
        'OSC2': f'{n}_OSC2', 'OSC1': f'{n}_OSC1', 'VSS': 'GND', '~{INT1}/GPIO1': None,
        '~{INT0}/GPIO0/XSTBY': None, 'SCK': 'SPI_SCK', 'SDI': 'SPI_MOSI', 'SDO': f'{n}_SDO',
        '~{CS}': f'{n}_CS_N', 'VDD': 'V3V3_CAN'}, 'C626759', 'MCP2518FDT-H/SL', 'Microchip'),
        Part('Y?', 'Device:Crystal_GND24', '40MHz', 'Crystal:Crystal_SMD_3225-4Pin_3.2x2.5mm',
             {'1': f'{n}_OSC1', '3': f'{n}_OSC2', 'G': 'GND'}, lcsc='C18209102', mpn='K3A400000810', mfr='KYX',
             fit=FIT),
        c(f'{n}_OSC1', 'GND', '10pF'), c(f'{n}_OSC2', 'GND', '10pF'), c('V3V3_CAN', 'GND', '100nF'),
        r(f'{n}_CS_N', 'V3V3_CAN', '100k'), r(f'{n}_SDO', 'SPI_MISO', '33R'),
        r(f'{n}_TXCAN', f'{n}_TXD', '1k' if aon else '0R'),
        r(f'{n}_TXD', vio, '10k'),
        U('Interface_CAN_LIN:TJA1051T-3', 'TCAN1044AV', 'Package_SO:SOIC-8_3.9x4.9mm_P1.27mm', {
            'TXD': f'{n}_TXD', 'GND': 'GND', 'VCC': vcc, 'RXD': rxd_x, 'VIO': vio,
            'CANL': f'{n}_L', 'CANH': f'{n}_H', 'S': 'CAN0_STB' if aon else 'GND'}, 'C3234993', 'TCAN1044AVDRQ1', 'TI',
            note='Same pinout as TJA1051T/3 (pin 8 = STB); CAN FD 5 Mbit/s'),
        c(vcc, 'GND', '100nF'), c(vio, 'GND', '100nF'),
        Part('D?', 'nova:PESD1CAN', 'PESD1CAN', 'Package_TO_SOT_SMD:SOT-23',
             {'1': f'{n}_L', '2': f'{n}_H', '3': 'GND'}, lcsc='C15771', mpn='PESD1CAN,215', mfr='Nexperia', fit=FIT),
        Part('R?', 'Device:R_Small', '60R4', 'Resistor_SMD:R_0402_1005Metric', {'1': f'{n}_H', '2': f'{n}_TERM'},
             mpn='RC0402FR-0760R4L', mfr='YAGEO', fit='', note='Split termination: fit only on an unterminated bus'),
        Part('R?', 'Device:R_Small', '60R4', 'Resistor_SMD:R_0402_1005Metric', {'1': f'{n}_L', '2': f'{n}_TERM'},
             mpn='RC0402FR-0760R4L', mfr='YAGEO', fit='', note='Split termination: fit only on an unterminated bus'),
        C('C?', '4.7nF', f'{n}_TERM', 'GND', '0402', ''))
    if aon:   # always-on transceiver to the switched controller: 1k so it cannot back-power it
        cn.add(r('CAN0_WAKE', 'CAN0_RXD', '1k'))


# =====================================================================================
# 5. UWB: Qorvo DWM3001C on board (CoastKey)
# =====================================================================================
uw = sheet('uwb', 'UWB: Qorvo DWM3001C (CoastKey)')
uw.note('The DWM3001CDK\'s module, soldered here: no dev kit, no cable. Always powered (own LDO on V5_AON, the module\n'
        'takes 2.5-3.6 V) so it can see a key arriving while the car and the ROCK sleep; P0.20 -> UWB_WAKE tells the\n'
        'supervisor to start the box. Data: UART (P0.06 = TX, P1.08 = RX) to the ROCK\'s second header UART,\n'
        '1k in series both ways (the ROCK side is unpowered while parked). The DK talks over USB (2fe3:0101, CDC); on\n'
        'this board CoastKey\'s firmware uses the UART instead: the CoastPlay owner builds it for these pins.\n'
        'USB pads (VUSB/D+/D-) and SWD pads for flashing on the bench. RESET from a ROCK GPIO (open drain via BSS138).\n'
        'ANTENNA: the module sits on the board edge, antenna end overhanging or with no copper on any layer within\n'
        '10 mm each side and under it (datasheet 7.1); nothing metal over it in the case.\n'
        'Footprint: the Nova Core\'s nova:Qorvo_DWM3001C_LCC-48 (datasheet 8.2).')
uw.add(U('Regulator_Linear:ME6211C33M5', 'ME6211C33', 'Package_TO_SOT_SMD:SOT-23-5',
         {'V_{IN}': 'V5_AON', 'CE': 'V5_AON', 'V_{SS}': 'GND', 'V_{OUT}': 'V3V3_UWB'}, 'C82942', 'ME6211C33M5G-N',
         'MICRONE', note='UWB peaks ~150 mA'),
       c('V5_AON', 'GND', '1uF'), c('V3V3_UWB', 'GND', '10uF', '0603'), c('V3V3_UWB', 'GND', '100nF'),
       Part('U?', 'nova:DWM3001C', 'DWM3001C', 'nova:Qorvo_DWM3001C_LCC-48', {
           '1': 'GND', '11': 'GND', '21': 'GND', '38': 'GND', '48': 'GND', '12': 'V3V3_UWB',
           '2': 'UWB_SWCLK', '3': 'UWB_SWDIO', '47': 'UWB_RESET_N',
           '18': 'UWB_VUSB', '19': 'UWB_USB_N', '20': 'UWB_USB_P',
           '24': 'UWB_TX', '23': 'UWB_RX', '17': 'UWB_WAKE_M',
           **{str(n): None for n in (4, 5, 6, 7, 8, 9, 10, 13, 14, 15, 16, 22, 25, 26, 27, 28, 29, 30, 31, 32, 33,
                                      34, 35, 36, 37, 39, 40, 41, 42, 43, 44, 45, 46)}},
            lcsc='C6796910', mpn='DWM3001CTR13', mfr='Qorvo', fit=FIT, note='Consigned / global sourcing at JLC (LCSC stock 0)'),
       r('UWB_WAKE_M', 'UWB_WAKE', '1k'), r('UWB_WAKE', 'GND', '100k'),
       r('UWB_TX', 'HDR_UWB_RX', '1k'), r('HDR_UWB_TX', 'UWB_RX', '1k'), r('UWB_RX', 'V3V3_UWB', '100k'),
       r('UWB_RESET_N', 'V3V3_UWB', '10k'), c('UWB_RESET_N', 'GND', '100nF'),
       NFET('Q?', 'HDR_UWB_RESET_N_G', 'UWB_RESET_N', 'GND', FIT),
       r('HDR_UWB_RESET_N', 'HDR_UWB_RESET_N_G', '1k'), r('HDR_UWB_RESET_N_G', 'GND', '100k'),
       Part('J?', 'Connector:Conn_ARM_SWD_TagConnect_TC2030-NL', 'SWD UWB',
            'Connector:Tag-Connect_TC2030-IDC-NL_2x03_P1.27mm_Vertical',
            {'VCC': 'V3V3_UWB', 'SWDIO': 'UWB_SWDIO', '~{RESET}': 'UWB_RESET_N', 'SWCLK': 'UWB_SWCLK',
             'GND': 'GND', 'SWO': None}, fit='', note='Pads only; no part placed'),
       Part('J?', 'Connector_Generic:Conn_01x04', 'UWB USB pads', 'Connector_PinHeader_2.54mm:PinHeader_1x04_P2.54mm_Vertical',
            {'1': 'UWB_VUSB', '2': 'UWB_USB_N', '3': 'UWB_USB_P', '4': 'GND'}, fit='',
            note='Bench only, not fitted: 5 V, D-, D+, GND for the CoastKey loader (1x4 2.54 mm header or wires)'))

# =====================================================================================
# 6. Mounting holes (case standoffs), tied to GND
# =====================================================================================
mh = sheet('mech', 'Mounting holes')
for i in (1, 2):
    mh.add(Part(f'MH{i}', 'Mechanical:MountingHole_Pad', 'M2.5', 'MountingHole:MountingHole_2.7mm_M2.5_Pad_Via',
                {'1': 'GND'}, fit=FIT, note='Case standoff, GND'))
