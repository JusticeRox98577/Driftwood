"""Desktop console for one named, local Android AVD. No path to a vehicle or phone."""
import signal
import os, subprocess, threading, time, json, math, secrets, bisect, sys
from http.server import BaseHTTPRequestHandler,ThreadingHTTPServer
from telemetry import ROOT, Link, FIELDS, getcmd, value
from pathlib import Path
from collections import deque

ADB=Path(os.environ.get('ANDROID_HOME',Path.home()/'Library/Android/sdk'))/'platform-tools/adb'
HOST='127.0.0.1:8765'
TOKEN=secrets.token_hex(24)
SERIAL=os.environ.get('LAB_SERIAL','emulator-5554')
AVD=os.environ.get('LAB_AVD','icc-sim')
if not SERIAL.startswith('emulator-') or not SERIAL[9:].isdigit() or not AVD:
    raise ValueError('Choose a local emulator serial and AVD name')
def adb(*args):
    return subprocess.check_output([str(ADB),'-s',SERIAL,*args],timeout=7,text=True,stderr=subprocess.STDOUT).strip()
def verify():
    if adb('emu','avd','name').splitlines()[0]!=AVD or adb('shell','getprop','ro.hardware') not in ('ranchu','goldfish'):
        raise ValueError('Expected emulator '+AVD)
def number(n,low,high):
    v=float(n)
    if not low<=v<=high:raise ValueError('Value outside range')
    return v
def sensor(k,n):
    return f"SIM VALUE {FIELDS[k]['id']} {n}"
def checked(data):
    if not data or len(data)>50000:raise ValueError('Choose 1–50,000 frames')
    prev=-1
    clean=[]
    for f in data:
        t=number(f['t'],0,86400)
        if t<=prev:raise ValueError('Timestamps must increase')
        prev=t
        vals={k:number(v,-1e9,1e9) for k,v in f['values'].items() if k in FIELDS}
        if not vals:raise ValueError('No numeric lab signals')
        clean.append(dict(t=t,values=vals))
    offset=clean[0]['t']
    for f in clean:f['t']-=offset
    return clean

def audit(rows,cutoff=0):
    seen=set()
    out=[]
    end=-1
    for start,stop,km,source in sorted(rows):
        flags=[]
        if (start,stop) in seen:flags.append('Duplicate')
        if start<end:flags.append('Overlap')
        if stop<=start or km<0:flags.append('Invalid')
        elif km*3600000/(stop-start)>250:flags.append('Speed check')
        seen.add((start,stop))
        end=max(end,stop)
        out.append(dict(start=start,end=stop,km=km,source=source,flags=flags,included=bool(cutoff and start>=cutoff and km>0)))
    return dict(rows=out[::-1],chargeEnd=cutoff,total=sum(x['km'] for x in out if x['included']))
def trips():
    verify()
    lines=adb('shell','logcat','-d','-v','raw','--pid='+adb('shell','pidof','org.oceanlive.nova'),'-s','LabTrips:I').splitlines()
    if 'done' not in lines:raise ValueError('No trip snapshot. Restart the lab build of Driftwood.')
    return latestAudit(lines)
def latestAudit(lines):
    end=max(i for i,l in enumerate(lines) if l=='done')
    start=max(i for i,l in enumerate(lines[:end]) if l.startswith('start '))
    rows=[]
    for l in lines[start+1:end]:
        a,b,c,d=l.split()
        rows.append((int(a),int(b),float(c),'Odometer' if d=='true' else 'Speed'))
    return audit(rows,int(lines[start].split()[1]))

RANGES={'temp':(-30,70),'v12':(9,16),'sun':(0,500),'lux':(0,25400),'driver':(16,30),'passenger':(16,30),
        'fan':(0,7),'limit':(50,100),'leftSeat':(1,4),'rightSeat':(1,4),'ac':(0,1),'auto':(0,1),'wheel':(0,1),
        **{k:(0,1) for k in ('fl','fr','rl','rr','trunk')}}
