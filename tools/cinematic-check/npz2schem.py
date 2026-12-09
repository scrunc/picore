import sys, numpy as np, nbtlib
from nbtlib.tag import Compound, Int, Short, ByteArray, IntArray
d = np.load(sys.argv[1]); vol = d['vol']; names = list(d['names']); ox,oy,oz = map(int, d['origin'])
x0,y0,z0,x1,y1,z1 = map(int, sys.argv[2:8]); out = sys.argv[8]
sub = vol[y0-oy:y1-oy+1, z0-oz:z1-oz+1, x0-ox:x1-ox+1]
H,L,W = sub.shape
used = np.unique(sub)
remap = np.zeros(len(names), dtype=np.int64); pal = {}
for i,u in enumerate(used): remap[u] = i; pal['minecraft:'+names[u]] = i
flat = remap[sub.reshape(-1)]
small = flat < 128
nbytes = np.where(small, 1, 2)
pos = np.concatenate([[0], np.cumsum(nbytes)[:-1]])
buf = np.zeros(int(nbytes.sum()), dtype=np.uint8)
buf[pos[small]] = flat[small]
big = ~small
buf[pos[big]] = (flat[big] & 0x7F) | 0x80
buf[pos[big]+1] = flat[big] >> 7
assert flat.max() < 16384
root = Compound({'Version': Int(2), 'DataVersion': Int(4903), 'Width': Short(W), 'Height': Short(H), 'Length': Short(L),
  'PaletteMax': Int(len(pal)), 'Palette': Compound({k: Int(v) for k,v in pal.items()}),
  'BlockData': ByteArray(buf.astype(np.int8)), 'Offset': IntArray([0,0,0]),
  'Metadata': Compound({'WEOffsetX': Int(0),'WEOffsetY': Int(0),'WEOffsetZ': Int(0)})})
nbtlib.File(root, root_name='Schematic').save(out, gzipped=True)
print(out, (W,H,L), 'palette', len(pal))
