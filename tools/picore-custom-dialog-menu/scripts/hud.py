"""Optional companion glyph export. Does not open any live files."""
from pathlib import Path
from PIL import Image,ImageDraw,ImageColor
root=Path(__file__).resolve().parents[1]
out=root/'build'/'hud'
out.mkdir(exist_ok=True,parents=True)
# Rank, top and bottom hues, seven pixel crest (lit pixels as binary masks).
data=[
 ('owner','ff8262','d52246',[8,42,127,93,62,0,62]),
 ('admin','ffbd62','e74c1f',[8,28,62,107,8,42,28]),
 ('mod','bd99ff','7130dd',[28,127,107,107,54,28,8]),
 ('helper','72fff9','008fc2',[8,8,62,62,62,8,8]),
 ('monarch','fff481','fe921e',[8,73,107,127,62,0,62]),
 ('crowned','ff99df','d63291',[0,73,107,62,62,0,62]),
 ('diadem','9baaff','434bef',[8,28,42,93,42,28,8]),
 ('tiara','6affcc','009980',[8,20,42,65,34,28,8]),
 ('coronet','ffa986','b85941',[0,8,42,93,34,28,0]),
 ('default','c5d8ea','60748e',[0,8,28,54,28,8,0])]
names=[r[0] for r in data]
codes={n:chr(0xe10a+i) for i,n in enumerate(names)}
alphabet=dict(zip('ABCDEHILMNOPRTUW',['EHHVH','UHUHU','F G G G F','UHHHU','V G U G V','HHVHH','E444E','GGGGV','HRLLH','HPNLH','EHHHE','UHU GG','U H U I H','V4444','HHHHE','HHLLA']))
# Each base32 digit encodes the five pixels across one row.
def rgb(h):return ImageColor.getrgb('#'+h)
def mix(a,b,t):return tuple(round(x+(y-x)*t) for x,y in zip(a,b))
def badge(row):
 name,hi,lo,crest=row
 hi,lo=rgb(hi),rgb(lo)
 label='MEMBER' if name=='default' else name.upper()
 w=22+len(label)*6
 im=Image.new('RGBA',(w,9))
 d=ImageDraw.Draw(im)
 ink=(16,13,36)
 for y in range(9):
  a=(8-y)//3
  d.line((a,y,w-1-y//3,y),ink)
  c=mix(hi,lo,y/8)
  if 0<y<8:
   d.line((a+1,y,w-2-y//3,y),mix(ink,c,.36-y*.021))
   d.line((a+1,y,a+10,y),c)
   d.point((a+11,y),ink)
   d.line((w-5-y//3,y,w-4-y//3,y),c)
   d.point((w-2-y//3,y),c)
  else:d.line((a+1,y,w-2-y//3,y),c if y==0 else mix(c,ink,.45))
 for y,bits in enumerate(crest):
  for x in range(7):
   if bits&(64>>x): d.point((3+x+(1 if y<3 else 0),1+y),ink)
 for i,ch in enumerate(label):
  rows=alphabet[ch].replace(' ','')
  for y,v in enumerate(rows):
   for x in range(5):
    if int(v,32)&(16>>x):d.point((15+i*6+x,2+y),mix((255,255,255),hi,y/5))
 return im
def generate():
 defs=['namespace: arcade','font: minecraft:default','glyphs:']
 for row in data:
  n=row[0]
  badge(row).save(out/f'rank_{n}.png',optimize=True)
  defs.extend([f'  rank_{n}:',f'    file: font/rank_{n}.png','    height: 9','    ascent: 8',f'    char: "{codes[n]}"'])
 (out/'ranks.yml').write_text('\n'.join(defs)+'\n',encoding='utf8')
generate()
alphabet.update(F='VGU GG'.replace(' ',''),S='FG E1U'.replace(' ',''),V='HHHA4')
badges={}
def add(n,pic):
 badges[n]=chr(0xe114+len(badges))
 pic.save(out/('hud_'+n+'.png'),optimize=True)
for title,c in [('PROFILE','72dfff'),('SERVER','ff946c'),('TEAM','bfa4ff')]:
 im=Image.new('RGBA',(115,9))
 d=ImageDraw.Draw(im)
 for y in range(9):
  x=(8-y)//3
  color=mix(rgb(c),rgb('321645'),y*.05)
  d.line((x,y,60+x,y),mix(rgb('0c1028'),color,.25 if y<8 else .55))
  for s in (0,4,8): d.line((x+s,y,x+s+2,y),color)
  d.line((59+x,y,63+x,y),color)
  d.line((66+x,y,67+x,y),color)
  if y==4:d.line((70,4,113,4),mix(rgb(c),rgb('182541'),.52))
  if 2<=y<=6:d.line((111-2+abs(4-y),y,113+1-abs(4-y),y),color)
 for i,ch in enumerate(title):
  for y,row in enumerate(alphabet[ch].replace(' ','')):
   for x in range(5):
    if int(row,32)&(16>>x): d.point((16+i*6+x,y+2),mix(rgb('ffffff'),rgb(c),y*.22))
 add(title.lower(),im)
rows=[
 ('name','aeeaff',[28,62,62,28,0,62,127]),
 ('rank','ffcf63',[8,73,107,127,62,0,62]),
 ('money','83ffab',[28,62,119,119,119,62,28]),
 ('shards','73dfff',[62,85,127,62,28,8,0]),
 ('kd','ffa17d',[65,99,54,28,42,85,34]),
 ('time','c2a6ff',[62,73,73,79,65,65,62]),
 ('online','62ffd2',[34,119,34,0,119,119,119]),
 ('ping','ffbd63',[1,1,5,5,21,21,85]),
 ('squad','c297ff',[127,65,93,93,34,20,8]),
 ('star','ffd575',[8,28,127,62,62,54,34]),
 ('tip','ff8378',[0,36,18,9,18,36,0])]
for name,c,mask in rows:
 im=Image.new('RGBA',(9,9))
 d=ImageDraw.Draw(im)
 for y,bits in enumerate(mask):
  for x in range(7):
   if bits&(64>>x):
    d.point((x+1,y+2),rgb('211c38'))
    d.point((x+1,y+1),mix(rgb('ffffff'),rgb(c),min(1,.3+y/4)))
 add(name,im)
defs=['namespace: arcade','font: minecraft:default','glyphs:']
for n,ch in badges.items():
 defs.extend([f'  hud_{n}:',f'    file: font/hud_{n}.png','    height: 9','    ascent: 8',f'    char: "{ch}"'])
(out/'hud.yml').write_text('\n'.join(defs)+'\n',encoding='utf8')
print("Generated 10 badges and 14 HUD glyphs",out)
