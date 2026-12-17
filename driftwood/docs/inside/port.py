import re,sys
src=open(sys.argv[1]+'/site/inside-supernova.html').read()
pub='public/'
# ---------- JS ----------
js=src[src.index('(function(){\nconst P='):src.rindex('})();')]
js=js.replace('(function(){\n','',1)
R=[("R.outputEncoding=THREE.sRGBEncoding; ",""),
   ("t.encoding=THREE.sRGBEncoding;t.anisotropy=8","t.colorSpace=THREE.SRGBColorSpace;t.anisotropy=8"),
   ("t.encoding=THREE.sRGBEncoding;t.anisotropy=R.capabilities","t.colorSpace=THREE.SRGBColorSpace;t.anisotropy=R.capabilities"),
   ("new THREE.OrbitControls(","new OrbitControls("),
   ("new THREE.HemisphereLight(0xcfe9ff,0x0a1830,.35)","new THREE.HemisphereLight(0xcfe9ff,0x0a1830,1.1)"),
   ("new THREE.DirectionalLight(0xffffff,.9)","new THREE.DirectionalLight(0xffffff,2.8)"),
   ("new THREE.DirectionalLight(0x5CE1E6,.5)","new THREE.DirectionalLight(0x5CE1E6,1.6)"),
   ("map:new THREE.CanvasTexture(c),transparent:true,depthWrite:false","map:glowTex(c),transparent:true,depthWrite:false"),
   ("plane(G.core,'core-top.jpg'","plane(G.core,'/img/inside/core-top.jpg'"),("plane(G.core,'core-bot.jpg'","plane(G.core,'/img/inside/core-bot.jpg'"),
   ("plane(G.card,'card-top.jpg'","plane(G.card,'/img/inside/card-top.jpg'"),("plane(G.card,'card-bot.jpg'","plane(G.card,'/img/inside/card-bot.jpg'"),
   ("pm.dispose();","pm.dispose(); scene.environmentIntensity=2.4;"),
   ("loadBoard('core.glb.txt'","loadBoard('/models/nova-core.glb'"),("loadBoard('card.glb.txt'","loadBoard('/models/video-card.glb'"),
   ("""  fetch(url).then(r=>r.text()).then(b64=>{
    const bin=atob(b64.trim()),u=new Uint8Array(bin.length);for(let i=0;i<bin.length;i++)u[i]=bin.charCodeAt(i);
    new THREE.GLTFLoader().parse(u.buffer,'',gl=>{""","""  {
    new GLTFLoader().load(url,gl=>{"""),
   ("""    },e=>{console.error(e);done()});
  }).catch(e=>{console.error(e);done()});
}""","""    },undefined,e=>{console.error(e);done()});
  }
}"""),
   ("document.querySelectorAll('#tour button')","document.querySelectorAll('#in-tour button')"),
   ("card.classList","cardEl.classList"),("const card=document.getElementById('card');","const cardEl=document.getElementById('in-card');"),
]
for a,b in R:
    assert js.count(a)>=1,a[:50]; js=js.replace(a,b)
for i in ['c','stage','prog','load','ex','k','t','s','p','close','spin','home','flip','tour']:
    js=js.replace("getElementById('%s')"%i,"getElementById('in-%s')"%i)
