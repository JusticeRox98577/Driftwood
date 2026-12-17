import os, pcbnew, json, sys
ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..')
out={}
for name in ['nova-core','video-card']:
    b=pcbnew.LoadBoard(f'{ROOT}/hw/{name}/{name}.kicad_pcb')
    bb=b.GetBoardEdgesBoundingBox()
    mm=lambda v: round(pcbnew.ToMM(v),3)
    d={'x0':mm(bb.GetLeft()),'y0':mm(bb.GetTop()),'w':mm(bb.GetWidth()),'h':mm(bb.GetHeight()),'thick':mm(b.GetDesignSettings().GetBoardThickness()),'parts':{}}
    for f in b.GetFootprints():
        c=f.GetCourtyard(f.GetLayer()).BBox() if f.GetCourtyard(f.GetLayer()).OutlineCount() else f.GetBoundingBox(False)
        d['parts'][f.GetReference()]={'v':f.GetValue(),'fp':str(f.GetFPID().GetLibItemName()),'x':mm(f.GetPosition().x),'y':mm(f.GetPosition().y),'r':f.GetOrientationDegrees(),'top':f.GetLayer()==pcbnew.F_Cu,
            'bx':mm(c.GetLeft()),'by':mm(c.GetTop()),'bw':mm(c.GetWidth()),'bh':mm(c.GetHeight()),'nm':len(f.Models())}
    out[name]=d
json.dump(out,open(sys.argv[1],'w'))
for n,d in out.items():
    print(n,{k:d[k] for k in ['x0','y0','w','h','thick']})
    for r,p in sorted(d['parts'].items()):
        if r[0] in 'UJKLQYX' or r.startswith('SW') or r[0]=='H' or r.startswith('ANT'): print('  ',r,p['v'],'|',p['fp'][:44],p['x'],p['y'],p['r'],'T' if p['top'] else 'B',p['bw'],p['bh'])
