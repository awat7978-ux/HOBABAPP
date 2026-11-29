"""Minimal QR encoder: byte mode, EC level L, versions 1-10."""
# version: (ec codewords per block, [data codewords per block])
T={1:(7,[19]),2:(10,[34]),3:(15,[55]),4:(20,[80]),5:(26,[108]),6:(18,[68]*2),7:(20,[78]*2),
   8:(24,[97]*2),9:(30,[116]*2),10:(18,[68,68,69,69])}
ALIGN={1:[],2:[6,18],3:[6,22],4:[6,26],5:[6,30],6:[6,34],7:[6,22,38],8:[6,24,42],9:[6,26,46],10:[6,28,50]}

def _mul(a,b):
    r=0
    while b:
        if b&1: r^=a
        a<<=1
        if a&256: a^=0x11D
        b>>=1
    return r

def _rs(data,n):
    gen=[1]; root=1
    for _ in range(n):
        gen=[a^_mul(b,root) for a,b in zip(gen+[0],[0]+gen)]
        root=_mul(root,2)
    rem=list(data)+[0]*n
    for i in range(len(data)):
        f=rem[i]
        if f:
            for j,g in enumerate(gen): rem[i+j]^=_mul(g,f)
    return rem[-n:]

def matrix(text):
    raw=text.encode()
    for v,(ecn,blocks) in T.items():
        lb=8 if v<10 else 16
        if 4+lb+8*len(raw)<=8*sum(blocks): break
    else: raise ValueError("text too long")
    cap=8*sum(blocks)
    bits="0100"+format(len(raw),f"0{lb}b")+"".join(f"{c:08b}" for c in raw)
    bits+="0"*min(4,cap-len(bits)); bits+="0"*(-len(bits)%8)
    cw=[int(bits[i:i+8],2) for i in range(0,len(bits),8)]
    pad=0
    while len(cw)<cap//8: cw.append((0xEC,0x11)[pad%2]); pad+=1
    ds=[]; p=0
    for n in blocks: ds.append(cw[p:p+n]); p+=n
    es=[_rs(d,ecn) for d in ds]
    out=[d[i] for i in range(max(blocks)) for d in ds if i<len(d)]
    out+=[e[i] for i in range(ecn) for e in es]
    size=17+4*v
    m=[[0]*size for _ in range(size)]; fn=[[False]*size for _ in range(size)]
    def put(x,y,d):
        if 0<=x<size and 0<=y<size: m[y][x]=int(d); fn[y][x]=True
    for i in range(size): put(6,i,i%2==0); put(i,6,i%2==0)
    for cx,cy in ((3,3),(size-4,3),(3,size-4)):
        for dy in range(-4,5):
            for dx in range(-4,5): put(cx+dx,cy+dy,max(abs(dx),abs(dy)) not in (2,4))
    al=ALIGN[v]; last=len(al)-1
    for i,a in enumerate(al):
        for j,b in enumerate(al):
            if (i,j) in ((0,0),(0,last),(last,0)): continue
            for dy in range(-2,3):
                for dx in range(-2,3): put(a+dx,b+dy,max(abs(dx),abs(dy))!=1)
    def fmt(mask):
        d=(1<<3)|mask; r=d
        for _ in range(10): r=(r<<1)^((r>>9)*0x537)
        b=((d<<10)|r)^0x5412; g=lambda i:(b>>i)&1
        for i in range(6): put(8,i,g(i))
        put(8,7,g(6)); put(8,8,g(7)); put(7,8,g(8))
        for i in range(9,15): put(14-i,8,g(i))
        for i in range(8): put(size-1-i,8,g(i))
        for i in range(8,15): put(8,size-15+i,g(i))
        put(8,size-8,1)
    fmt(0)
    if v>=7:
        r=v
        for _ in range(12): r=(r<<1)^((r>>11)*0x1F25)
        b=(v<<12)|r
        for i in range(18):
            a,c=size-11+i%3,i//3; put(a,c,(b>>i)&1); put(c,a,(b>>i)&1)
    i=0; x=size-1
    while x>0:
        if x==6: x=5
        for k in range(size):
            for xx in (x,x-1):
                y=size-1-k if ((x+1)&2)==0 else k
                if not fn[y][xx] and i<8*len(out):
                    m[y][xx]=(out[i>>3]>>(7-(i&7)))&1; i+=1
        x-=2
    F=[lambda x,y:(x+y)%2==0,lambda x,y:y%2==0,lambda x,y:x%3==0,lambda x,y:(x+y)%3==0,
       lambda x,y:(x//3+y//2)%2==0,lambda x,y:x*y%2+x*y%3==0,
       lambda x,y:(x*y%2+x*y%3)%2==0,lambda x,y:((x+y)%2+x*y%3)%2==0]
    def penalty(g):
        s=0
        for line in g+[list(c) for c in zip(*g)]:
            t="".join(map(str,line)); run=1
            for a,b in zip(t,t[1:]+" "):
                if a==b: run+=1
                else:
                    if run>=5: s+=run-2
                    run=1
            s+=40*(t.count("10111010000")+t.count("00001011101"))
        for y in range(size-1):
            for x in range(size-1):
                if g[y][x]==g[y][x+1]==g[y+1][x]==g[y+1][x+1]: s+=3
        dark=sum(map(sum,g))*100/size**2
        return s+int(abs(dark-50)/5)*10
    best=None
    for k in range(8):
        fmt(k)
        g=[[m[y][x]^int(not fn[y][x] and F[k](x,y)) for x in range(size)] for y in range(size)]
        s=penalty(g)
        if best is None or s<best[0]: best=(s,g)
    return best[1]

def svg(text):
    g=matrix(text); n=len(g)+8
    d="".join(f"M{x+4} {y+4}h1v1h-1z" for y,r in enumerate(g) for x,v in enumerate(r) if v)
    return f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {n} {n}" shape-rendering="crispEdges"><rect width="{n}" height="{n}" fill="#fff"/><path d="{d}" fill="#000"/></svg>'
