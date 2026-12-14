"""Bake original, compact portal UI sprites. Pillow only. No raster assets required."""
from pathlib import Path
from math import sin,cos,pi
from PIL import Image,ImageDraw
root=Path(__file__).resolve().parents[1]
resources=root/'build'/'art'
resources.mkdir(exist_ok=True,parents=True)
K=4
ink='#100f24'
milk='#fff9ef'
white='#ffffff'
yellow='#ffdc46'
blue='#4932a6'
pink='#ff5792'
tiles={}
def start(w,h):
    global im,d
    im=Image.new('RGBA',(w*K,h*K))
    d=ImageDraw.Draw(im)
def pt(x,y):return (round(x*K),round(y*K))
def box(x,y,w,h):return (*pt(x,y),*pt(x+w-.25,y+h-.25))
def rr(x,y,w,h,r,c,o=None,b=1.8):
    d.rounded_rectangle(box(x,y,w,h),round(r*K),c,o,round(b*K))
def oval(x,y,w,h,c,o=None,b=1.6):
    d.ellipse(box(x,y,w,h),c,o,round(b*K))
def dot(x,y,r,c,o=None,b=1.6):oval(x-r,y-r,r*2,r*2,c,o,b)
def line(points,c,b):
    points=[pt(x,y) for x,y in points]
    d.line(points,c,round(b*K),joint='curve')
    r=round(b*K/2)
    for x,y in points:d.ellipse((x-r,y-r,x+r,y+r),c)
def poly(points,c,o=None,b=1.6):
    d.polygon([pt(x,y) for x,y in points],fill=c)
    if o:line(points+[points[0]],o,b)
