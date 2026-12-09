import numpy as np, sys
d=np.load('spawn_r00.npz'); vol=d['vol']; names=list(d['names']); OY=40
PASS=set(i for i,n in enumerate(names) if any(k in n for k in ('air','grass[','short_grass','tall_grass','fern','flower','poppy','dandelion','torch','lantern','carpet','button','rail','vine','sign','banner','sapling','pressure','snow[layers=1','water','bush')) and 'leaves' not in n)
def solid(x,y,z):
    x,y,z=int(np.floor(x)),int(np.floor(y)),int(np.floor(z))
    if not(0<=x<512 and 0<=z<512 and OY<=y<OY+vol.shape[0]): return False
    v=vol[y-OY,z,x]; return v!=0 and v not in PASS
def column(x,z):
    col=vol[:,int(z),int(x)]; ys=np.nonzero(col)[0]
    if len(ys)==0: return None
    out=[]; prev=None
    for y in ys:
        if prev is None or y!=prev+1: out.append([y+OY,y+OY])
        else: out[-1][1]=y+OY
        prev=y
    return out
def ground(x,z,below=200):
    col=vol[:min(below-OY,vol.shape[0]),int(z),int(x)]; ys=[y for y in np.nonzero(col)[0] if col[y] not in PASS]
    return ys[-1]+OY+1 if ys else None
if __name__=='__main__':
    for a in sys.argv[1:]:
        x,z=map(float,a.split(','))
        print(a, 'top-solid', ground(x,z), 'runs', column(x,z))