KEYS={'play':85,'next':87,'back':88,'louder':24,'softer':25,'mute':164}
PROFILES={
 'City loop':[(0,'D',0,None),(2,'D',46,None),(14,'D',0,22),(18,'D',0,None),(24,'D',63,None),(43,'D',0,19),(49,'P',0,None)],
 'Highway':[(0,'D',105,None),(55,'D',60,24),(60,'D',60,None),(74,'D',0,27),(80,'P',0,None)],
 'Charge & drive':[(0,'P',0,None,'charge'),(50,'P',0,None,'unplug'),(57,'D',75,None),(110,'D',0,30),(118,'P',0,None)],
 'Trip boundary':[(0,'D',70,None),(48,'P',0,None),(75,'D',55,None),(130,'P',0,None),(320,'D',80,None),(380,'P',0,None),(570,'P',0,None)],
 'Bridge loss':[(0,'D',52,None),(15,'D',52,None,'drop'),(40,'D',0,18),(46,'P',0,None)]
}
class Lab:
    def __init__(self):
        self.lock=threading.RLock()
        self.face=0;self.indicators=0
        self.port=None;self.quarter=True;self.displays=0;self.body=False
        self.values={};self.history=deque(maxlen=120);self.error='Connecting'
        self.frames=[];self.record=None;self.replay=None;self.index=0;self.playtime=0;self.paused=False;self.speed=1
        self.profile=None;self.step=0;self.events=deque(maxlen=10)
        self.readAt=0;self.nextRecord=0;self.offline=0;self.last=time.monotonic()
        self.pack='auto';self.rate=11;self.target=0;self.road=False
    def send(self,*commands,read=False):
        if not self.port:
            verify()
            port=int(adb('forward','tcp:0','tcp:8899'))
            raw=adb('shell','settings','get','global','ocean_lab_stack')
            self.displays=int(raw) if raw in ('0','1','2') else 1
            for attr,key in [('face','ocean_lab_face'), ('indicators','ocean_lab_indicators')]:
                raw=adb('shell','settings','get','global',key)
                setattr(self,attr,int(raw) if raw.isdigit() else 0)
            try:
                with Link(port) as init:
                    if init.send(['SIM LAB'])!=['OK ocean-lab-1']:raise ValueError('Lab simulator required')
                    init.send(['SIM QUARTER '+str(int(self.quarter))])
                self.port=port
            except Exception:
                adb('forward','--remove','tcp:'+str(port))
                raise
        try:
            with Link(self.port) as conn:
                if conn.send(['SIM LAB'])!=['OK ocean-lab-1']:raise ValueError('Lab simulator required')
                if read:return conn.sample(FIELDS)
                for reply in conn.send(commands):
                    if not reply.startswith('OK'):raise ValueError(reply)
        except OSError:
            port,self.port=self.port,None
            if port:adb('forward','--remove','tcp:'+str(port))
            raise
    def controls(self,k,v):
        if k=='gear' and v in ['P','R','N','D']:
            if v!='P' and self.values.get('plug')==2:raise ValueError('Unplug the simulated charge cable first')
            self.target=0;self.pack='auto'
            return ['SIM SPEED 0','SIM PACK auto','SIM GEAR '+v]
        if k=='speed':
            self.target=number(v,0,220)
            return [f'SIM SPEED {self.target}']
        if k=='pack':
            self.pack='auto' if v=='auto' else number(v,-300,180)
            return [f'SIM PACK {self.pack}']
        if k=='rate':
            self.rate=number(v,0,250)
            return [f'SIM RATE {self.rate}']
        if k=='road':self.road=bool(int(v))
        if k=='quarter':
            self.quarter=bool(int(v))
            return ['SIM QUARTER '+str(int(self.quarter))]
        if k=='body':self.body=bool(int(v))
        if k=='charge' and v==1 and self.values.get('gear')!=1:raise ValueError('Select Park before charging')
        if k in ('soc','outside','plug','charge','lock','body','road','odo','solarwh','outage'):
            lo,hi={'soc':(0,100),'outside':(-40,60),'odo':(0,2e6),'solarwh':(0,1.6e7),'outage':(0,120)}.get(k,(0,1))
            n=number(v,lo,hi)
            if k=='outage':self.offline=time.monotonic()+n
            return [f'SIM {k.upper()} {n}']
        if k in RANGES:
            n=number(v,*RANGES[k])
            return [sensor(k,n)]+([sensor('v12b',n)] if k=='v12' else [])
        if k in ('flpos','frpos','rlpos','rrpos','qlpos','qrpos','tailgatepos'):
            return [f'SIM WINDOW {k[:-3]} {number(v,0,100)}']
        if k in ('vent0','vent1','vent2','vent3'):
            return [sensor(k,number(v,0,12)),sensor('up'+k[-1],6 if int(v) else 0)]
        raise ValueError('Unknown setting')
    def action(self,k,v):
        now=time.monotonic()
        if k=='audit':return trips()
        if k=='record':
            if self.replay is not None:raise ValueError('Stop replay first')
            self.frames=[];self.record=now;self.nextRecord=0
        elif k=='save':
            self.record=None
            if self.frames:
                folder=ROOT/'recordings';folder.mkdir(exist_ok=True)
                (folder/time.strftime('%Y%m%d-%H%M%S.jsonl')).write_text(''.join(json.dumps(f)+'\n' for f in self.frames))
        elif k=='load':
            if self.record is not None or self.replay is not None:raise ValueError('Stop recording or playback first')
            self.frames=checked(v)
            self.playtime=0
        elif k=='play':
            if self.record is not None or not self.frames:raise ValueError('Stop recording or load a trace')
            self.action('stop',0)
            self.speed=number(v,0.25,16)
            self.replay=now;self.last=now;self.paused=False;self.playtime=0;self.index=-1
        elif k=='pause' and self.replay is not None:self.paused=not self.paused
        elif k=='seek' and self.replay is not None:self.playtime=number(v,0,self.frames[-1]['t']);self.index=-1
        elif k in ('stop','reset'):
            self.send('SIM FRAME','SIM OUTAGE 0','SIM PACK auto','SIM GEAR P','SIM SPEED 0','SIM CHARGE 0','SIM PLUG 0',*(['SIM RESET'] if k=='reset' else []))
            self.profile=None;self.replay=None;self.paused=False;self.target=0;self.pack='auto';self.offline=0
            if k=='reset':self.history.clear();self.rate=11;self.road=False;self.body=False
        elif self.replay is not None:raise ValueError('Stop replay before editing inputs')
        elif k=='scenario' and v in PROFILES:
            self.action('stop',0)
            self.profile=v;self.started=now;self.step=0
        elif k=='key' and v in KEYS:
            verify();adb('shell','input','keyevent',str(KEYS[v]))
        elif k=='restart':
            verify()
            adb('shell','am','start','-S','-n','org.oceanlive.nova/.ui.MainActivity')
        elif k in ('face','lamp','mode','blink','clearLamps'):
            verify()
            if k=='face':
                if v not in (0,1):raise ValueError('Choose Ocean or SuperNova')
                adb('shell','settings','put','global','ocean_lab_face',str(int(v)))
                self.face=int(v)
            else:
                flags=self.indicators
                if k=='clearLamps': flags=0
                elif k=='lamp' and v in (4,8,16,128,256): flags ^= int(v)
                elif k=='mode' and v in (0,1,2): flags=(flags & ~96) | (int(v)<<5)
                elif k=='blink' and v in (0,1,2,3):flags=(flags & ~3) | int(v)
                else: raise ValueError('Unknown cluster input')
                adb('shell','settings','put','global','ocean_lab_indicators',str(flags))
                self.indicators=flags
        elif k=='displays':
            verify()
            if v not in (0,1,2):raise ValueError('Choose cockpit, center and climate, or center screen')
            adb('shell','settings','put','global','ocean_lab_stack',str(int(v)))
            self.displays=int(v)
        else:
            if self.profile:raise ValueError('Stop scenario before editing inputs')
            self.send(*self.controls(k,v))
        self.events.appendleft(time.strftime('%H:%M:%S')+'  '+k+' '+(str(v) if k!='load' else str(len(self.frames))+' samples'))
        self.readAt=0
        return {}
    def tick(self,now):
        dt=now-self.last;self.last=now
        if self.profile:
            steps=PROFILES[self.profile]
            while self.step<len(steps) and steps[self.step][0]<=now-self.started:
                t,g,s,p,*extra=steps[self.step]
                self.send(f'SIM GEAR {g}',f'SIM SPEED {s}','SIM PACK '+('auto' if p is None else str(p)))
                self.target=s;self.pack='auto' if p is None else p
                if extra==['drop']:self.send('SIM OUTAGE 10');self.offline=now+10
                if extra==['charge']:self.send('SIM RATE 95','SIM CHARGE 1');self.rate=95
                if extra==['unplug']:self.send('SIM PLUG 0')
                self.events.appendleft(f'{t}s  {g} • {s} km/h')
                self.step+=1
            if self.step==len(steps):self.profile=None
        if self.replay is not None:
            if not self.paused:self.playtime=min(self.playtime+dt*self.speed,self.frames[-1]['t'])
            j=max(0,bisect.bisect_right(self.frames,self.playtime,key=lambda x:x['t'])-1)
            if self.index!=j:
                vals=self.frames[j]['values']
                self.send('SIM FRAME '+' '.join(str(FIELDS[k]['id'])+':'+str(n) for k,n in vals.items()))
                self.index=j
            if j==len(self.frames)-1:self.paused=True
        if now>=self.readAt:
            self.values=self.send(read=True);self.readAt=now+0.45
            self.history.append([self.values.get(k) for k in ('speed','pack','soc')])
            if self.record is not None and now>=self.nextRecord and self.values:
                self.frames.append(dict(t=round(now-self.record,3),values=self.values))
                self.nextRecord=now+0.95
                if len(self.frames)>=50000:self.action('save',0)
            self.error=''
    def loop(self):
        while True:
            with self.lock:
                try:self.tick(time.monotonic())
                except Exception as exc:self.error=str(exc);self.values={};self.readAt=time.monotonic()+2
            time.sleep(.12)
    def status(self):
        now=time.monotonic()
        return dict(values=self.values,history=list(self.history),error=self.error,offline=max(0,round(self.offline-now,1)),
                    body=self.body,quarter=self.quarter,displays=self.displays,face=self.face,indicators=self.indicators,target=self.target,pack=self.pack,rate=self.rate,profile=self.profile,road=self.road,
                    elapsed=int(now-self.started) if self.profile else 0,profiles={k:v[-1][0] for k,v in PROFILES.items()},
                    recording=self.record is not None,playing=self.replay is not None,paused=self.paused,
                    time=self.playtime,duration=self.frames[-1]['t'] if self.frames else 0,count=len(self.frames),events=list(self.events))

