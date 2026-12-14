"""Offline reference tests. Run from any directory."""
import json, subprocess, sys
from pathlib import Path
from PIL import Image
from menu import ROOT, ASSETS, generate, check

out = ROOT/'build'
for script in ('art','hud'):
    subprocess.run([sys.executable,str(ROOT/'scripts'/(script+'.py'))],check=True)
for n in ['portal-menu.png','portal-menu.txt']:
    a,b=ASSETS/n,out/'art'/n
    if n.endswith('.txt'):
        check(a.read_text()==b.read_text(),'Manifest changed')
    else:
        check(Image.open(a).tobytes()==Image.open(b).tobytes(),'Atlas pixels changed')
check(len(list((out/'hud').glob('*.png')))==24,'Missing HUD art')
for path in sorted((ROOT/'examples').glob('*.json')):
    generate(path,out,ASSETS)
    name=json.loads(path.read_text())['name']
    ref=Image.open(ROOT/'references'/(name+'.png'))
    actual=Image.open(out/name/'preview.png')
    check(ref.size==actual.size and ref.tobytes()==actual.tobytes(),name+' pixels changed')
gif=Image.open(out/'PortalHub/preview.gif')
check(gif.n_frames==16 and gif.info.get('duration')==100,'Animation timing')
for layer in [dict(image='absent',x=0,y=0),dict(image='sky',x=1,y=0),
              dict(text='Too long',x=100,y=0,max=5),dict(image='eclipse0',frames=2,x=5,y=5)]:
    example=out/'invalid.json'
    example.write_text(json.dumps(dict(name='Reject',layers=[layer])))
    try: generate(example,out,ASSETS)
    except ValueError: continue
    raise AssertionError(layer)
print('Atlas, 24 HUD sprites, 5 references, animation and validation checks passed.')

