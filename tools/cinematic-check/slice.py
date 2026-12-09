import sys; sys.path.insert(0,'scripts'); from geo import solid
x0,x1,z0,z1=map(int,sys.argv[1:5]); ys=list(map(int,sys.argv[5].split(',')))
marks={}
for m in sys.argv[6:]:
    c,x,z=m.split(':'); marks[(int(float(x)),int(float(z)))]=c
print('     '+''.join(str(abs(x)//10%10) if x%10==0 else ' ' for x in range(x0,x1+1)))
for z in range(z0,z1+1):
    row=''
    for x in range(x0,x1+1):
        if (x,z) in marks: row+=marks[(x,z)]; continue
        k=sum(1 for y in ys if solid(x+.5,y+.5,z+.5))
        row+='#' if k==len(ys) else ('+' if k else '.')
    print(f'{z:4} {row}')