def finish(name,y):
    pic=im.resize((im.width//K,im.height//K),Image.Resampling.LANCZOS)
    # Minecraft bitmap glyphs alpha-test the outermost texels.
    a=pic.getchannel('A').point(lambda x:255 if x>=110 else 0)
    pic=pic.convert('RGB').quantize(72,dither=Image.Dither.NONE).convert('RGBA')
    pic.putalpha(a)
    tiles[name]=(pic,y)
def sparkle(x,y,r,c=white):
    poly([(x+cos(j*pi/4)*r*(.28 if j%2 else .8),y+sin(j*pi/4)*r*(.28 if j%2 else 1.12)) for j in range(8)],c)
def gem(x,y,r):
    poly([(x-r,y-r*.26),(x-r*.42,y-r*.9),(x+r*.46,y-r*.9),(x+r,y-r*.26),(x,y+r)],'#59ffe8',ink,1.5)
    poly([(x-r*.8,y-r*.2),(x+r*.8,y-r*.2),(x,y+r*.78)],'#219de1')
    poly([(x-r*.37,y-r*.2),(x+r*.37,y-r*.2),(x,y+r*.78)],'#77fff5')
    line([(x-r*.49,y-r*.25),(x-r*.21,y-r*.57)],white,1.3)

# Hand-lettered caps. Each centreline gets a shared dark outline and a hard shadow.
glyphs={
'A':['00 28 48 60','13 53'],'B':['00 08 48 57 55 44 04','04 54 63 61 50 00'],'C':['67 58 18 06 02 10 50 61'],
'D':['00 08 38 67 61 30 00'],'E':['68 08 00 60','04 54'],
'F':['68 08 00','04 54'],'G':['67 58 18 06 02 10 50 61 64 34'],
'H':['00 08','60 68','04 64'],'I':['30 38'],'K':['00 08','68 04 60'],
'L':['08 00 60'],'M':['00 08 34 68 60'],'N':['00 08 60 68'],
'O':['10 02 06 18 48 67 61 50 10'],'P':['00 08 58 67 65 54 04'],
'R':['00 08 58 67 65 54 04','34 60'],'S':['67 58 18 07 05 14 54 63 61 50 10 01'],
'T':['08 68','38 30'],'U':['08 02 20 40 62 68'],'V':['08 30 68'],
'W':['08 10 34 50 68'],'Y':['08 34 68','34 30'],
'J':['18 68','48 41 30 10 01'],'Q':['10 02 06 18 48 67 61 50 10','33 60'],
'X':['08 60','00 68'],'Z':['08 68 00 60']}
def letters(txt,x,y,s,hero=False,fill=milk):
    advances=[(5 if t in 'I ' else 9.8)*s for t in txt]
    left=x-sum(advances)/2
    curves=[]
    for j,t in enumerate(txt):
        a=advances[j]
        dy=0
        tilt=.21 if hero else .06
        for path in glyphs.get(t,[]):
            curves.append([(left+a/2+(int(u)-3+(int(v)-4)*tilt)*s,y+(4-int(v))*s) for u,v in path.split()])
        left+=a
    for col,width,delt in [(ink,3.5,.9),(ink,3.3,0),('#ff5461' if hero else '#43547e',1.93,.7),(fill,1.86,0)]:
        for curve in curves:d.line([pt(u,v+delt*s) for u,v in curve],col,max(1,round(width*s*K)),joint='curve')

def sky():
    start(420,236)
    rr(0,0,420,236,7,ink)
    rr(2,2,416,232,5,'#1a1836','#665f9a',1)
    for j,c in enumerate(['#32225a','#5c307c','#a44185','#f06a72']):
        rr(3,18+j*12,414,56-j*12,0,c)
    for i in range(70):
        x=4+(i*117)%410
        y=60-(i*19%27)
        rr(x,y,8,76-y,0,'#3c2766')
        if i%3==0:line([(x+4,y-6),(x+4,y)],'#3c2766',1)
    for i in range(55):
        x=3+i*7.45
        y=64-(i*13%25)
        rr(x,y,9,77-y,0,'#1a1836')
        for j in range(i%4):rr(x+2,y+3+j*4,3,1,0,'#ff9168')
    for i in range(22):dot(14+i*17,9+(i*13)%23,.55,milk)
    for j in range(3):
        x=18+7*j
        poly([(x,43),(x+6,19),(x+11,19),(x+5,43)],['#ff535f','#ff9b50','#ffde86'][j])
    letters('PORTALS',123,30,2.38,True)
    rr(295,17,110,28,4,ink,'#ba8fcb',1)
    gem(310,31,8)
sky()
finish('sky',0)
for f in range(16):
    start(68,58)
    dot(34,26,19,ink,'#fa635b',2)
    dot(34,26,16,ink,'#ffcf76',1)
    for j in range(3):
        ang=f*22.5+j*120
        d.arc(box(12,4,44,44),ang,ang+50,'#ff9873',K)
    poly([(2,35),(35,23),(66,17),(32,29)],'#ff6c48')
    line([(9,33),(57,20)],'#ffe99c',1.2)
    sparkle(34+17*cos(f*pi/8),26+17*sin(f*pi/8),4)
    finish('eclipse'+str(f),5)

def sticker(w,h,main,edge,dark):
    rr(0,0,w,h,5,ink)
    rr(1,1,w-2,h-4,4,dark)
    rr(1,1,w-2,h-7,4,main,edge,1)
for j,(key,title,main,edge,dark) in enumerate([
    ('scenes','SCENES','#123549','#5ffad3','#105060'),
    ('frames','FRAMES','#302054','#dc98ff','#6839a0'),
    ('transit','TRANSITIONS','#442134','#ffaf57','#953e39')]):
    start(126,110)
    sticker(126,110,main,edge,dark)
    rr(3,3,120,60,2,['#138ea2','#5a37a4','#ab3853'][j])
    if j==0:
        dot(77,28,19,'#ffe3a0')
        for i in range(3):rr(3,23+i*6,120,2,0,'#62dcd2')
        poly([(3,42),(24,22),(31,27),(49,8),(75,40),(99,20),(123,38),(123,62),(3,62)],'#22648b')
        poly([(32,26),(49,8),(66,29),(52,20),(46,23),(47,16)],'#c3fff2')
        poly([(3,36),(41,41),(71,47),(98,35),(123,27),(123,63),(3,63)],'#123549')
        poly([(22,44),(98,44),(71,50),(100,60),(37,60),(63,50)],'#55ddcb')
        for x,h in [(10,36),(20,27),(31,17),(110,25),(118,40),(97,15)]:
            for i in range(3):
                y=59-h+i*h*.22
                poly([(x,y),(x-h*.21,y+h*.52),(x+h*.21,y+h*.52)],ink)
        for i in range(4):rr(61+i*2,46+i*3,10,1,0,milk)
    elif j==1:
        dot(63,32,28,'#a46efe')
        for x,h in [(7,41),(22,29),(94,29),(109,41)]:
            rr(x,60-h,10,h,0,ink)
            rr(x+2,61-h,2,h-3,0,'#9860e8')
        for r,c in [(23,ink),(20,'#ff9047'),(18,'#ffe99c'),(16,ink),(13,'#432491'),(10,'#3666e7'),(7,'#61dcff')]:
            rr(63-r,32-r,2*r,56-(32-r),r,c)
            rr(63-r,32,2*r,24,0,c)
        for i in range(3):rr(36-i*7,53+i*3,54+i*14,3,0,'#9270ff',ink,.7)
        sparkle(63,32,10)
        for x in [34,92]:sparkle(x,19,4,'#ffe187')
    else:
        for i in range(10):
            y=7+i*6
            poly([(3,y+5),(3+13*(i*3%9),y-4),(3,y+1)],'#f76147')
        for x in [27,47,67]:
            poly([(x-11,52),(x+10,32),(x+2,14),(x+26,32)],'#ffb754',ink,2)
        poly([(6,58),(82,26),(96,9),(96,23),(120,20),(94,34),(81,52),(81,38)],'#fff6bd',ink,2)
        poly([(32,50),(89,28),(81,36)],'#ff8835')
        sparkle(102,43,5)
    line([(5,63),(121,63)],edge,1)
    letters(title,63,76,1.29 if j<2 else 1.04)
    for x in (13,106):rr(x,91,7,1,0,edge)
    finish(key,65)

for k in ['routes','access']:
    start(194,42)
    sticker(194,42,'#263663' if k=='routes' else '#562d58','#c4cdff' if k=='routes' else '#feb6ef','#373283' if k=='routes' else '#602686')
    if k=='routes':
        rr(20,6,5,27,2,'#ffac58',ink)
        for y,s,c in [(10,1,yellow),(20,-1,'#51efde')]:
            poly([(22-11*s,y),(22+9*s,y),(22+13*s,y+4),(22+9*s,y+8),(22-11*s,y+8)],c,ink,1.5)
            line([(22-6*s,y+4),(22+4*s,y+4)],ink,1)
        letters('ROUTE SETUP',94,13,.93)
    else:
        rr(15,6,16,19,8,'#ffecab',ink)
        rr(19,10,8,13,4,'#562d58',ink)
        rr(11,15,24,17,4,'#ffba39',ink)
        dot(23,22,3,ink);line([(23,22),(23,27)],ink,2.7)
        letters('WHO CAN ENTER',103,13,.93)
    line([(175,14),(181,20),(175,26)],ink,5)
    line([(175,14),(181,20),(175,26)],white,2)
    finish(k,183)

sky()
rr(7,6,406,223,10,'#191730',ink,2)
rr(8,7,404,48,9,'#372453')
rr(9,38,402,17,1,'#372453')
letters('PORTAL ROUTES',211,22,1.54,True,'#fff9ef')
for x in [95,326,355]:
    sparkle(x,19+x%9,4)
    dot(x+9,26,1.2,milk)
finish('route_page',0)
for key,w,h,y in [('tab',94,39,60),('shape',74,78,122),('back',66,26,14)]:
    for state in range(2 if key!='back' else 1):
        start(w,h)
        sticker(w,h,*(['#167d82','#9bffe0','#145072'] if state else ['#313053','#9494ec','#2a285d']))
        if state:
            dot(w-10,10,6.5,'#80ff9e',ink)
            line([(w-13,10),(w-11,12),(w-7,8)],ink,1.6)
        finish(key+str(state),y)

for key in ['rect','round','arch','cube','off']:
    start(42,41)
    if key=='cube':
        poly([(4,10),(21,3),(38,10),(38,31),(21,39),(4,31)],'#7d4bd1',ink,2)
        poly([(4,10),(21,3),(38,10),(21,18)],'#cdf8ff',ink)
        poly([(4,10),(21,18),(21,39),(4,31)],'#24caef',ink)
        line([(9,16),(17,20),(17,32)],'#c4fffa',1.6)
        sparkle(30,23,5)
    elif key=='off':
        dot(21,21,16,'#ff6785',ink,2)
        rr(10,18,22,6,3,white,ink,1.3)
    else:
        for delta,c in [(0,ink),(2,'#ffa448'),(4,'#fff481'),(6,ink),(7,'#643db3')]:
            x,y=7+delta,3+delta
            if key=='round':oval(x-2,y,46-x*2,41-y*2,c)
            elif key=='rect':rr(x,y,42-x*2,41-y*2,2,c)
            else:
                oval(x,y,42-x*2,42-x*2,c)
                rr(x,17,42-x*2,24-y,0,c)
        sparkle(21,21,6,'#86faff')
        sparkle(20,14,1.5)
    # Preserve rightmost advance for every glyph.
    finish('silhouette_'+key,128)

# Keep the old gallery and navigation controls compatible.
start(420,236)
rr(0,0,420,236,6,ink)
rr(2,2,416,232,5,'#211e40','#8772e2',1.5)
line([(13,29),(407,29)],'#6c59b5',1)
finish('station_picker',0)

# Kits: two supply cards followed by five rank cases.
def panel():
    start(420,236)
    rr(0,0,420,236,7,ink)
    rr(2,2,416,232,6,'#1a1836','#665f9a',1)
    for j,c in enumerate(['#35265f','#583576','#864581']):
        rr(3,8+j*11,414,33-j*11,0,c)
    for j in range(45):
        x=4+9*j
        h=4+j*13%16
        rr(x,44-h,10,h,0,'#1a1836')
        if j%3:rr(x+2,46-h,3,1,0,'#ff9771')
    for j in range(13):dot(8+31*j,8+j*13%14,.7,white)
panel()
letters('KITS',62,20,2.35,True)
for j,col in enumerate(['#ff765e','#ffaf69','#ffe095']):
    poly([(118+j*7,11),(123+j*7,11),(117+j*7,29),(112+j*7,29)],col)
finish('kit_hub',0)
panel()
rr(13,51,115,148,5,'#242145','#5d5589',1)
for i in range(12):
    x,y=137+i%4*68,51+i//4*50
    rr(x,y,65,47,4,'#272749','#494778',1)
    line([(x+22,y+2),(x+42,y+2)],'#8474ca',1)
finish('kit_detail',0)
for n,c in [('yes','#15766c'),('no','#48385c')]:
    start(112,24)
    rr(0,0,112,24,4,c,'#81ffe1' if n=='yes' else '#9384b6',1)
    finish('kit_'+n,205)
for size,w,h,y in [('wide',194,53,46),('tall',74,99,108)]:
    for j,(name,col,shade) in enumerate([('starter','#87deff','#163a61'),('daily','#ff9a64','#682c43'),('coronet','#ff926d','#732842'),('tiara','#59ffd0','#145366'),('diadem','#8caaff','#353584'),('crowned','#ff80db','#73285d'),('monarch','#ffda66','#864022'),('other','#ac9aff','#45388a')]):
        if (size=='wide' and 1<j<7) or (size=='tall' and j<2):continue
        start(w,h)
        sticker(w,h,shade,col,'#151027')
        if size=='tall':
            rr(2,51,w-4,40,1,'#171a36')
            rr(3,50,w-6,1,0,col)
            for x in [9,59]:rr(x,9,6,1,0,col)
        else:
            rr(55,4,135,39,3,'#171a36')
            line([(173,19),(178,24),(173,29)],col,2)
        finish('case_'+size+'_'+name,y)
def crest(j,c):
    start(46,44)
    oval(3,36,40,6,ink)
    if j in (0,1,7):
        rr(6,9,34,29,4,'#ad5540',ink,2)
        rr(8,11,30,9,2,'#ffb950')
        for x in [11,30]:rr(x,10,5,27,1,c,ink,1)
        rr(5,20,36,4,0,ink)
        rr(19,18,8,10,1,c,ink,1)
        dot(23,22,1.5,ink)
        if j==1:
            for x in [7,23,37]:sparkle(x,8,5,'#ffec97')
        else:
            line([(10,38),(31,7)],ink,5)
            line([(10,38),(31,7)],'#ffc379',2.6)
            poly([(18,3),(30,4),(39,11),(40,19),(31,11)],c,ink,1.4)
    else:
        if j>=4:
            for s in [-1,1]:
                poly([(23+s*x,y) for x,y in [(10,28),(22,9),(20,24),(16,25),(19,26),(10,35)]],c,ink)
        rr(8,12,30,26,5,c,ink,2)
        rr(11,19,24,18,2,ink)
        for x in (13,26):rr(x,23,7,3,1,'#a4ffff')
        poly([(21,18),(25,18),(23,34)],c)
        poly([(7,7),(16,13),(23,3),(30,13),(39,7),(35,18),(11,18)],c,ink,1.6)
        line([(13,15),(32,15)],white,1)
        if j>=3:gem(23,14,5)
        if j>=5:
            sparkle(37,6,5)
            sparkle(9,9,3)
for j,(name,c) in enumerate(zip(['starter','daily','coronet','tiara','diadem','crowned','monarch','other'],['#87deff','#ff9a64','#ff926d','#59ffd0','#8caaff','#ff80db','#ffda66','#ac9aff'])):
    crest(j,c)
    finish('crest_'+name,47 if j<2 else 111)
# Native item hover supplies actual metadata. These compact icons identify each reward.
for name in ('iron_helmet iron_chestplate iron_leggings iron_boots iron_sword iron_pickaxe diamond_helmet diamond_chestplate diamond_leggings diamond_boots diamond_pickaxe diamond_sword stone_sword stone_pickaxe stone_axe stone_shovel golden_apple enchanted_golden_apple ender_pearl totem_of_undying bow arrow bread coal torch oak_log cooked_beef experience_bottle iron_ingot tripwire_hook sunflower other').split():
    start(24,24)
    c='#58f3de' if name.startswith('diamond') else '#def0ff' if name.startswith('iron') else '#9caec9'
    if name.endswith('helmet'):
        rr(2,4,20,16,3,c,ink)
        rr(6,12,12,10,0,'#272749')
        line([(6,10),(6,7),(14,7)],white,1.3)
    elif name.endswith('chestplate'):
        poly([(2,4),(8,3),(10,8),(14,8),(16,3),(22,4),(23,11),(19,12),(19,21),(5,21),(5,12),(1,11)],c,ink)
        line([(7,11),(12,14),(17,11)],'#467197',1)
    elif name.endswith('leggings'):
        poly([(4,3),(20,3),(20,22),(14,22),(14,11),(10,11),(10,22),(4,22)],c,ink)
        rr(5,6,14,2,0,'#54679a')
    elif name.endswith('boots'):
        for x in [1,13]:
            poly([(x+3,6),(x+9,6),(x+9,20),(x,20),(x,15),(x+3,14)],c,ink)
    elif name.endswith(('sword','axe','shovel')) or name in ('bow','arrow','torch'):
        line([(4,20),(18,6)],'#b56843',3)
        if name.endswith('sword'):
            poly([(6,14),(18,2),(22,2),(22,6),(10,18)],c,ink,1)
            line([(4,12),(12,20)],yellow,2)
        elif name.endswith('pickaxe'):poly([(7,2),(15,3),(21,9),(22,17)],c,ink,1)
        elif name=='bow':line([(2,5),(15,4),(20,10),(19,22)],'#ffbc66',3)
        elif name=='torch':dot(17,6,5,yellow,'#ff8042')
        elif name=='arrow':poly([(13,3),(22,2),(21,11)],milk)
        else:rr(11,3,10,9,2,c,ink,1)
    elif name.endswith('apple'):
        dot(12,14,9,yellow,'#fc7ce5' if name.startswith('enchanted') else '#b66020',2)
        line([(12,6),(15,2)],'#72ee72',3)
        sparkle(8,12,3)
        if name.startswith('enchanted'):sparkle(19,5,4)
    elif name in ['ender_pearl','coal','sunflower','experience_bottle']:
        if name=='experience_bottle':rr(8,1,8,9,1,'#d99aff')
        dot(12,13,9,{'coal':'#39364a','ender_pearl':'#188590','sunflower':yellow}.get(name,'#86ee55'),'#accae4',1)
        sparkle(9,10,4)
    elif name=='totem_of_undying':
        rr(9,7,6,15,1,yellow);rr(2,10,20,4,2,yellow);rr(6,2,12,10,2,'#ffc770')
        for x in [8,14]:rr(x,6,2,3,0,'#127747')
    elif name=='tripwire_hook':
        dot(16,7,5,ink,yellow,2);line([(13,10),(4,19),(7,22)],yellow,2)
    else:
        c={'bread':'#ffb14c','cooked_beef':'#b95645','iron_ingot':'#bcdaef','oak_log':'#b27e46'}.get(name,'#ac87ff')
        rr(2,6,20,13,4,c,ink,1)
        for x in (8,14):line([(x,7),(x-3,13)],milk,1.3)
    finish('loot_'+name,54)

# Single named sprite atlas. PiCore crops and deduplicates each tile on export.
atlas=Image.new('RGBA',(420,sum(pic.height for pic,y in tiles.values())))
sy=0
rows=[]
for name,(pic,y) in tiles.items():
    atlas.paste(pic,(0,sy))
    rows.append(f'{name} {pic.width} {pic.height} {y}')
    sy+=pic.height
atlas.save(resources/'portal-menu.png',optimize=True)
(resources/'portal-menu.txt').write_text('\n'.join(rows)+'\n',encoding='ascii')
