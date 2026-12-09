import csv, math, sys, numpy as np
sys.path.insert(0,'scripts'); from geo import solid
rows=list(csv.DictReader(open(sys.argv[1])))
issues={}
def add(ch,kind,t,msg):
    issues.setdefault((ch,kind),[]).append((t,msg))
prev=None
for r in rows:
    t=int(r['tick']); x,y,z=float(r['x']),float(r['y']),float(r['z']); yaw,pitch=float(r['yaw']),float(r['pitch']); ch=r['chapter']
    # clipping: solid within 0.6
    hit=[(dx,dy,dz) for dx in (-.6,0,.6) for dy in (-.6,0,.6) for dz in (-.6,0,.6) if solid(x+dx,y+dy,z+dz)]
    if hit: add(ch,'clip',t,f'{x:.1f},{y:.1f},{z:.1f}')
    # view ray: first solid within 4 blocks straight ahead
    fx=-math.sin(math.radians(yaw))*math.cos(math.radians(pitch)); fy=-math.sin(math.radians(pitch)); fz=math.cos(math.radians(yaw))*math.cos(math.radians(pitch))
    for s in np.arange(0.5,4.0,0.25):
        if solid(x+fx*s,y+fy*s,z+fz*s): add(ch,'wall',t,f'{s:.1f} blocks'); break
    if prev:
        px,py,pz,pyaw,ppitch,pch=prev
        if pch==ch:
            sp=math.dist((x,y,z),(px,py,pz)); dyaw=abs(((yaw-pyaw)+540)%360-180)
            if sp>1.7: add(ch,'fast',t,f'{sp:.2f} b/t')
            if dyaw>4.5: add(ch,'spin',t,f'{dyaw:.1f} deg/t')
    prev=(x,y,z,yaw,pitch,ch)
for (ch,kind),v in sorted(issues.items(), key=lambda kv: (rows and kv[0][0], kv[0][1])):
    ts=[a for a,_ in v]
    print(f'{ch:16} {kind:5} {len(v):4} ticks  {ts[0]}..{ts[-1]}  e.g. {v[len(v)//2][1]}')
if not issues: print('clean')