lab=Lab()
class Handler(BaseHTTPRequestHandler):
    def log_message(self,*args):pass
    def reply(self,data,kind='application/json',code=200):
        if not isinstance(data,bytes):data=json.dumps(data,allow_nan=False).encode()
        self.send_response(code)
        self.send_header('Content-Type',kind)
        self.send_header('Content-Length',str(len(data)))
        self.send_header('Cache-Control','no-store')
        self.send_header('X-Frame-Options','DENY')
        self.send_header('Cross-Origin-Resource-Policy','same-origin')
        self.end_headers()
        self.wfile.write(data)
    def do_GET(self):
        if self.headers.get('Host')!=HOST:return self.send_error(403)
        if self.path=='/':return self.reply((ROOT/'index.html').read_bytes().replace(b'__TOKEN__',TOKEN.encode()),'text/html; charset=utf-8')
        if self.path=='/status':
            with lab.lock:s=lab.status()
            return self.reply(s)
        if self.path=='/trace.jsonl':
            with lab.lock:frames=list(lab.frames)
            return self.reply((''.join(json.dumps(x)+'\n' for x in frames)).encode(),'application/octet-stream')
        self.send_error(404)
    def do_POST(self):
        if self.path!='/action' or self.headers.get('Host')!=HOST or self.headers.get('X-Lab')!=TOKEN or self.headers.get('Origin','http://'+HOST)!='http://'+HOST:
            return self.send_error(403)
        try:
            size=int(number(self.headers['Content-Length'],1,32*1024*1024))
            body=json.loads(self.rfile.read(size))
            with lab.lock:res=lab.action(body['k'],body.get('v',0))
            self.reply(res)
        except Exception as exc:self.reply({'error':str(exc)},code=400)

if __name__=='__main__':
    server=ThreadingHTTPServer(('127.0.0.1',8765),Handler)
    threading.Thread(target=lab.loop,daemon=True).start()
    print('Ocean Lab • http://'+HOST,flush=True)
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(0))
    try:server.serve_forever()
    except KeyboardInterrupt:pass
    finally:
        with lab.lock:
            if lab.port:
                try:
                    if lab.record:lab.action('save',0)
                    if lab.replay or lab.profile:lab.action('stop',0)
                finally:adb('forward','--remove','tcp:'+str(lab.port))
