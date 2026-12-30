"""Numeric property allowlist and read-only JSONL capture from a local VHAL forward."""
import json, socket, time, math, argparse, os
from pathlib import Path

ROOT = Path(__file__).resolve().parent
CAT = json.loads((ROOT.parent/'sim-app/src/main/assets/catalog.json').read_text())
PROPS = {p['name']: p for p in CAT['properties']}
ROLES = CAT['roles']
NAMES = {
    'gear':'drive.gear','valid':'drive.gearValid','speed':'drive.speedKmh','speedValid':'drive.speedValid',
    'odo':'drive.odometerKm','soc':'battery.socShown','usable':'battery.socUsable','energy':'battery.energyKwh',
    'range':'battery.rangeKm','capacity':'battery.capacityKwh','volts':'battery.packVolts','amps':'battery.packAmps',
    'pack':'battery.packKw','plug':'charge.plugged','charge':'charge.state','rate':'charge.powerKw','limit':'charge.limitPct',
    'outside':'climate.outsideC','lock':'lock.central','fan':'climate.fan','ac':'climate.ac','auto':'climate.auto',
    'driver':'climate.driverTempC','passenger':'climate.passengerTempC','wheel':'climate.wheelHeat',
    'leftSeat':'climate.driverSeatHeat','rightSeat':'climate.passengerSeatHeat',
    'temp':'BMS_BATTAVRGT','v12':'AMP_INTVOLT','v12b':'VCU_BATTVOLT','sun':'BMS_PVIU_ACTPOWER',
    'solarWh':'BMS_PVIU_ENERGYOVERALL','lux':'BCM_VEHAMBBRI','trunk':'PLGM_TRSTS','charged':'VCU_CHRGMODVEHTOTCHRGEGY',
    'mode':'FISKER_BUS2_VCU_VEHCHRGDCHGMOD',
}
for key in ('fl','fr','rl','rr','ql','qr','tailgate'):
    for suffix in ('sts','pos'): NAMES[key+suffix]='window.'+key+'.'+suffix
    if key in ('fl','fr','rl','rr'): NAMES[key]='door.'+key
for i,v in enumerate(('LE','MIDLE','MIDRI','RI')):
    NAMES['vent'+str(i)]='ECC_'+v+'OUTLLERIMOTACTVSTS'
    NAMES['up'+str(i)]='ECC_'+v+'OUTLUPDWNMOTACTVSTS'
def prop(name):
    p=PROPS[ROLES.get(name,name if name.startswith('FISKER_') else 'FISKER_BUS1_'+name)]
    assert p['area']=='GLOBAL' and p['type'] in ('INT32','FLOAT') and p['access']!='write'
    return p
FIELDS={k:prop(v) for k,v in NAMES.items()}
for p in PROPS.values():
    if 559940001<=p['id']<=559940011: FIELDS['counter'+str(p['id']-559940000)]=p
def getcmd(k):
    p=FIELDS[k]
    return 'GET'+p['type'][0]+' '+str(p['id'])
def value(s):
    try:
        n=float(s.removeprefix('OK '))
        if math.isfinite(n) and abs(n)<1e10:return n
    except ValueError: pass

class Link:
    def __init__(self,port):
        self.port=port
    def __enter__(self):
        self.sock=socket.create_connection(('127.0.0.1',self.port),2)
        self.reader=self.sock.makefile('rb')
        return self
    def __exit__(self,*args):
        self.reader.close()
        self.sock.close()
    def send(self,cmds):
        self.sock.sendall(('\n'.join(cmds)+'\n').encode('ascii'))
        out=[]
        for _ in cmds:
            line=self.reader.readline(8192)
            if not line: raise ConnectionError('Bridge closed')
            out.append(line.decode('ascii').strip())
        return out
    def sample(self,keys):
        return {k:n for k,r in zip(keys,self.send([getcmd(k) for k in keys])) if (n:=value(r)) is not None}

def capture(port,seconds,output):
    # No location, identifiers, media, commands, write requests or arbitrary property input.
    keys='gear valid speed speedValid odo soc usable pack volts amps temp v12 outside charge plug rate charged'.split()
    start=time.monotonic()
    with open(output,'x',opener=lambda name,flags:os.open(name,flags,0o600)) as file:
        while (t:=time.monotonic()-start)<seconds:
            with Link(port) as link:
                data={}
                for i in range(0,len(keys),12):
                    data.update(link.sample(keys[i:i+12]))
            if not data:raise ValueError('No readable fields')
            print(json.dumps(dict(t=round(t,3),values=data)),file=file,flush=True)
            time.sleep(max(0,2-(time.monotonic()-start-t)))

if __name__=='__main__':
    ap=argparse.ArgumentParser(description='Read-only capture. Supply an existing, authorized loopback bridge forward.')
    ap.add_argument('port',type=int)
    ap.add_argument('output')
    ap.add_argument('--seconds',type=int,default=60)
    a=ap.parse_args()
    capture(a.port,a.seconds,a.output)
