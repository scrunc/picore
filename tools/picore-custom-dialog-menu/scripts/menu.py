"""Compile a 420x236 PiDialogs layout. Outputs stay in build/ by default."""
import argparse, json, re
from pathlib import Path
from PIL import Image

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / 'assets'
COLORS = dict(white='f8fafc', sky='93c5fd', gold='ffd166', mint='63edce',
              green='34d399', rose='fb7185', slate='94a3b8')
FONT = json.loads((ASSETS/'ascii.json').read_text())
sheet = Image.open(ASSETS/'ascii.png').convert('RGBA')
masks = {c:sheet.crop((8*x,8*y,8*x+8,8*y+8)).getchannel('A')
         for y,line in enumerate(FONT['chars']) for x,c in enumerate(line)}
widths = {chr(int(k,16)):v for k,v in FONT['widths'].items()}
q = json.dumps

def check(ok,msg):
    if not ok: raise ValueError(msg)

def sprites(folder):
    src=Image.open(folder/'portal-menu.png').convert('RGBA')
    tiles={}
    top=0
    for line in (folder/'portal-menu.txt').read_text().splitlines():
        key,w,h,_=line.split()
        w,h=int(w),int(h)
        check(key not in tiles and w<=src.width and min(w,h)>0,key)
        tiles[key]=src.crop((0,top,w,top+h))
        top+=h
    check(top==src.height,'Atlas and manifest disagree')
    return tiles

def generate(path,out,atlas):
    data=json.loads(path.read_text(encoding='utf-8-sig'))
    name=data['name']
    check(re.fullmatch('[A-Z][A-Za-z0-9]*',name),'Use a Java class name')
    prefix='arcade/'+name.lower()+'/'
    tiles=sprites(atlas)
    used, primed, rows, lines=set(),set(),set(),[]
    frames=[Image.new('RGBA',(420,236)) for i in range(16)]
    animated=False
    def register(s,x,y):
        check(re.fullmatch('[a-z0-9_]+',s) and s in tiles,'Unknown sprite '+s)
        tile=tiles[s]
        check(x+tile.width<=420 and y+tile.height<=236,'Out of bounds '+s)
        used.add(s)
        primed.add((s,y))
        return tile

    for i,l in enumerate(data['layers']):
        x,y=l['x'],l['y']
        check(type(x)==type(y)==int and min(x,y)>=0,'Invalid coordinates')
        check(('image' in l)!=('text' in l),'Expected image or text')
        act=l.get('action')
        key=l.get('key')
        events=f'clicks.get({q(act)}),tips.get({q(act)})' if act else 'null,null'
        if 'image' in l:
            s=l['image']
            tile=register(s,x,y)
            draw=q(s)
            variants=l.get('variants')
            if variants:
                check(key and s in variants and not l.get('frames'),'Invalid variants')
                for v in variants:check(register(v,x,y).size==tile.size,'Variant dimensions')
                var=f'image{i}'
                lines.append(f'String {var}=values.getOrDefault({q(key)},{q(s)});')
                lines.append(f'if (!Set.of({",".join(map(q,variants))}).contains({var})) throw new IllegalArgumentException({q(key)});')
                draw=var
            if 'frames' in l:
                check(l['frames']==16 and s.endswith('0'),'Expected frames 0..15')
                animated=True
                for f,frame in enumerate(frames):
                    img=register(s[:-1]+str(f),x,y)
                    check(img.size==tile.size,'Frame dimensions')
                    frame.alpha_composite(img,(x,y))
                lines.append(f'for(int f=0; f<(animate?16:1); f++) c.image(P+{q(s[:-1])}+f,{x},{y},null,{events},animate?TextColor.color(244,f,16):null);')
            else:
                for frame in frames:frame.alpha_composite(tile,(x,y))
                lines.append(f'c.image(P+{draw},{x},{y},null,{events},null);')
        else:
            text=l['text']
            b=l.get('bold',False)
            col=COLORS.get(l.get('color','white'),l.get('color'))
            check(re.fullmatch('[0-9A-Fa-f]{6}',col),'Bad color')
            rgb=tuple(bytes.fromhex(col))
            check(all(ch in widths and ch in masks for ch in text),'Unsupported character in '+text)
            n=sum(widths[ch]+b for ch in text)
            limit=l['max']
            check(n<=limit and x-limit//2>=0 and x+(limit+1)//2<=420 and y+9<=236,
                  f'{path.name} text "{text}" needs {n} px, box {limit} at {x},{y}')
            rows.add(y)
            label=f'values.getOrDefault({q(key)},{q(text)})' if key else q(text)
            color=f'TextColor.color(0x{col})'
            if key:color=f'colors.getOrDefault({q(key)},{color})'
            lines.append(f'c.centered({label},{x},{y},{color},{str(b).lower()},{events},{limit});')
            pen=x-n//2
            for ch in text:
                for frame in frames:
                    for shift,tint in [(1,tuple(c//4 for c in rgb)),(0,rgb)]:
                        for j in range(1+b):
                            frame.paste(tint+(255,),(pen+j+shift,y+shift),masks[ch])
                pen+=widths[ch]+b

    dest=out/name
    assets=dest/'resources'/prefix
    assets.mkdir(parents=True,exist_ok=True)
    java=dest/'java'/'arcade'
    java.mkdir(parents=True,exist_ok=True)
    init=[]
    total=0
    for s in sorted(used):
        f=assets/(s+'.png')
        tiles[s].save(f,optimize=True)
        total+=f.stat().st_size
        init.append(f'load(pack,"{s}");')
    for s,y in sorted(primed):
        init.append(f'pack.glyphs(P+"{s}",{y},null);')
    for y in sorted(rows):init.append(f'pack.textFont({y});')
    src=(ROOT/'scripts/Screen.java.in').read_text()
    for a,b in [('@NAME@',name),('@PATH@',prefix),('@INSTALL@','\n        '.join(init)),('@DRAW@','\n        '.join(lines))]:
        src=src.replace(a,b)
    (java/(name+'.java')).write_text(src,encoding='utf8')
    scaled=[im.resize((840,472),Image.Resampling.NEAREST) for im in frames]
    scaled[0].save(dest/'preview.png')
    if animated:scaled[0].save(dest/'preview.gif',save_all=True,append_images=scaled[1:],duration=100,loop=0,disposal=2)
    print(name,len(used),'sprites',total,'PNG bytes',len(primed),'placements')

if __name__=='__main__':
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('spec',type=Path,nargs='*')
    p.add_argument('--out',type=Path,default=ROOT/'build')
    p.add_argument('--atlas',type=Path,default=ASSETS)
    args=p.parse_args()
    for path in args.spec or sorted((ROOT/'examples').glob('*.json')):
        generate(path,args.out,args.atlas)