js=js.replace("classList.toggle('hot'","classList.toggle('in-hot'")
head='''// Inside SuperNova: the Nova Core and video card in 3D, with the part models from the KiCad boards.
// The boards come from /models/nova-core.glb and /models/video-card.glb; parts with no library
// model are drawn here from their datasheet sizes. Built by driftwood/docs/inside.
import * as THREE from "three";
import { OrbitControls } from "three/addons/controls/OrbitControls.js";
import { GLTFLoader } from "three/addons/loaders/GLTFLoader.js";
const glowTex=(c)=>{const t=new THREE.CanvasTexture(c);t.colorSpace=THREE.SRGBColorSpace;return t};
'''
open(pub+'js/inside.js','w').write(head+js)
# ---------- CSS ----------
css=src[src.index('.stage{'):src.index('</style>')]
css=re.sub(r'\.(stage|load|hud|pill|hint|card|tour|grid|tile|soon|note)\b',r'.in-\1',css)
css=css.replace('canvas{','#in-c{').replace('canvas.hot','#in-c.in-hot').replace('input[type=range]','.in-hud input[type=range]')
css=css.replace('section{padding:34px 0 6px}\n','').replace('h2{font-size:clamp(24px,3.4vw,34px);margin-bottom:14px}\n','.in-sec{padding:34px 0 6px;position:relative;z-index:var(--z-content,1)}\n.in-sec h2{font-size:clamp(24px,3.4vw,34px);margin:0 0 14px}\n')
css=re.sub(r'footer\{.*\n','',css); css=re.sub(r'footer a\{.*\n','',css)
css=css.replace('#id="card"','')
css=''':root{--line:rgba(92,225,230,.18);--glass:rgba(11,37,69,.62);--mute:#9DB4D0}
.in-wrap{position:relative;z-index:var(--z-content,1)}
.in-note.in-gap{margin-top:16px}
'''+css.replace('var(--ink)','#EAF4FF')
open(pub+'inside.css','w').write('/* Inside SuperNova (/inside): the 3D stage and its panels. */\n'+css)
# ---------- HTML ----------
m=open(pub+'modules.html').read()
top=m[:m.index('<main id="main">')]
foot=m[m.index('</main>'):]
T='Inside SuperNova · Ocean Live'; D='Turn the SuperNova boards in 3D, pull them apart and tap a chip to see what it does. The real board designs, with the real parts.'
top=re.sub(r'<title>[^<]*</title>','<title>%s</title>'%T,top)
top=re.sub(r'(<meta name="description" content=")[^"]*','\\1'+D,top)
top=re.sub(r'(<meta property="og:description" content=")[^"]*','\\1'+D,top)
top=re.sub(r'(<meta property="og:title" content=")[^"]*','\\1'+T,top)
top=top.replace('https://oceanlive.org/modules','https://oceanlive.org/inside')
top=top.replace('<script src="/app.js" defer></script>','<link rel="stylesheet" href="/inside.css">\n<script type="importmap">{"imports":{"three":"/vendor/three/three.module.min.js","three/addons/":"/vendor/three/addons/"}}</script>\n<script src="/app.js" defer></script>\n<script type="module" src="/js/inside.js"></script>')
body=src[src.index('<div class="stage"'):src.index('<footer>')]
body=re.sub(r'class="(stage|load|hud|pill|hint|card|tour|grid|tile|note)(["\s])',r'class="in-\1\2',body)
body=body.replace('class="in-tile soon"','class="in-tile in-soon"')
body=re.sub(r' id="(c|stage|prog|load|ex|k|t|s|p|close|spin|home|flip|tour|card)"',r' id="in-\1"',body)
body=body.replace('<section>','<section class="in-sec">').replace(' style="margin-top:16px"','').replace('class="in-note"','class="in-note in-gap"')
body=body.replace('</div>\n\n</div>','</div>') if False else body
hero='''<main id="main">
<section class="doc-hero">
  <div class="wrap">
    <div class="lightbar" aria-hidden="true"></div>
    <div class="eyebrow">Nova · Inside look</div>
    <h1>Inside SuperNova</h1>
    <p>Turn it, pull it apart and tap a chip to see what it does. These are my real board designs, drawn straight from the files that go to the factory.</p>
  </div>
</section>
<div class="wrap in-wrap">
'''
end='''  <p class="in-note in-gap"><a class="btn btn-primary" href="https://preorder.oceanlive.org/" rel="noopener">Reserve a Nova</a></p>
</div>
'''
body=body.rstrip()
if body.endswith('</div>'): body=body[:-6].rstrip()
open(pub+'inside.html','w').write(top+hero+body+'\n'+end+foot)
print('ok')
