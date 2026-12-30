"""Draws the pose outlines in src/main/assets/poses, and the list of them the app reads.

    uv run --with pillow --with numpy python tools/poses.py                       # everything
    uv run --with pillow --with numpy python tools/poses.py sheet.png Men Women   # only look at some scenes

The poses are at the bottom. They are original drawings, worked out from joint angles.
"""
import math, pathlib, re, shutil, sys
from multiprocessing import Pool
import numpy as np
from PIL import Image, ImageDraw, ImageFilter

# one body: "x y size turn lean head face / armL / armR / legL / legR [/ flags]" ; angles from straight down, + to the right; a*f shortens
T,NK,HD,UA,FA,HN,TH,SH=2.2,.42,.62,1.35,1.15,.42,1.9,1.8
def pt(p,a,l): a=math.radians(a); return (p[0]+l*math.sin(a),p[1]+l*math.cos(a))
def num(t): a,_,f=t.partition('*'); return float(a),float(f or 1)
def body(s):
    q=[x.split() for x in s.split('/')]; x,y,z,turn=map(float,q[0][:4]); lean,tf=num(q[0][4]); head=float(q[0][5]); face=q[0][6]; hf=q[0][7] if len(q[0])>7 else face; fl=q[5] if len(q)>5 else []
    kid=.74 if 'kid' in fl else 1; L=lambda v:v*z*kid; him='him' in fl; her='her' in fl; W=lambda v:v*z*(.86 if 'kid' in fl else .93 if her else 1.03 if him else 1)
    hip=(x,y); neck=pt(hip,180-lean,L(T)*tf); acr=lambda c,a,w:(c[0]+w*math.cos(math.radians(a)),c[1]+w*math.sin(math.radians(a)))
    ws=.88 if him else .72 if her else .78; wh=.46 if her else .4; sh=[acr(neck,lean,-W(ws)*turn),acr(neck,lean,W(ws)*turn)]; hp=[acr(hip,lean*.3,-W(wh)*turn),acr(hip,lean*.3,W(wh)*turn)]
    nt=pt(neck,180-lean-head*.5,W(NK)+W(.2)); hd=pt(nt,180-lean-head,z*HD*.75)
    arms=[];legs=[]
    for i in (0,1):
        a=[num(t) for t in q[1+i]]; e=pt(sh[i],a[0][0],L(UA)*a[0][1]); w=pt(e,a[1][0],L(FA)*a[1][1]); h=pt(w,a[2][0] if len(a)>2 else a[1][0],W(HN)*(a[2][1] if len(a)>2 else 1)); arms.append((sh[i],e,w,h))
        a=[num(t) for t in q[3+i]]; k=pt(hp[i],a[0][0],L(TH)*a[0][1]); f=pt(k,a[1][0],L(SH)*a[1][1])
        if len(a)>2: fa,fl2=a[2][0],a[2][1]*.62
        elif face=='>': fa,fl2=a[1][0]+82,.62
        elif face=='<': fa,fl2=a[1][0]-82,.62
        elif her: fa,fl2=a[1][0]+(-14,14)[i],.46
        else: fa,fl2=a[1][0]+(-32,32)[i],.38
        legs.append((hp[i],k,f,pt(f,fa,W(fl2))))
    return dict(z=z,W=W,hip=hip,neck=neck,sh=sh,hp=hp,nt=nt,hd=hd,tilt=lean+head,arms=arms,legs=legs,turn=turn,face=face,hf=hf,fl=fl)
K=12                                        # pixels per unit while drawing; a picture is 75 by 100 units
def cap(d,a,b,r,s):
    d.ellipse([ (a[0]-r)*K,(a[1]-r)*K,(a[0]+r)*K,(a[1]+r)*K],fill=255); d.ellipse([(b[0]-s)*K,(b[1]-s)*K,(b[0]+s)*K,(b[1]+s)*K],fill=255)
    L=math.hypot(b[0]-a[0],b[1]-a[1]) or 1e-6; nx,ny=-(b[1]-a[1])/L,(b[0]-a[0])/L
    d.polygon([((a[0]+nx*r)*K,(a[1]+ny*r)*K),((b[0]+nx*s)*K,(b[1]+ny*s)*K),((b[0]-nx*s)*K,(b[1]-ny*s)*K),((a[0]-nx*r)*K,(a[1]-ny*r)*K)],fill=255)
def mask(f):
    m=Image.new('L',(75*K,100*K)); f(ImageDraw.Draw(m)); return np.asarray(m)>127
