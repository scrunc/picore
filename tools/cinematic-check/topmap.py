import sys, numpy as np, hashlib
from PIL import Image, ImageDraw
d = np.load(sys.argv[1]); vol = d['vol']; names = list(d['names']); ox,oy,oz = d['origin']
x0,z0,x1,z1 = map(int, sys.argv[2:6]); scale = int(sys.argv[6]); out = sys.argv[7]
marks = []  # name,x,z
for m in sys.argv[8:]:
    n,x,z = m.split(':'); marks.append((n,float(x),float(z)))
KW = [('water',(50,90,200)),('lava',(230,100,20)),('grass_block',(95,150,60)),('leaves',(50,110,40)),('moss',(90,130,50)),
      ('sand',(220,205,150)),('snow',(240,240,250)),('ice',(160,190,240)),('dirt_path',(150,125,75)),('dirt',(130,95,60)),
      ('stone_brick',(125,125,125)),('deepslate',(70,70,75)),('cobble',(115,115,115)),('stone',(130,130,130)),('andesite',(135,135,135)),
      ('spruce',(110,80,50)),('dark_oak',(70,50,30)),('oak',(165,130,80)),('birch',(200,185,130)),('jungle',(160,110,80)),('acacia',(170,90,50)),
      ('mangrove',(120,50,45)),('cherry',(225,170,170)),('bamboo',(195,175,85)),('crimson',(130,40,60)),('warped',(40,120,115)),
      ('brick',(150,75,60)),('terracotta',(160,95,70)),('quartz',(235,230,225)),('glass',(190,220,230)),('wool',(200,200,200)),
      ('copper',(190,110,80)),('gold',(240,200,60)),('lantern',(250,200,100)),('torch',(250,200,100)),('prismarine',(90,160,150)),
      ('blackstone',(45,40,45)),('basalt',(80,80,85)),('tuff',(110,110,100)),('calcite',(225,225,220)),('mud',(95,80,70)),('clay',(160,165,175)),
      ('concrete',(180,180,180)),('planks',(160,125,80)),('log',(100,80,50)),('flower',(220,80,120)),('grass',(100,160,60)),('fern',(80,140,60))]
cols = np.zeros((len(names),3), dtype=np.uint8)
for i,n in enumerate(names):
    base = n.split('[')[0]
    c = None
    for k,v in KW:
        if k in base: c = v; break
    if c is None:
        h = hashlib.md5(base.encode()).digest(); c = (90+h[0]%120, 90+h[1]%120, 90+h[2]%120)
    cols[i] = c
H = vol.shape[0]
sub = vol[:, z0-oz:z1-oz+1, x0-ox:x1-ox+1]
solid = sub > 0
has = solid.any(axis=0)
top = H-1-np.argmax(solid[::-1], axis=0)
ids = np.take_along_axis(sub, top[None], axis=0)[0]
img = cols[ids].astype(np.float32)
hy = top + oy
shade = np.clip(0.55 + (hy - 60) / 80.0, 0.35, 1.25)
# relief: compare with north neighbour
rel = np.zeros_like(hy, dtype=np.float32); rel[1:,:] = (hy[1:,:]-hy[:-1,:]).clip(-3,3)*0.06
img = img * (shade + rel)[...,None]
img[~has] = (18,18,28)
im = Image.fromarray(img.clip(0,255).astype(np.uint8)).resize(((x1-x0+1)*scale,(z1-z0+1)*scale), Image.NEAREST)
dr = ImageDraw.Draw(im)
for gx in range((x0//32+1)*32, x1+1, 32):
    X=(gx-x0)*scale; dr.line([(X,0),(X,im.height)], fill=(255,255,255,60) if gx%64 else (255,255,0), width=1); dr.text((X+2,2),str(gx),fill=(255,255,0))
for gz in range((z0//32+1)*32, z1+1, 32):
    Z=(gz-z0)*scale; dr.line([(0,Z),(im.width,Z)], fill=(255,255,255) if gz%64 else (255,255,0), width=1); dr.text((2,Z+2),str(gz),fill=(255,255,0))
for n,x,z in marks:
    X=(x-x0)*scale; Z=(z-z0)*scale
    dr.ellipse([X-5,Z-5,X+5,Z+5], outline=(255,0,255), width=2); dr.text((X+7,Z-6), n, fill=(255,0,255))
im.save(out); print(out, im.size, 'height range', int(hy[has].min()), int(hy[has].max()))
