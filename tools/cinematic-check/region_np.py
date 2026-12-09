"""Read Anvil region files into a numpy block-id volume. usage: region_np.py <dir> <x0> <y0> <z0> <x1> <y1> <z1> <out.npz>"""
import sys, os, struct, zlib, io
import numpy as np, nbtlib
D = sys.argv[1]; X0,Y0,Z0,X1,Y1,Z1 = map(int, sys.argv[2:8]); OUT = sys.argv[8]
W,H,L = X1-X0+1, Y1-Y0+1, Z1-Z0+1
vol = np.zeros((H,L,W), dtype=np.uint16)     # [y][z][x], 0 = air
names = ['air']; index = {'air':0}
AIRS = {'air','void_air','cave_air'}
def gid(n):
    if n in AIRS: return 0
    i = index.get(n)
    if i is None: i = index[n] = len(names); names.append(n)
    return i
for fn in os.listdir(D):
    if not fn.endswith('.mca'): continue
    rx, rz = map(int, fn.split('.')[1:3])
    data = open(os.path.join(D,fn),'rb').read()
    for i in range(1024):
        off = int.from_bytes(data[i*4:i*4+3],'big')
        if off == 0: continue
        cx = rx*32 + i%32; cz = rz*32 + i//32
        if cx*16 > X1 or cx*16+15 < X0 or cz*16 > Z1 or cz*16+15 < Z0: continue
        p = off*4096; ln = struct.unpack('>I', data[p:p+4])[0]; comp = data[p+4]
        raw = data[p+5:p+4+ln]
        if comp == 2: raw = zlib.decompress(raw)
        elif comp == 1:
            import gzip; raw = gzip.decompress(raw)
        root = nbtlib.File.parse(io.BytesIO(raw))
        for sec in root.get('sections', []):
            sy = int(sec['Y'])
            if sy*16 > Y1 or sy*16+15 < Y0: continue
            bs = sec.get('block_states')
            if bs is None: continue
            pal = []
            for e in bs['palette']:
                n = str(e['Name']).replace('minecraft:','')
                if 'Properties' in e:
                    n += '[' + ','.join(f'{k}={v}' for k,v in sorted(e['Properties'].items())) + ']'
                pal.append(gid(n))
            pal = np.array(pal, dtype=np.uint16)
            if 'data' not in bs:
                ids = np.full(4096, pal[0], dtype=np.uint16)
            else:
                b = max(4,(len(pal)-1).bit_length()); per = 64//b
                longs = np.array([int(v) & 0xFFFFFFFFFFFFFFFF for v in bs['data']], dtype=np.uint64)
                idx = np.arange(4096)
                li = idx // per; sh = ((idx % per) * b).astype(np.uint64)
                ids = pal[((longs[li] >> sh) & np.uint64((1<<b)-1)).astype(np.int64)]
            ids = ids.reshape(16,16,16)   # y,z,x
            # clip into vol
            wx0, wy0, wz0 = cx*16, sy*16, cz*16
            xs = slice(max(X0,wx0)-wx0, min(X1,wx0+15)-wx0+1)
            ys = slice(max(Y0,wy0)-wy0, min(Y1,wy0+15)-wy0+1)
            zs = slice(max(Z0,wz0)-wz0, min(Z1,wz0+15)-wz0+1)
            vol[max(Y0,wy0)-Y0:min(Y1,wy0+15)-Y0+1, max(Z0,wz0)-Z0:min(Z1,wz0+15)-Z0+1, max(X0,wx0)-X0:min(X1,wx0+15)-X0+1] = ids[ys, zs, xs]
np.savez_compressed(OUT, vol=vol, names=np.array(names), origin=np.array([X0,Y0,Z0]))
print('saved', OUT, vol.shape, 'nonair', int((vol>0).sum()), 'palette', len(names))