def edge(m,w):
    out=np.zeros_like(m); r=max(3,int(w)|1); ys=np.flatnonzero(m.any(1)); xs=np.flatnonzero(m.any(0))
    if not len(ys): return out
    y0,y1,x0,x1=max(0,ys[0]-r),ys[-1]+r+1,max(0,xs[0]-r),xs[-1]+r+1; i=Image.fromarray((m[y0:y1,x0:x1]*255).astype('u1'))
    out[y0:y1,x0:x1]=(np.asarray(i.filter(ImageFilter.MaxFilter(r)))>0)&~(np.asarray(i.filter(ImageFilter.MinFilter(max(3,K//4|1))))>0); return out
def smooth(v):
    for _ in range(3): v=[q for a,b in zip(v,v[1:]+v[:1]) for q in ((a[0]*.75+b[0]*.25,a[1]*.75+b[1]*.25),(a[0]*.25+b[0]*.75,a[1]*.25+b[1]*.75))]
    return v
# hair and headwear, in head sizes from the middle of the face: seen from the front, from the side looking right, and from behind
def both(v): return [v,[(-x,y) for x,y in v]]
WEAR={
 'short':{'o':[[(-.41,.02),(-.45,-.25),(-.38,-.5),(-.1,-.68),(.24,-.68),(.44,-.48),(.45,-.2),(.41,.02),(.34,-.16),(.28,-.3),(.02,-.24),(-.22,-.3),(-.34,-.14)]],
          '>':[[(-.36,.3),(-.47,-.05),(-.44,-.4),(-.15,-.64),(.24,-.7),(.5,-.5),(.4,-.28),(.12,-.26),(.02,.0),(-.06,.14),(-.2,.3)]],
          'b':[[(-.41,.1),(-.46,-.25),(-.36,-.54),(0,-.66),(.36,-.54),(.46,-.25),(.41,.1),(.26,.36),(-.26,.36)]]},
 'long':{'o':both([(.04,-.6),(-.3,-.58),(-.52,-.24),(-.56,.3),(-.7,.8),(-.62,1.3),(-.4,1.34),(-.3,.8),(-.37,.4),(-.38,.0),(-.22,-.28),(.04,-.44)]),
         '>':[[(.36,-.34),(.14,-.62),(-.22,-.62),(-.5,-.34),(-.56,.1),(-.72,.6),(-.78,1.15),(-.5,1.36),(-.24,1.1),(-.12,.6),(-.02,.2),(.08,-.12),(.32,-.2)]],
         'b':[[(0,-.62),(-.36,-.52),(-.52,-.15),(-.56,.4),(-.6,1.1),(-.34,1.42),(0,1.3),(.34,1.42),(.6,1.1),(.56,.4),(.52,-.15),(.36,-.52)]]},
 'bun':{'o':[[(-.2,-.5),(-.24,-.8),(0,-.95),(.24,-.8),(.2,-.5)],[(-.4,.04),(-.46,-.3),(-.26,-.58),(.26,-.58),(.46,-.3),(.4,.04),(.3,-.24),(0,-.38),(-.3,-.24)]],
        '>':[[(-.3,-.5),(-.62,-.5),(-.74,-.24),(-.58,-.02),(-.36,-.1)],[(-.34,.2),(-.46,-.1),(-.42,-.42),(-.14,-.6),(.22,-.58),(.38,-.34),(.1,-.22),(-.04,.04),(-.2,.22)]],
        'b':[[(-.4,.1),(-.45,-.25),(-.34,-.52),(.34,-.52),(.45,-.25),(.4,.1),(.2,.3),(-.2,.3)],[(-.22,-.4),(-.26,-.7),(0,-.88),(.26,-.7),(.22,-.4),(0,-.3)]]},
 'cap':{'o':[[(-.43,-.08),(-.45,-.42),(-.2,-.68),(.2,-.68),(.45,-.42),(.43,-.08)],[(-.5,-.12),(-.2,-.3),(.2,-.3),(.5,-.12),(.26,-.02),(-.26,-.02)]],
        '>':[[(-.44,.02),(-.45,-.38),(-.16,-.68),(.24,-.62),(.44,-.34),(.42,-.1),(0,-.08)],[(.26,-.3),(.6,-.3),(.92,-.12),(.6,-.1),(.26,-.1)]],
        'b':[[(-.43,.0),(-.45,-.4),(-.2,-.68),(.2,-.68),(.45,-.4),(.43,.0)]]},
}
HOOD=[(0,-.82),(-.42,-.7),(-.6,-.2),(-.52,.3),(-.74,.62),(-.42,.86),(0,.96),(.42,.86),(.74,.62),(.52,.3),(.6,-.2),(.42,-.7)]
def render(p,w=0):
    w=w or K*3//4|1
    line=np.zeros((100*K,75*K),bool); fill=np.zeros_like(line); prop=Image.new('L',(75*K,100*K)); pd=ImageDraw.Draw(prop)
    for l in p.get('props',[]):
        if l[0]=='o': x,y,r=map(float,l[1:].split()); pd.ellipse([(x-r)*K,(y-r)*K,(x+r)*K,(y+r)*K],outline=255,width=K//2); continue
        v=list(map(float,l.split())); pd.line([(v[i]*K,v[i+1]*K) for i in range(0,len(v),2)],fill=255,width=K//2)
    st=[np.asarray(prop)>127,fill]; yy,xx=np.mgrid[0:100*K,0:75*K].astype('f4')
    def part(m,joint=None,r=0,core=None,cut=None):
        st[0]=st[0]&~m; st[1]=st[1]|m; e=edge(m,w)
        if joint is not None: e&=~(((xx/K-joint[0])**2+(yy/K-joint[1])**2<r*r)&core)
        if cut is not None: e&=~cut
        st[0]=st[0]|e
    late=[]
    for s in p['bodies']:
        b=body(s); W=b['W']; F=b['fl']; has=lambda c,F=F:[int(d) for t in F if t[0]==c and t[1:].isdigit() for d in t[1:]]
        def ink(ls,on,fill=()):               # details of clothes and faces, kept inside [on]
            im=Image.new('L',(75*K,100*K)); d=ImageDraw.Draw(im); [d.line([(x*K,y*K) for x,y in l],fill=255,width=K*3//8) for l in ls]; [d.polygon(q,fill=255) for q in fill]; m=np.asarray(im)>127; st[0]=st[0]|(m if on is None else m&on)
        def across(a,b,t,r): n=math.hypot(b[0]-a[0],b[1]-a[1]) or 1; x,y=a[0]+(b[0]-a[0])*t,a[1]+(b[1]-a[1])*t; u,v=-(b[1]-a[1])/n*r,(b[0]-a[0])/n*r; return [(x-u,y-v),(x+u,y+v)]
        def limb(a,rs,core,j,W=W,F=F,ink=ink):
            m=mask(lambda d:[cap(d,a[k],a[k+1],W(rs[k][0]),W(rs[k][1])) for k in range(3)]); part(m,a[0],W(j),core)
            if j<.5 and 'tee' in F: ink([across(a[0],a[1],.6,z)],m)
            if j<.5 and 'cuffs' in F: ink([across(a[1],a[2],.9,z)],m)
            if j>.5 and 'jeans' in F: ink([across(a[1],a[2],.86,z)],m)
            if j>.5 and 'shorts' in F: ink([across(a[0],a[1],.62,z)],m)
        ARM=((.25,.19),(.19,.125),(.15,.1)); LEG=((.41,.27),(.27,.2),(.21,.18)) if 'him' in F else ((.42,.24),(.24,.12),(.14,.08)) if 'her' in F else ((.4,.25),(.25,.14),(.16,.11)); slim=.72 if 'her' in F else 1; wst=((b['neck'][0]*.42+b['hip'][0]*.58),(b['neck'][1]*.42+b['hip'][1]*.58))
        def tor(d):
            for i in (0,1):
                j=(b['sh'][i][0]*.92+b['neck'][0]*.08,b['sh'][i][1]); k=(wst[0]+(i*2-1)*W(.24)*slim*b['turn'],wst[1]); cap(d,j,k,W(.26),W(.36)*slim); cap(d,k,b['hp'][i],W(.36)*slim,W(.42))
            cap(d,b['sh'][0],b['sh'][1],W(.26),W(.26)); cap(d,b['hp'][0],b['hp'][1],W(.42),W(.42)); cap(d,b['neck'],b['nt'],W(.27),W(.2)); cap(d,wst,b['neck'],W(.4)*slim,W(.4)); cap(d,b['hip'],wst,W(.42),W(.4)*slim)
        z=b['z']; c=b['hd']; a=math.radians(b['tilt']); at=lambda ex,ey,c=c,a=a,z=z:((c[0]+(ex*math.cos(a)-ey*math.sin(a))*z)*K,(c[1]+(ex*math.sin(a)+ey*math.cos(a))*z)*K)
        def hed(d):
            d.polygon([at(.39*math.cos(u)*(1-.12*max(0,math.sin(u))),.5*math.sin(u)) for u in [2*math.pi*k/40 for k in range(40)]],fill=255)
            if b['hf'] in '<>': g=1 if b['hf']=='>' else -1; d.polygon([at(g*.33,-.1),at(g*.52,.1),at(g*.34,.17)],fill=255)
        core=mask(tor); arms=[i for i in (0,1) if i not in has('n')]; legs=[] if 'nolegs' in F else [0,1]
        arm=lambda i,b=b,core=core,limb=limb:limb(b['arms'][i],ARM,core,.42); leg=lambda i,b=b,core=core,limb=limb:limb(b['legs'][i],LEG,core,.62)
        first=[i for i in legs if i in has('v')]; mid=[i for i in legs if i not in has('v') and i not in has('l')]
        for i in first: leg(i)
        for i in arms:
            if i in has('u'): arm(i)
        over='legsover' in F
        if not over:
            for i in mid: leg(i)
        cut=None
        if not over and legs:
            cut=mask(lambda d:[cap(d,b['legs'][i][k],b['legs'][i][k+1],W(LEG[k][0]),W(LEG[k][1])) for i in first+mid for k in (0,1)])
        part(core,cut=cut)
        n0,n1=b['neck'],b['nt']; ca,sa=math.cos(math.radians(b['tilt']*.6)),math.sin(math.radians(b['tilt']*.6)); on=lambda p,x,y:(p[0]+(x*ca-y*sa)*W(1),p[1]+(x*sa+y*ca)*W(1)); hi=b['hip']
        if 'hem' in F: ink([[on(hi,-1,-.02),on(hi,-.4,.1),on(hi,.4,.1),on(hi,1,-.02)]],core)
        if 'belt' in F: ink([[on(wst,-1,.05),on(wst,1,.05)]],core)
        if 'zip' in F: ink([[on(n0,-.26,-.12),on(n0,-.12,.5),on(hi,-.2,.4)],[on(n0,.26,-.12),on(n0,.12,.5),on(hi,.2,.4)]],core)
        if 'collar' in F and b['face']=='o': ink([[on(n0,-.27,-.14),on(n0,-.14,.12),on(n0,.14,.12),on(n0,.27,-.14)]],core)
        if over:
            for i in mid: leg(i)
        flare=[float(t[5:]) for t in F if t.startswith('dress')]
        if flare:
            a,c2=[tuple(b['legs'][i][0][k]*.12+b['legs'][i][1][k]*.88 for k in (0,1)) for i in (0,1)]; g=flare[0]
            if a[0]>c2[0]: a,c2=c2,a
            q=[(wst[0]-W(.42)*max(b['turn'],.6),wst[1]),(hi[0]-W(.5+g*.3),hi[1]),(a[0]-W(.3+g),a[1]),((a[0]+c2[0])/2,max(a[1],c2[1])+W(.14)),(c2[0]+W(.3+g),c2[1]),(hi[0]+W(.5+g*.3),hi[1]),(wst[0]+W(.42)*max(b['turn'],.6),wst[1])]
            part(mask(lambda d:d.polygon([(x*K,y*K) for x,y in q],fill=255)))
        if 'hood' in F: part(mask(lambda d:d.polygon([at(*q) for q in smooth(HOOD)],fill=255)))
        part(mask(hed))
        if 'hood' in F: ink([[tuple(v/K for v in at(x,y)) for y in (.72,1.3)] for x in (-.14,.14)],None)
        for t in WEAR:
            if t in F:
                hf=b['hf'] if b['hf']!='<' else '>'; g=-1 if b['hf']=='<' else 1
                if t=='long' and hf=='o': part(mask(lambda d:[d.polygon([at(*q) for q in smooth(v)],fill=255) for v in WEAR[t][hf]]))
                else: [part(mask(lambda d,v=v:d.polygon([at(g*x,y) for x,y in smooth(v)],fill=255))) for v in WEAR[t][hf]]
        if 'shades' in F:
            g=-1 if b['hf']=='<' else 1; lo=.13 if 'low' in F else 0; lens=[(-.33,-.1+lo),(-.04,-.1+lo),(-.06,.06+lo),(-.18,.13+lo),(-.31,.06+lo)]; side=[(.4,-.1),(.14,-.1),(.17,.09),(.34,.09)]; px=lambda q:tuple(v/K for v in q)
            if b['hf']=='o': ink([[px(at(-.1,-.07+lo)),px(at(.1,-.07+lo))]]+[[px(at(x,-.06)),px(at(x+.12,-.06))] for x in (-.24,.12) if lo],None,[[at(x*m,y) for x,y in lens] for m in (1,-1)])
            else: ink([[px(at(g*.2,-.07)),px(at(-g*.12,-.04))]],None,[[at(g*x,y) for x,y in side]])
        for i in arms:
            if i not in has('u') and i not in has('a'): arm(i)
        late+=[(leg,i) for i in has('l')]+[(arm,i) for i in has('a')]
        if b['hf']=='o':
            im=Image.new('L',(75*K,100*K)); d=ImageDraw.Draw(im); 'shades' in F or [d.line([at(x,-.02),at(x+.12,-.02)],fill=255,width=K*3//8) for x in (-.2,.08)]; d.line([at(-.09,.22),at(0,.25),at(.09,.22)],fill=255,width=K*3//8); st[0]=st[0]|(np.asarray(im)>127)
    for f,i in late: f(i)
    for l in p.get('over',[]):
        v=list(map(float,l.split())); part(mask(lambda d:d.polygon([(v[i]*K,v[i+1]*K) for i in range(0,len(v),2)],fill=255)))
    return st

SIZE=(720,960)
def slug(p): return re.sub('[^a-z]+','-',(p['scene']+' '+p['name']).lower().replace('é','e')).strip('-')
def save(p):
    """White lines with a soft dark edge, so they show on bright and dark scenes."""
    line=Image.fromarray((render(p)[0]*255).astype('u1')).resize(SIZE,Image.LANCZOS)
    edge=line.filter(ImageFilter.MaxFilter(5)).filter(ImageFilter.GaussianBlur(2)); l=np.asarray(line)/255; a=l+np.asarray(edge)/255*.55*(1-l)
    few=lambda v:(v*7).round()/7*255   # eight shades, to keep the files small
    white=np.where(a>0,l/np.maximum(a,1e-6),0); Image.fromarray(np.dstack([few(white)]*3+[few(a)]).astype('u1'),'RGBA').save(OUT/(slug(p)+'.webp'),lossless=True,method=6)
OUT=pathlib.Path(__file__).resolve().parent.parent/'src/main/assets/poses'

P=[]; HAIR=[]
def hair(b):                                # anyone without their own hair or hat gets the next kind
    flags=b.split('/')[5].split() if b.count('/')>4 else []
    if not any(t in flags for t in (*WEAR,'hood')): b+=(' ' if b.count('/')>4 else ' / ')+('short','long','short','bun')[len(HAIR)%4]; HAIR.append(b)
    return b
def A(scene,name,tip,*bodies,props=(),over=()):
    bodies=[hair(b) for b in bodies]
    P.append(dict(scene=scene,name=name,tip=tip,bodies=bodies,props=list(props),over=list(over)))
s='Standing'
A(s,'Easy stance','Weight on the back foot, front knee loose.','37 50 11 .85 2 -4 o / -14 -6 / 22 -28*.7 / -4 0 / 16 2')
A(s,'Hands in pockets','Leave the thumbs out, and turn a little to one side.','37 50 11 .9 0 3 o / -24 14*.8 / 24 -14*.8 / -8 -3 / 9 5')
A(s,'Arms crossed','Hold the arms loosely, and drop the shoulders.','37 50 11 .95 0 0 o / -12 78*.95 95 / 12 -72*.95 -95 / -8 -4 / 9 4')
A(s,'Hand on hip','Push the hip away from the camera.','36 50 11 .9 -3 6 o / -10 -4 / 48 -52*.9 -80 / -3 0 / 18 8')
A(s,'Fix your collar','Look to the side while the hand is busy.','37 50 11 .85 0 -4 o / -16 10*.8 / 34*.85 -128*.85 -120*.8 / -5 -2 / 14 5')
A(s,'Hand in hair','Lift the elbow, and keep the fingers soft.','37 51 11 .85 -3 6 o / -12 -4 / 128*.9 -128*.95 -112*.9 / -4 0 / 15 4')
A(s,'Walk to the camera','Take slow steps, and look past the camera.','37 50 11 .8 1 0 o / -14 4*.8 / 14 26*.7 / -6 -2 / 8 -14*.8')
A(s,'Look back','Turn away, then look over one shoulder.','37 50 11 .75 -2 4 b > / -16 -4 / 14 6 / -4 -2 / 10 4')
s='Wall'
A(s,'Foot on the wall','Shoulders on the wall, one foot up behind.','39 50 11 .4 2 -2 < / -6 -30 / 8 -20 / -8 -2 / -52 78*.95 8 / u1 v0',props=['46 5 46 97'])
A(s,'Shoulder lean','One shoulder on the wall, ankles crossed.','42 50 11 .85 9 -8 o / -20 20*.8 / 10 -30*.7 / 3 4 / -14 -10 / v0',props=['59 5 59 97'])
A(s,'Arm on the wall','Rest a forearm up high, and lean in.','32 50 11 .55 7 -4 > / -14 6 / 118 176*.8 178 / -6 -6 / 8 -6 / u1',props=['55 5 55 97'])
A(s,'Sit against it','Back flat, knees up, wrists on the knees.','54 85 13 .4 -2 2 < / -56 -80*.75 -60 / -50 -76*.75 -60 / -128 -26*.92 / -118 -14*.88 / u1 v1',props=['61 5 61 93','4 93 71 93'])
s='Sitting'
A(s,'Elbows on knees','Lean towards the camera, hands together.','37 60 12.5 .9 0*.62 0 o / -26 54 56 / 26 -54 -56 / -46*.6 -4 / 46*.6 4 / legsover',props=['10 62 64 62'])
A(s,'On the steps','One leg bent, the other stretched out.','22 60 11.6 .45 8 -4 > / 34 62 / 40 66 / 66 48 / 86 4 / u0 v0',props=['2 65 32 65 32 86 60 86 60 98'])
A(s,'Cross-legged','Sit tall, hands loose on the ankles.','37 80 13 .9 0 3 o / -22 16*.9 / 22 -16*.9 / -74*.95 72*.8 / 74*.95 -72*.8 / legsover')
A(s,'Hug your knees','Sit side-on, and turn the face to the camera.','26 86 13 .4 14 -6 > o / 22 84*.8 86 / 28 86*.8 88 / 130 18 / 122 10*.95 / u0 v0',props=['4 93 71 93'])
A(s,'Lean back','Hands behind you, one knee up.','35 87 11.2 .45 -24 14 > / -26 -6 -50 / -18 -4 -50 / 86*.95 87*.9 / 128 36*.95 / u0 v0',props=['4 93 71 93'])
s='Travel'
A(s,'Take in the view','Back to the camera, looking at the scene.','37 58 9 .85 0 0 b / -12 -5 / 12 5 / -6 -2 / 7 3')
A(s,'Arms wide','Stretch out, palms open.','37 56 9.5 .9 0 0 b / -98 -104 / 98 104 / -10 -6 / 10 6')
A(s,'Small in the scene','Stand low and to one side. The place fills the frame.','22 81 4.2 .85 0 0 b / -12 -5 / 12 5 / -6 -2 / 7 3',props=['0 62 75 62'])
A(s,'Walk away','Follow a path into the picture.','40 55 9.5 .8 0 0 b / -16 2*.8 / 16 -8 / -4 -2 / 8 -4*.75')
A(s,'Hold the straps','Both hands on your backpack straps.','37 50 11 .9 0 2 o / -40 122*.9 132 / 40 -122*.9 -132 / -7 -3 / 10 4')
A(s,'Point it out','Look where you point.','30 51 10.5 .7 0 0 > / -14 -4 / 104 100 / -8 -4 / 8 2')
A(s,'Sit on the edge','Sit with your back to the camera.','37 74 12 .9 0 0 b / -18 -4 / 18 4 / 0 0 / 0 0 / nolegs',props=['4 79 71 79'])
A(s,'Jump','Count to three, and take several.','37 50 9.2 .9 0 0 o / -140 -156 / 140 156 / -46 38 / 46 -38')
s='Close-up'
A(s,'Turn the shoulders','Body to the side, face to the camera.','35 116 24 .68 3 -4 o / -10 0 / 14 0 / 0 0 / 0 0 / nolegs')
A(s,'Chin on hand','Touch the chin lightly. No pressing.','37 116 23 .85 0 7 o / -12 10 / 33*.8 -146*1.02 -137*.85 / 0 0 / 0 0 / nolegs')
A(s,'Side view','Look out of the picture, chin slightly up.','30 116 24 .42 2 -5 > / 0 6 / 4 8 / 0 0 / 0 0 / nolegs')
A(s,'Over the shoulder','Turn away, then bring the eyes back.','34 116 24 .8 4 4 b > / -10 0 / 10 0 / 0 0 / 0 0 / nolegs')
A(s,'Hands by the face','Fingertips only, elbows down.','37 118 23 .8 0 0 o / -42*.6 151 162*.7 / 42*.6 -151 -162*.7 / 0 0 / 0 0 / nolegs')
s='Couple'
A(s,'Hand in hand','Walk close, and talk to each other.','26 50 10.5 .8 1 4 o / -14 -6 / 24 12 / -8 -2 / 8 -10*.85','48 52 10 .8 -1 -4 o / -24 -12 / 14 8 / -6 -12*.85 / 8 2')
A(s,'Foreheads together','Eyes closed, hands on the waist.','28 52 10.5 .5 4 10 > / 30 80 / 20 70 / -4 -2 / 6 0 / u1 v1','46 53 10 .5 -4 -10 < / -20 -120 / -30 -110 / 0 0 / 6 4 / u1')
A(s,'Hug from behind','Lean the heads together.','42 50 11 .85 -2 -8 o / -10 58*.9 80 / 6 -68 -80 / -8 -3 / 10 4 / a01','35 53 10 .85 1 6 o / -18 46*.8 60 / 18 -46*.8 -60 / -6 -2 / 8 3')
A(s,'Arm around','Hips touching, outside hands relaxed.','27 50 11 .85 2 4 o / -18 8*.8 / 80*.9 97*.42 130*.5 / -7 -3 / 6 2','47 53 10 .85 -2 -6 o / 0 0 / 16 -8 / -5 -2 / 8 3 / n0')
A(s,'Back to back','Lean on each other, and look out or laugh.','30 51 10.5 .5 3 -2 < / -10 40*.6 / -4 30*.6 / -10 -2 / 0 6 / u1 v1','45 52 10.2 .5 -3 2 > / 4 -30*.6 / 10 -40*.6 / 0 -6 / 10 2 / u0 v0')
A(s,'Dip','One knee bent, and hold the back firmly.','20 54 10 .55 24 10 > / 40 52 / 46 48 / -12 -10 / 34 -2 / u0','38 60 9 .5 50 6 > < / -116 -122*.8 / 14 20 / 2 0 / -56 6 / u1 v1')
A(s,'Sit together','On steps or a wall, one head on a shoulder.','26 62 11 .9 2 6 o / -26 34*.8 / 22 -10*.8 / -24*.5 -4 / 20*.5 4 / legsover','47 63 10.5 .9 -4 -14 o / -18 14*.8 / 26 -34*.8 / -18*.5 -4 / 22*.5 4 / legsover',props=['4 65 71 65'])
s='Friends'
A(s,'Arms round shoulders','Heads in, and lean towards the middle.','37 50 10 .85 0 0 o / -82 -98*.5 -130*.6 / 82 98*.5 130*.6 / -6 -3 / 6 3','19 52 9.6 .85 4 4 o / -16 6 / 0 0 / -6 -2 / 4 0 / n1','55 52 9.6 .85 -4 -4 o / 0 0 / 16 -6 / -4 0 / 6 2 / n0')
A(s,'One sits, two stand','Heads at three heights make a triangle.','20 51 10 .8 2 4 o / -18 10*.8 / 30 60*.5 / -6 -2 / 5 1','55 52 9.6 .8 -2 -4 o / -30 -60*.5 / 18 -10*.8 / -5 -1 / 6 2','37 70 10.5 .9 0 0 o / -26 32*.8 / 26 -32*.8 / -28*.5 -4 / 28*.5 4 / legsover',props=['25 73 49 73'])
A(s,'Walk in a line','Same direction, different steps.','13 56 8.4 .8 0 4 o / -12 -2 / 16 6 / -8 -2 / 8 -12*.8','30 55 8.7 .8 0 0 o / -14 -4 / 12 8 / -6 -12*.8 / 8 2','46 57 8.2 .8 0 -4 o / -14 -6 / 14 4 / -8 -2 / 8 -12*.8','62 55 8.6 .8 0 -2 o / -16 -6 / 12 2 / -6 -12*.8 / 8 2')
A(s,'Stagger the heights','Nobody\'s head level with the next.','14 55 8.4 .85 2 4 o / -14 -4 / 16 -10*.7 / -5 -2 / 5 2','60 56 8.2 .85 -2 -4 o / -16 10*.7 / 14 4 / -5 -2 / 5 2','37 51 9 .85 0 0 o / -16 -6 / 16 6 / -5 -2 / 5 2','26 71 8.8 .85 0 2 o / -22 34*.8 / 22 -34*.8 / -28*.45 -4 / 28*.45 4 / legsover','48 72 8.8 .85 0 -2 o / -22 34*.8 / 22 -34*.8 / -28*.45 -4 / 28*.45 4 / legsover')
A(s,'Jump together','Jump on the same count.','37 46 8.2 .85 0 0 o / -160 -168 / 160 168 / -40 40 / 44 -40','14 53 8 .85 0 0 o / -150 -160 / 152 160 / -46 36 / 30 -30','60 54 8 .85 0 0 o / -152 -160 / 150 160 / -30 30 / 46 -36')
A(s,'Huddle','Squeeze in until the heads touch.','16 98 17 .8 8 4 o / -10 0 / 0 0 / 0 0 / 0 0 / nolegs n1','60 98 17 .8 -8 -4 o / 0 0 / 10 0 / 0 0 / 0 0 / nolegs n0','38 106 17.5 .85 0 0 o / -10 0 / 10 0 / 0 0 / 0 0 / nolegs')
s='Family'
A(s,'On the shoulders','Hold the ankles, and both look up.','37 33 8.8 .75 0 0 o / -118 -146 / 118 146 / -42*.55 2 / 42*.55 -2 / kid l01','37 58 9.6 .9 0 0 o / -34*.9 72*.5 80*.6 / 34*.9 -72*.5 -80*.6 / -7 -3 / 8 3 / a01')
A(s,'Swing','Lift on three. Take several.','14 53 9.8 .8 3 6 o / -14 -4 / 34 40 / -8 -3 / 8 2','61 53 9.8 .8 -3 -6 o / -34 -40 / 14 4 / -8 -2 / 8 3','37 62 8.4 .8 0 0 o / -128 -118 / 128 118 / -16 34 / 20 40 / kid')
A(s,'Piggyback','Child looks over the shoulder.','39 49 9 .8 16 4 o / -16 -26*.6 / 0 0 / -62*.75 14*.8 / 62*.75 -14*.8 / kid l01 a0 n1','37 54 10 .85 0 -8 o / -30 50*.6 60 / 30 -50*.6 -60 / -7 -3 / 8 3 / a01')
A(s,'Down to their height','Kneel, and bring the faces level.','46 69 10.2 .5 -4 -4 < / -46 -70 / -36 -60 / -84 -2 / 4 82 / u1 v1','22 70 9.2 .75 0 2 > / -12 -4 / 40 70*.7 / -4 -2 / 5 2 / kid',props=['4 90.5 71 90.5'])
A(s,'Kids in front','Parents behind, hands on small shoulders.','25 49 10 .85 2 4 o / -16 -6 / 8 14 / -6 -2 / 5 2','50 51 9.6 .85 -2 -4 o / -8 -14 / 16 6 / -5 -2 / 6 2','30 68 9 .8 0 0 o / -12 -4 / 12 4 / -5 -2 / 5 2 / kid','46 70 8.4 .8 0 0 o / -12 -4 / 12 4 / -5 -2 / 5 2 / kid')
A(s,'Siblings back to back','Sit down, lean back, and tell a joke.','30 85 12 .45 4 -4 < / -44 -64*.7 / -38 -60*.7 / -128 -22 / -118 -10 / kid u1 v1','44 85 12 .45 -4 4 > / 38 60*.7 / 44 64*.7 / 118 10 / 128 22 / kid u0 v0',props=['4 93 71 93'])
s='Café'
A(s,'At the table','Chin on one hand, the other arm flat.','37 108 19 .9 0 6 o / -34*.75 80*.95 84 / 34*.8 -146*.98 -136*.9 / 0 0 / 0 0 / nolegs',props=['0 87 75 87'])
A(s,'Hold the cup','Both hands round it, and look over the rim.','37 108 19 .9 0 0 o / -42*.8 125*.92 125*.8 / 42*.8 -125*.92 -125*.8 / 0 0 / 0 0 / nolegs',props=['0 87 75 87'],over=['32 61 33.4 70 40.6 70 42 61'])
A(s,'Look out of the window','Face the light, and let it fall on one side.','30 106 18.5 .5 6 -4 > / 6 66*.75 84*.8 / 18 78*.55 88*.8 / 0 0 / 0 0 / nolegs u0',props=['0 87 75 87','66 4 66 87'])
A(s,'Across the table','Lean in and talk. Shoot from the side.','15 76 12 .45 10 0 > / 30 82*.8 / 38 86*.8 / 80 6 / 88 0 / u0 v0','60 76 11.6 .45 -10 0 < / -38 -86*.8 / -30 -82*.8 / -88 0 / -80 -6 / u1 v1',props=['24 64 51 64','37.5 64 37.5 96'])
s='Beach'
A(s,'Along the water','Walk at the edge, and look at the sea.','34 57 10 .5 3 2 > / -22 -8*.9 / 26 34*.9 / -22 -34 / 24 6 / u0 v0',props=['0 88 20 90 40 87 58 89 75 87'])
A(s,'Sit in the sand','Knees up, arms round them, back to the sun.','30 84 12 .45 16 -8 > / 40 86*.8 / 46 88*.8 / 132 20*.95 / 124 12*.95 / u0 v0',props=['0 92 75 92','0 40 75 40'])
A(s,'Hold your hat','One hand on the hat, the other loose.','37 52 11 .85 -3 6 o / -14 -6 / 132*.8 -146*.8 -110*.6 / -4 0 / 16 5',over=['27.5 12.6 30.5 11.4 32 11.2 33 5.6 39.6 5.9 40.8 11.6 43 12 45 13.4 36 12.6'])
A(s,'Splash','Kick the water towards the light. Take several.','33 52 10.5 .55 -8 4 > / -50 -72*.9 / 70 95 / -4 -4 / 62 52 / u0 v0',props=['0 91 75 91','60 84 64 78','64 86 70 81','56 82 58 76'])
s='Work'
A(s,'Arms folded','Turn slightly, shoulders down, small smile.','37 88 17 .9 0 0 o / -12 78*.95 95 / 12 -72*.95 -95 / -6 -2 / 8 3')
A(s,'Hands together','Fingers touching, just above the waist.','37 90 17 .9 0 2 o / -18 56*.85 60*.7 / 18 -56*.85 -60*.7 / -6 -2 / 8 3')
A(s,'Sit on the desk','Half sitting, one foot on the floor.','35 57 11 .7 2 -2 o / -24 -4 / 20 -36*.8 / -8 -3 / 48*.8 6 / legsover',props=['8 60 66 60','12 60 12 95','62 60 62 95'])
A(s,'Button the jacket','Look away from the camera while you do it.','37 50 11 .85 0 -4 o / -18 58*.85 60*.6 / 20 -66*.85 -60*.6 / -6 -3 / 10 4')
s='Selfie'
A(s,'Phone up high','Arm up, chin down, eyes to the lens.','40 122 25 .8 4 6 o / -138*.7 -160*.8 / 12 4 / 0 0 / 0 0 / nolegs')
A(s,'Turn your head','Show three quarters of the face, not all of it.','34 118 24 .7 -4 8 o / -10 0 / 16 0 / 0 0 / 0 0 / nolegs')
A(s,'Two of you','Cheeks close, and the taller one holds the phone.','22 116 21 .8 7 5 o / -130*.6 -160*.8 / 0 0 / 0 0 / 0 0 / nolegs n1','52 118 20.5 .8 -7 -6 o / 0 0 / 12 2 / 0 0 / 0 0 / nolegs n0')
A(s,'Everyone in','Longest arm in front, the rest lean in behind.','15 82 13 .8 6 4 o / -10 0 / 0 0 / -6 -2 / 8 3 / n1','37 80 13 .8 0 0 o / 0 0 / 0 0 / -6 -2 / 8 3 / n01','60 82 13 .8 -6 -4 o / 0 0 / 10 0 / -6 -2 / 8 3 / n0','24 112 18 .85 4 2 o / -124*.6 -150*.6 / 0 0 / 0 0 / 0 0 / nolegs n1','52 112 17.5 .85 -4 -4 o / 0 0 / 12 0 / 0 0 / 0 0 / nolegs n0')

s='Men'
A(s,'Street squat','Heels down, arms loose. Hold the camera low.','37 72 11.5 .8 0*.86 0 o / -44*.95 24*.9 10 / 44*.95 -24*.9 -10 / -98*.86 14*.9 / 98*.86 -14*.9 / him jeans collar tee cap legsover')
A(s,'Sit on the kerb','Knees wide, forearms on them, look away.','36 71 12 .8 6*.9 -4 o > / -32 46*.8 30 / 36 -20*.9 -10 / -84*.7 -10 / 84*.75 12 / him jeans short shades tee legsover',props=['0 76 75 76','0 80 75 80'])
A(s,'Check the watch','Wrist up, eyes down, one step forward.','37 50 11 .8 2 8 o / -26 96*.8 100 / 24 -102*.72 -108 / -5 -2 / 12 3 / him jeans hem collar cuffs short')
A(s,'Jacket over the shoulder','Hook it on one finger, other hand in a pocket.','36 50 11 .85 -2 5 o / -26 18*.8 / 38*.62 -168*.7 -160*.6 / -5 -2 / 14 5 / him jeans hem collar tee shades short',props=['43 23 53 27 57 44 54 55 45 54 43 40'])
A(s,'Hood up','Hands in the front pocket, chin down.','37 50 11 .9 0 2 o / -22 42*.8 70*.6 / 22 -42*.8 -70*.6 / -7 -3 / 9 4 / him jeans hem hood')
A(s,'Lean on the car','Sit back on it, ankles crossed, arms folded.','37 54 11 .85 -2 6 o / -12 78*.95 95 / 12 -72*.95 -95 / 8 12*.96 / -6 -14*.96 / him jeans short shades cuffs',props=['0 58 5 53 18 51 27 39 52 39 63 51 75 53','29 50 32 42 40 42 40 50 29 50','42 50 42 42 50 42 57 50 42 50','0 78 75 78','o10 80 7','o10 80 3','o66 80 7','o66 80 3'])
A(s,'Mid-stride','Walk past the camera, one hand in a pocket.','36 53 10.8 .55 4 -2 > / -20 26*.9 / 20 18*.75 / -24 -40 / 26 4 / him jeans hem short shades u0 v0')
A(s,'Fix the shades','Fingers on the frame, eyes off to the side.','36 90 17 .85 2 -4 o / -14 -4 / 40*.5 -151*1.05 -148 / -6 -2 / 8 3 / him short shades zip collar')
A(s,'Hands behind your head','Elbows wide, chest open, look past the lens.','37 91 17 .9 0 -4 o / -122*.84 122*1.04 100 / 122*.84 -122*1.04 -100 / -6 -2 / 8 3 / him short tee collar u01')
A(s,'Own the steps','Elbows on the step behind, legs stretched out.','28 66 11 .5 -28 22 > o / -26 62*.9 80 / -12 58*.95 76 / 58 40*.95 / 84 10 / him jeans cap tee u0 v0',props=['0 56 15 56 15 72 33 72 33 86 53 86 53 97 75 97'])
A(s,'Tie your laces','One knee down, and look up at the camera.','30 72 11.5 .5 26 -20 > o / 36 34 / 48 36*.95 / 28 -88*.9 / 92*.95 4 / him jeans short hem u0 v0',props=['4 94 71 94'])
s='Women'
A(s,'Cross your legs','One hip out, one hand on it, chin over a shoulder.','37 50 11 .8 -4 8 o / -12 -4 / 50 -54*.9 -80 / 9 6 / -7 -12 / her long belt jeans v0')
A(s,'Mirror shot','Phone over your face, hip to the side.','36 53 11 .8 -4 4 o / -60*.55 150 150*.8 / 48 -52*.9 -80 / -2 0 / 17 7 / her long belt jeans',props=['12 6 62 6 62 95 12 95 12 6'],over=['31.4 9.6 37.2 9.4 37.6 20.8 31.8 21'])
A(s,'Glance back','Walk away, then look over your shoulder.','37 51 11 .75 -3 4 b > / -46 56*.9 80 / 14 8 / -4 -2 / 12 -6*.9 / her long dress.1')
A(s,'Kick a heel up','Bend one knee behind you, and laugh.','36 52 11 .5 -4 6 > / -30 -14 / 26 60*.9 / -14 -98*.95 / 2 1 / her long dress.25 u0 v0')
A(s,'Spin the skirt','Turn fast, arms out. Take several.','37 52 9.6 .75 3 8 o > / -74 -96 / 78 100 / -6 -3 / 14 -16*.85 / her long dress1.3')
A(s,'Hands in your hair','Elbows high, eyes closed or down.','37 90 17 .8 -3 6 o / -128*.8 134*.8 110*.6 / 126*.8 -132*.8 -110*.6 / -5 -2 / 9 3 / her long belt')
A(s,'Shades down','Pull them down a little, look over the top.','37 116 23 .75 2 7 o / -12 6 / 32*.55 -158 -155*.9 / 0 0 / 0 0 / her long shades low nolegs')
A(s,'Sit on the steps','Knees together to one side, chin on a hand.','30 63 11.5 .55 10 -4 > o / 30 60*.8 / 58*.8 -146 -146*.8 / 72 -6 / 80 4 / her long jeans u0 v0',props=['0 70 36 70 36 88 75 88'])
A(s,'Floor pose','One leg long, one knee up, hair falling back.','31 86 11.6 .45 -26 -2 > / -24 -6 -50 / 60*.9 74*.9 / 86*.98 88*.95 / 136 30*.95 / her long u0 v0',props=['4 92 71 92'])
A(s,'Coffee run','Walk on, cup up, look away from the camera.','36 52 11 .7 2 -3 o > / -18 -6 / 26 150*.8 150*.6 / -8 -4 / 12 -10*.9 / her bun shades belt jeans',over=['51.4 23.4 57.2 23.4 56.2 32.6 52.4 32.6'])
A(s,'Low crouch','One knee down, elbow on the other, eyes up.','30 74 11.4 .5 6 -8 > o / -10 20*.9 / 52*.9 84*.6 / 34 -88*.9 / 88*.95 2 / her bun jeans belt u0 v0',props=['4 96 71 96'])

if __name__=='__main__':
    if len(sys.argv)>1:
        some=[p for p in P if p['scene'] in sys.argv[2:]]; w,h=300,400; sheet=Image.new('RGB',(7*(w+6),(len(some)+6)//7*(h+6)),(30,30,30))
        with Pool(4) as pool:
            for i,(l,f) in enumerate(pool.map(render,some)): a=np.where(f,120,90).astype('u1'); a[l]=255; sheet.paste(Image.fromarray(a).resize((w,h),Image.LANCZOS).convert('RGB'),(i%7*(w+6),i//7*(h+6)))
        sheet.save(sys.argv[1]); sys.exit()
    shutil.rmtree(OUT,ignore_errors=True); OUT.mkdir(parents=True)
    with Pool(4) as pool: pool.map(save,P)
    (OUT/'list.tsv').write_text(''.join('\t'.join((slug(p),p['scene'],p['name'],p['tip']))+'\n' for p in P))
    print(len(P),'poses')
