"""Part builders with JLC/LCSC codes. Codes are checked against live stock by check_bom.py."""
from gen import Part

# value -> (LCSC, MPN) ; UNI-ROYAL 0402 1% resistors, Samsung/Yageo MLCC
R0402 = {
    '0R': ('C17168', '0402WGF0000TCE'), '22R': ('C25092', '0402WGF220JTCE'),
    '33R': ('C25105', '0402WGF330JTCE'), '1k': ('C11702', '0402WGF1001TCE'),
    '2.2k': ('C25879', '0402WGF2201TCE'), '4.7k': ('C25900', '0402WGF4701TCE'),
    '5.1k': ('C25905', '0402WGF5101TCE'), '10R': ('C25077', '0402WGF100JTCE'),
    '10k': ('C25744', '0402WGF1002TCE'), '15k': ('C25756', '0402WGF1502TCE'),
    '16.9k': ('C25760', '0402WGF1692TCE'), '24.9k': ('C25874', '0402WGF2492TCE'),
    '39k': ('C25783', '0402WGF3902TCE'), '52.3k': ('C25796', '0402WGF5232TCE'),
    '100k': ('C25741', '0402WGF1003TCE'), '150k': ('C25755', '0402WGF1503TCE'),
    '200k': ('C25764', '0402WGF2003TCE'), '220k': ('C25767', '0402WGF2203TCE'),
    '243k': ('C25769', '0402WGF2433TCE'), '316k': ('C25778', '0402WGF3163TCE'),
    '1M': ('C26083', '0402WGF1004TCE'),
    # video card straps (TI MODE_SEL / IDX tables) and channel-monitor termination
    '100R': ('C25076', '0402WGF1000TCE'), '20k': ('C25765', '0402WGF2002TCE'),
    '40.2k': ('C25893', '0402WGF4022TCE'), '51.1k': ('C25904', '0402WGF5112TCE'),
    '73.2k': ('C26986', '0402WGF7322TCE'), '120k': ('C25750', '0402WGF1203TCE'),
    # display wake switch current limit (TPS1H000-Q1: I = 0.8 V x 600 / R)
    '3.3k': ('C25890', '0402WGF3301TCE'),
    # expansion connector: 12 V current limit (TPS1H200A-Q1: I = 0.8 V x 2500 / R)
    '2k': ('C4109', '0402WGF2001TCE'),
    # dongle VBUS switch limit (TPS2553: 43.2k = min 0.55 A, max 0.67 A)
    '43.2k': ('C25894', '0402WGF4322TCE'),
}
# precision divider for the 12V battery measurement (same parts as Nova Light)
R_PRECISION = {'160k 0.1%': ('C351679', 'PTFR0603B160KP9', 'R_0603_1608Metric'),
               '20k 0.1%': ('C2692703', 'PTFR0402B20K0P9', 'R_0402_1005Metric')}

CAP = {  # (value, size) -> (LCSC, MPN, voltage)
    ('10pF', '0402'): ('C32949', 'CL05C100JB5NNNC', '50V'),
    ('33pF', '0402'): ('C1562', '0402CG330J500NT', '50V'),
    ('47pF', '0402'): ('C1567', '0402CG470J500NT', '50V'),
    ('1nF', '0402'): ('C1523', '0402B102K500NT', '50V'),
    ('3.3nF', '0402'): ('C26404', 'CL05B332KB5NNNC', '50V'),
    ('4.7nF', '0402'): ('C1538', '0402B472K500NT', '50V'),
    ('6.8nF', '0402'): ('C318580', 'CL05B682KB5NNNC', '50V'),
    ('10nF', '0402'): ('C15195', 'CL05B103KB5NNNC', '50V'),
    ('100nF', '0402'): ('C1525', 'CL05B104KO5NNNC', '16V'),
    ('100nF', '0603'): ('C14663', 'CC0603KRX7R9BB104', '50V'),
    ('1uF', '0402'): ('C52923', 'CL05A105KA5NQNC', '25V'),
    ('4.7uF', '0603'): ('C19666', 'CL10A475KO8NNNC', '16V'),
    ('10uF', '0603'): ('C96446', 'CL10A106MA8NRNC', '25V'),
    ('22uF', '0805'): ('C45783', 'CL21A226MAQNNNE', '25V'),
    ('47uF', '0805'): ('C16780', 'CL21A476MQYNNNE', '6.3V'),
    ('10uF', '1206'): ('C13585', 'CL31A106KBHNNNE', '50V'),
    ('4.7uF', '1206'): ('C29823', '1206B475K500NT', '50V'),
    ('22uF', '0805_x5'): ('C45783', 'CL21A226MAQNNNE', '25V'),
    ('100nF', '0402_50V'): ('C307331', 'CL05B104KB54PNC', '50V'),
    ('47nF', '0603'): ('C1622', 'CL10B473KB8NNNC', '50V'),
}

FP_R = {'0402': 'Resistor_SMD:R_0402_1005Metric', '0603': 'Resistor_SMD:R_0603_1608Metric'}
FP_C = {'0402': 'Capacitor_SMD:C_0402_1005Metric', '0603': 'Capacitor_SMD:C_0603_1608Metric',
        '0805': 'Capacitor_SMD:C_0805_2012Metric', '1206': 'Capacitor_SMD:C_1206_3216Metric'}


def R(ref, val, a, b, fit='SPF', note=''):
    if val in R_PRECISION:
        lcsc, mpn, fp = R_PRECISION[val]
        return Part(ref, 'Device:R_Small', val, f'Resistor_SMD:{fp}', {'1': a, '2': b},
                    lcsc=lcsc, mpn=mpn, mfr='RESI', fit=fit, note=note)
    lcsc, mpn = R0402[val]
    return Part(ref, 'Device:R_Small', val, FP_R['0402'], {'1': a, '2': b},
                lcsc=lcsc, mpn=mpn, mfr='UNI-ROYAL', fit=fit, note=note)


def C(ref, val, a, b, size='0402', fit='SPF', note=''):
    lcsc, mpn, v = CAP[(val, size)]
    return Part(ref, 'Device:C_Small', f'{val}/{v}', FP_C[size.split('_')[0]], {'1': a, '2': b},
                lcsc=lcsc, mpn=mpn, mfr='Samsung' if mpn.startswith('CL') else ('FH' if mpn[:4] in ('0402', '1206') else 'YAGEO'), fit=fit, note=note)


def NFET(ref, g, d, s='GND', fit='SPF'):
    return Part(ref, 'Transistor_FET:2N7002', '2N7002', 'Package_TO_SOT_SMD:SOT-23',
                {'G': g, 'D': d, 'S': s}, lcsc='C8545', mpn='2N7002', mfr='JSCJ', fit=fit)


def PFET(ref, g, s, d, fit='SPF'):
    return Part(ref, 'Transistor_FET:AO3401A', 'AO3401A', 'Package_TO_SOT_SMD:SOT-23',
                {'G': g, 'S': s, 'D': d}, lcsc='C15127', mpn='AO3401A', mfr='AOS', fit=fit)


def load_switch(sheet, tag, vin, vout, en, fit='SPF', zener=False):
    """P-FET high-side switch, on when `en` (logic, active high) is high. Off by default."""
    g = f'{tag}_G'
    dn = f'{tag}_GD'
    sheet.add(PFET('Q?', g, vin, vout, fit),
              R('R?', '100k', vin, g, fit),           # gate pull-up: off by default
              R('R?', '10k', g, dn, fit),             # limits gate pull-down current
              NFET('Q?', en, dn, 'GND', fit),
              R('R?', '100k', en, 'GND', fit))        # enable pull-down
