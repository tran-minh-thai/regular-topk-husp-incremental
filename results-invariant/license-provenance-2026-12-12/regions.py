"""Print the line ranges of T covered by code 8-grams that also occur in S (merged runs)."""
import sys, re
from pathlib import Path
sys.path.insert(0, str(Path(__file__).parent))
from provenance import LEX, K
def toklines(text):
    out=[]
    for m in LEX.finditer(text):
        t=m.group(0)
        if t.startswith(("//","/*")): continue
        out.append((t, text.count("\n",0,m.start())+1))
    return out
t,s=Path(sys.argv[1]).read_text(errors="replace"),Path(sys.argv[2]).read_text(errors="replace")
tt,st=toklines(t),toklines(s)
sg={tuple(x for x,_ in st[i:i+K]) for i in range(len(st)-K+1)}
cov=set()
for i in range(len(tt)-K+1):
    if tuple(x for x,_ in tt[i:i+K]) in sg: cov.update(l for _,l in tt[i:i+K])
runs=[];
for l in sorted(cov):
    if runs and l<=runs[-1][1]+2: runs[-1][1]=l
    else: runs.append([l,l])
tl=t.count("\n")+1
print(f"{Path(sys.argv[1]).name}: {len(cov)} of {tl} lines touched; runs >=5 lines:", [f"{a}-{b}" for a,b in runs if b-a>=4])
