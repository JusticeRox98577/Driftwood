import sys, glob, re
from kiutils.symbol import SymbolLib
L={}
def lib(name):
    if name not in L: L[name]=SymbolLib.from_file(f'/usr/share/kicad/symbols/{name}.kicad_sym')
    return L[name]
def sym(libid):
    ln,sn=libid.split(':'); l=lib(ln)
    s=[x for x in l.symbols if x.entryName==sn][0]
    return s,l
def pins(libid):
    s,l=sym(libid)
    base=s
    while base.extends:
        base=[x for x in l.symbols if x.entryName==base.extends][0]
    return [(p.number,p.name,p.electricalType) for u in base.units for p in u.pins]
if __name__=='__main__':
    for a in sys.argv[1:]:
        if ':' in a:
            print(a, pins(a))
        else:
            for f in glob.glob('/usr/share/kicad/symbols/*.kicad_sym'):
                for m in re.findall(r'\(symbol "([^"]*%s[^"]*)"'%re.escape(a), open(f).read()):
                    if not re.search(r'_\d_\d$',m): print(f.split('/')[-1][:-10]+':'+m)
