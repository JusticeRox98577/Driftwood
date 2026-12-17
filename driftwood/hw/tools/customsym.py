"""Project symbols (library "nova") for parts KiCad's library does not have."""
import csv
import os

import gen
from sexpr import Sym as S, dump

FONT = [S('effects'), [S('font'), [S('size'), 1.27, 1.27]]]


def _prop(name, val, y, hide=False):
    eff = [S('effects'), [S('font'), [S('size'), 1.27, 1.27]]]
    if hide:
        eff.append([S('hide'), S('yes')])
    return [S('property'), name, val, [S('at'), 0, y, 0], eff]


def make_symbol(name, ref, units, footprint='', desc='', width=30.48):
    """units: list of pin lists [(number, name, etype)]; each unit drawn with pins split left/right."""
    node = [S('symbol'), name, [S('pin_names'), [S('offset'), 1.016]],
            [S('exclude_from_sim'), S('no')], [S('in_bom'), S('yes')], [S('on_board'), S('yes')],
            _prop('Reference', ref, 2.54), _prop('Value', name, 0),
            _prop('Footprint', footprint, -2.54, True), _prop('Datasheet', '', -5.08, True),
            _prop('Description', desc, -7.62, True)]
    for u, pins in enumerate(units, start=1):
        half = (len(pins) + 1) // 2
        left, right = pins[:half], pins[half:]
        rows = max(len(left), len(right))
        top = 2.54 * ((rows + 1) // 2)
        sub = [S('symbol'), f'{name}_{u}_1',
               [S('rectangle'), [S('start'), -width / 2, top + 2.54],
                [S('end'), width / 2, top - 2.54 * rows],
                [S('stroke'), [S('width'), 0.254], [S('type'), S('default')]],
                [S('fill'), [S('type'), S('background')]]]]
        for side, plist in ((-1, left), (1, right)):
            for i, (num, pname, et) in enumerate(plist):
                x = side * (width / 2 + 2.54)
                y = top - 2.54 * i
                sub.append([S('pin'), S(et), S('line'), [S('at'), x, y, 0 if side < 0 else 180],
                            [S('length'), 2.54], [S('name'), pname, FONT], [S('number'), num, FONT]])
        node.append(sub)
    return node


def register(name, node):
    gen.CUSTOM[name] = node


def build():
    # SMARC 2.1.1 module connector (314 pins), from the SGeT spec table 47
    here = os.path.dirname(os.path.abspath(__file__))
    rows = list(csv.DictReader(open(os.path.join(here, '..', 'lib', 'smarc_pinout.csv'))))
    def et(r):
        t = r['type']
        if t == 'gnd':
            return 'power_in'
        if t == 'power_in':
            return 'power_in'
        if t.startswith('nc'):
            return 'no_connect'
        return 'passive'
    def key(r):
        return (r['pin'][0], int(r['pin'][1:]))
    rows.sort(key=key)
    P = [(r['pin'], r['signal'].split(' / ')[0], et(r)) for r in rows if r['pin'][0] == 'P']
    Ss = [(r['pin'], r['signal'].split(' / ')[0], et(r)) for r in rows if r['pin'][0] == 'S']
    units = [P[:78], P[78:], Ss[:79], Ss[79:]]
    register('SMARC_MXM3', make_symbol('SMARC_MXM3', 'J', units, 'nova:SMARC_MXM3_Foxconn_AS0B826-S43B',
                                       'SMARC 2.1.1 module connector, 314 pins, MXM3 0.5 mm', width=45.72))
    # Nexperia PESD1CAN: two TVS from each CAN line to a common pin 3
    register('PESD1CAN', make_symbol('PESD1CAN', 'D', [[('1', 'CANL', 'passive'), ('3', 'GND', 'passive'),
                                                        ('2', 'CANH', 'passive')]],
                                     'Package_TO_SOT_SMD:SOT-23', 'CAN bus ESD protection', width=10.16))
    # M.2 Key B socket (67 contacts + 2 solder tabs), PCI-SIG WWAN names
    mrows = list(csv.DictReader(open(os.path.join(here, '..', 'lib', 'm2_keyb_pinout.csv'))))
    mp = []
    for r in mrows:
        n = int(r['pin'])
        if 12 <= n <= 19:
            continue
        sig = r['signal'].split(' (')[0].split(' / ')[0]
        t = 'power_in' if sig in ('3.3V', 'GND') else 'passive'
        mp.append((str(n), sig, t))
    mp.append(('MP', 'TAB', 'passive'))
    odd = [p for p in mp if p[0] != 'MP' and int(p[0]) % 2]
    even = [p for p in mp if p[0] != 'MP' and not int(p[0]) % 2] + [mp[-1]]
    register('M2_KEYB', make_symbol('M2_KEYB', 'J', [odd + even], 'nova:M.2_KeyB_LOTES_APCI0078-P002A',
                                    'M.2 Key B socket, 67 contacts', width=40.64))

    # ---- video card -----------------------------------------------------------------
    # TI DS90UB948-Q1 (WQFN-64 NKD), pinout from SNLS477D figure 5-1
    ub948 = {1: 'LOCK', 2: 'CAP_I2S', 3: 'VDDIO', 4: 'BISTC/INTB_IN', 5: 'BISTEN', 6: 'VDDL12_0',
             7: 'GPIO0/PASS', 8: 'GPIO1', 9: 'GPIO3', 10: 'GPIO2', 11: 'GPIO5_REG', 12: 'GPIO6_REG',
             13: 'GPIO8_REG', 14: 'GPIO7_REG', 15: 'GPIO9', 16: 'D_GPIO3', 17: 'D_GPIO2', 18: 'D_GPIO1',
             19: 'D_GPIO0', 20: 'VDD12_LVDS', 21: 'D7+', 22: 'D7-', 23: 'CLK2+', 24: 'CLK2-', 25: 'D6+',
             26: 'D6-', 27: 'D5+', 28: 'D5-', 29: 'D4+', 30: 'D4-', 31: 'VDD33_B', 32: 'VDDP12_LVDS',
             33: 'VDD25_CAP', 34: 'D3+', 35: 'D3-', 36: 'CLK1+', 37: 'CLK1-', 38: 'D2+', 39: 'D2-',
             40: 'D1+', 41: 'D1-', 42: 'D0+', 43: 'D0-', 44: 'VDDL12_1', 45: 'I2C_SCL', 46: 'I2C_SDA',
             47: 'IDX', 48: 'PDB', 49: 'RES0', 50: 'MODE_SEL1', 51: 'VDDP12_CH0', 52: 'VDDR12_CH0',
             53: 'RIN0+', 54: 'RIN0-', 55: 'CMF', 56: 'VDD33_A', 57: 'VDDR12_CH1', 58: 'RIN1+', 59: 'RIN1-',
             60: 'VDDP12_CH1', 61: 'MODE_SEL0', 62: 'CMLOUTP', 63: 'CMLOUTN', 64: 'RES1', 65: 'GND'}
    # TI DS90UB941AS-Q1 (VQFN-64 RTD), pinout from SNLS640C figure 6-1
    ub941 = {1: 'DSI1_D2N', 2: 'DSI1_D2P', 3: 'DSI1_D1N', 4: 'DSI1_D1P', 5: 'DSI1_D0N', 6: 'DSI1_D0P',
             7: 'DSI1_CLKN', 8: 'DSI1_CLKP', 9: 'VDD11_L', 10: 'REM_INTB', 11: 'REFCLK1', 12: 'VDD11_A',
             13: 'RES2', 14: 'GPIO0', 15: 'GPIO1', 16: 'VDDIO', 17: 'VDD11_P0', 18: 'MODE_SEL0', 19: 'IDX',
             20: 'LFT', 21: 'VDD11_HS1', 22: 'DOUT1-', 23: 'DOUT1+', 24: 'VDD18', 25: 'VDD11_S', 26: 'DOUT0-',
             27: 'DOUT0+', 28: 'VDD11_HS0', 29: 'RES0', 30: 'INTB', 31: 'PDB', 32: 'MODE_SEL1', 33: 'VDDIO',
             34: 'GPIO7_REG', 35: 'GPIO8_REG', 36: 'GPIO6_REG', 37: 'GPIO5_REG', 38: 'GPIO2', 39: 'GPIO3',
             40: 'RES1', 41: 'REFCLK0', 42: 'VDD11_L', 43: 'D_GPIO3', 44: 'D_GPIO2', 45: 'D_GPIO1',
             46: 'D_GPIO0', 47: 'I2C_SCL', 48: 'I2C_SDA', 49: 'LFDSI', 50: 'VDD11_P1', 51: 'DSI0_D3N',
             52: 'DSI0_D3P', 53: 'DSI0_D2N', 54: 'DSI0_D2P', 55: 'DSI0_D1N', 56: 'DSI0_D1P', 57: 'DSI0_D0N',
             58: 'DSI0_D0P', 59: 'DSI0_CLKN', 60: 'DSI0_CLKP', 61: 'VDD18', 62: 'DSI1_D3N', 63: 'DSI1_D3P',
             64: 'VDD11_DSI', 65: 'GND'}
    def pinlist(tab):
        out = []
        for n, nm in tab.items():
            t = 'power_in' if nm.startswith('VDD') or nm == 'GND' else 'passive'
            out.append((str(n), nm, t))
        return out
    p948 = pinlist(ub948)
    register('DS90UB948', make_symbol('DS90UB948', 'U', [p948],
             'Package_DFN_QFN:QFN-64-1EP_9x9mm_P0.5mm_EP7.15x7.15mm_ThermalVias',
             'TI FPD-Link III dual deserializer, OpenLDI out', width=35.56))
    register('DS90UB941AS', make_symbol('DS90UB941AS', 'U', [pinlist(ub941)],
             'Package_DFN_QFN:QFN-64-1EP_9x9mm_P0.5mm_EP7.5x7.5mm_ThermalVias',
             'TI MIPI DSI to dual FPD-Link III serializer', width=35.56))
    # TI TPS1H000-Q1 (HVSSOP-8 DGN), pinout from SLVSDO6E figure 4-1
    register('TPS1H000', make_symbol('TPS1H000', 'U', [[
        ('1', 'IN', 'input'), ('2', 'DIAG_EN', 'input'), ('3', 'FAULT', 'open_collector'), ('4', 'CL', 'passive'),
        ('9', 'PAD', 'passive'),
        ('8', 'VS', 'power_in'), ('7', 'OUT', 'passive'), ('6', 'GND', 'power_in'), ('5', 'DELAY', 'passive')]],
        'Package_SO:Texas_DGN0008D_VSSOP-8-1EP_3x3mm_P0.65mm_EP2x2.94mm_Mask1.57x1.89mm',
        'TI 40 V, 1 ohm smart high-side switch with adjustable current limit', width=17.78))
    # Rosenberger HSD 4-contact right-angle PCB plug (star quad: pairs 1/3? see video-card notes)
    register('HSD_4P', make_symbol('HSD_4P', 'J', [[('1', 'P1', 'passive'), ('2', 'P2', 'passive'),
                                                    ('3', 'P3', 'passive'), ('4', 'P4', 'passive'),
                                                    ('S', 'SHIELD', 'passive')]],
                                   'nova:HSD_Rosenberger_D4S20L-40MA5_Horizontal', 'HSD 4-pin PCB plug', width=12.7))
    # TI TPS2553 (SOT-23-6 DBV), pinout from SLVS841 table 5-1
    register('TPS2553', make_symbol('TPS2553', 'U', [[
        ('1', 'IN', 'power_in'), ('3', 'EN', 'input'), ('5', 'ILIM', 'passive'),
        ('6', 'OUT', 'passive'), ('4', 'FAULT', 'open_collector'), ('2', 'GND', 'power_in')]],
        'Package_TO_SOT_SMD:SOT-23-6', 'TI current-limited power switch, enable active high', width=15.24))
    # WCH CH334P USB 2.0 hub (QFN-16 3x3, EP = GND), pinout from the CH334/CH335 datasheet V2.91 figure 1-1
    register('CH334P', make_symbol('CH334P', 'U', [[
        ('1', 'XO', 'output'), ('2', 'XI', 'input'), ('13', 'RESET#/CDP', 'input'), ('14', 'PGANG', 'bidirectional'),
        ('15', 'V5', 'power_in'), ('16', 'VDD33', 'power_in'), ('17', 'GND', 'power_in'), ('12', 'DPU', 'bidirectional'),
        ('11', 'DMU', 'bidirectional'),
        ('10', 'DP1', 'bidirectional'), ('9', 'DM1', 'bidirectional'), ('8', 'DP2', 'bidirectional'),
        ('7', 'DM2', 'bidirectional'), ('6', 'DP3', 'bidirectional'), ('5', 'DM3', 'bidirectional'),
        ('4', 'DP4', 'bidirectional'), ('3', 'DM4', 'bidirectional')]],
        'Package_DFN_QFN:WCH_QFN-16-1EP_3x3mm_P0.5mm_EP1.8x1.8mm', 'WCH 4-port USB 2.0 high-speed hub', width=17.78))
    # TI DS90UB940N-Q1 (WQFN-64 NKD), pinout from SNLS641 section 5: pin-compatible with the DS90UB948 except pins
    # 20-43 (CSI-2 outputs and their 1.2 V supplies instead of OpenLDI; pin 33 is VDD12_CSI1, not a 2.5 V cap pin)
    ub940n = dict(ub948)
    ub940n.update({20: 'VDD12_CSI0', 21: 'CSI0_CLK-', 22: 'CSI0_CLK+', 23: 'CSI0_D0-', 24: 'CSI0_D0+',
                   25: 'CSI0_D1-', 26: 'CSI0_D1+', 27: 'CSI0_D2-', 28: 'CSI0_D2+', 29: 'CSI0_D3-', 30: 'CSI0_D3+',
                   32: 'VDDP12_CSI', 33: 'VDD12_CSI1', 34: 'CSI1_CLK-', 35: 'CSI1_CLK+', 36: 'CSI1_D0-',
                   37: 'CSI1_D0+', 38: 'CSI1_D1-', 39: 'CSI1_D1+', 40: 'CSI1_D2-', 41: 'CSI1_D2+', 42: 'CSI1_D3-',
                   43: 'CSI1_D3+'})
    register('DS90UB940N', make_symbol('DS90UB940N', 'U', [pinlist(ub940n)],
             'Package_DFN_QFN:QFN-64-1EP_9x9mm_P0.5mm_EP7.15x7.15mm_ThermalVias',
             'TI FPD-Link III dual-link to MIPI CSI-2 deserializer', width=35.56))
    # TI TS3USB221A (UQFN-10 RSE), pinout from SCDS297 table 4-1. OE active low; S low = 1D, high = 2D
    register('TS3USB221A', make_symbol('TS3USB221A', 'U', [[
        ('1', '1D+', 'bidirectional'), ('2', '1D-', 'bidirectional'), ('3', '2D+', 'bidirectional'),
        ('4', '2D-', 'bidirectional'), ('5', 'GND', 'power_in'), ('6', '~{OE}', 'input'), ('7', 'D-', 'bidirectional'),
        ('8', 'D+', 'bidirectional'), ('9', 'S', 'input'), ('10', 'VCC', 'power_in')]],
        'Package_DFN_QFN:Texas_UQFN-10_1.5x2mm_P0.5mm', 'TI USB 2.0 2:1 mux/demux switch', width=17.78))
    # Qorvo DWM3001C UWB module (LCC-48, 27.1 x 19.13), pinout from the DWM3001C data sheet rev B figure 1 / table 2.
    # Pin 18 is VUSB (figure 1); left open while the nRF USB is unused.
    dwm = {1: 'GND', 2: 'SWD_CLK', 3: 'SWD_DIO', 4: 'P0.10', 5: 'P0.09', 6: 'P0.17', 7: 'P0.14', 8: 'P0.22',
           9: 'P0.05', 10: 'P0.04', 11: 'GND', 12: 'VDD', 13: 'P0.12', 14: 'I2C0_SDA', 15: 'I2C0_SCL', 16: 'P0.21',
           17: 'P0.20', 18: 'VUSB', 19: 'USB_N', 20: 'USB_P', 21: 'GND', 22: 'P0.11', 23: 'P1.08', 24: 'P0.06',
           25: 'P1.01', 26: 'P0.13', 27: 'P1.09', 28: 'P1.00', 29: 'P1.05', 30: 'DW_GP5', 31: 'DW_GP6',
           32: 'P0.15', 33: 'P0.28', 34: 'P0.19', 35: 'DW_GP1', 36: 'DW_GP0', 37: 'P0.26', 38: 'GND', 39: 'P0.23',
           40: 'P0.07', 41: 'P0.27', 42: 'P0.31', 43: 'P0.30', 44: 'DW_GP3', 45: 'DW_GP2', 46: 'P0.02',
           47: 'RESET', 48: 'GND'}
    register('DWM3001C', make_symbol('DWM3001C', 'U', [pinlist(dwm)], 'nova:Qorvo_DWM3001C_LCC-48',
             'Qorvo UWB module: DW3110 + nRF52833 + antenna', width=30.48))
    # Expansion gold fingers: PCI Express x4 card-edge SHAPE, own pinout (see design.py sheet 10)
    register('EXP_FINGERS', make_symbol('EXP_FINGERS', 'J', [
        [(f'B{i}', EXP_PINS[f'B{i}'][0], 'passive') for i in range(1, 33)] +
        [(f'A{i}', EXP_PINS[f'A{i}'][0], 'passive') for i in range(1, 33)]],
        'nova:Expansion_GoldFingers_2x32_P1.0mm', 'Ocean Live expansion card edge, 2 x 32 contacts. NOT PCI Express',
        width=35.56))
    return gen.CUSTOM


def _exp_pins():
    """Expansion connector pinout: contact -> (pin name, net or None). B row = top side, A row = bottom side."""
    t = {}
    gnd = ['A1', 'B4', 'A4', 'B7', 'A7', 'B9', 'A9', 'B11', 'A11', 'B12', 'A12', 'B13', 'B14', 'B15', 'A15',
           'B18', 'A18', 'B21', 'A21', 'A24', 'B26', 'A26', 'A31', 'B32', 'A32']
    for k in gnd:
        t[k] = ('GND', 'GND')
    for k in ('B1', 'B2', 'A2', 'B3', 'A3'):
        t[k] = ('12V', 'EXP_12V')
    for k in ('B5', 'A5', 'B6', 'A6'):
        t[k] = ('5V', 'EXP_5V')
    for k in ('B8', 'A8'):
        t[k] = ('3V3', 'EXP_3V3')
    t['B10'] = ('3V3_AON', 'V3V3_EXP')
    t.update({'A13': ('USB_N', 'EXP_USB_N'), 'A14': ('USB_P', 'EXP_USB_P'),
              'B16': ('UART_TX', 'EXP_UART_TX'), 'B17': ('UART_RX', 'EXP_UART_RX'),
              'B19': ('GP_SCL', 'EXP_GP_SCL'), 'B20': ('GP_SDA', 'EXP_GP_SDA'),
              'B22': ('MGMT_SCL', 'EXP_MGMT_SCL'), 'B23': ('MGMT_SDA', 'EXP_MGMT_SDA'),
              'B24': ('INT_N', 'EXP_INT_N'), 'B25': ('RST_N', 'EXP_RST_N'), 'B31': ('PRSNT_N', 'EXP_PRSNT_N')})
    for r in 'AB':
        for i in range(1, 33):
            t.setdefault(f'{r}{i}', ('RSVD', None))
    return t


EXP_PINS = _exp_pins()


def write_library(path):
    node = [S('kicad_symbol_lib'), [S('version'), 20251024], [S('generator'), 'nova-gen'],
            [S('generator_version'), '10.0']] + list(gen.CUSTOM.values())
    open(path, 'w').write(dump(node) + '\n')
