#!/usr/bin/env python3
"""Near Orbit · original flight computer. Pure synthesis. No source voices, voice models or sampled audio."""
from array import array
from math import cos, exp, pi, sin, sqrt, tanh, tau
from random import Random

RATE = 48000
MS = RATE // 1000
OFFSET = 2560 * MS
# Timing in milliseconds within the utterance. The call sign Yi is articulated between Gui and Hao.
# start, onset, rhyme, contour, relative gain
LINE = [
    (0, 'j', [(0,'i'),(76,'i'),(124,'in'),(187,'n'),(230,'n')], (202,179,117,98), .96),       # 近
    (307, 'g', [(0,'u'),(53,'u'),(123,'e'),(171,'ei'),(217,'i')], (130,105,88,116), .91),  # 轨
    (554, '', [(0,'i'),(215,'i')], (148,152,198,196), .88),                         # 一
    (774, 'h', [(0,'a'),(77,'a'),(134,'ao'),(205,'ou'),(259,'u')], (196,167,109,84), 1.),  # 号
    (1294, 'zh', [(0,'u'),(45,'u'),(94,'schwa'),(134,'en'),(174,'n'),(226,'n')], (149,116,93,122), .93), # 准
    (1607, 'b', [(0,'labial'),(24,'e'),(61,'e'),(128,'ei'),(222,'i')], (187,151,105,93), .98),    # 备
    (1861, 'j', [(0,'i'),(31,'i'),(92,'a'),(132,'a'),(204,'ao'),(246,'ou')], (168,176,176,162), 1.), # 交
    (2168, 'h', [(0,'u'),(48,'u'),(102,'e'),(169,'ei'),(295,'i')], (172,151,98,81), .98) # 会
]
# F1..F4 in Hz, relative amplitude and partial nasal closure.
VOWELS = {
    'i':     (282, 2320, 3140, 3810, .88, 0),
    'in':    (330, 2070, 2980, 3690, .78, .3),
    'n':     (252, 1680, 2570, 3690, .49, 1.),
    'u':     (311,  725, 2120, 3550, .79, 0),
    'labial':(439, 1230, 2270, 3500, .70, 0),
    'schwa': (510, 1450, 2520, 3550, .96, 0),
    'en':    (415, 1550, 2570, 3620, .77, .3),
    'e':     (527, 1910, 2670, 3680, 1., 0),
    'ei':    (390, 2150, 2780, 3690, .91, 0),
    'a':     (815, 1240, 2480, 3600, 1., 0),
    'ao':    (605, 970, 2420, 3610, .92, 0),
    'ou':    (426,  815, 2270, 3600, .75, 0)
}
# onset duration, overlap into rhyme, amplitude, noise resonances.
ONSETS = {
    'j':  (65, 12, .39, ((3190,1130,1.),(5450,2270,.44),(2240,620,.43))),
    'g':  (31, 10, .20, ((1360,720,.9),(1820,580,.53),(2890,1440,.16))),
    'h':  (126, 65, .16, ((1030,610,.81),(1690,1090,.47),(3590,1760,.22))),
    'zh': (83, 15, .42, ((2100,850,1.),(3840,1770,.54),(5670,2200,.46))),
    'b':  (22,  8, .23, ((620,300,1.1),(1270,570,.42),(3800,1700,.16))),
    '':   (0, 0, 0, ())
}

def smooth(t):
    x = min(1., max(t,0.))
    return x*x*(3.-2.*x)

def interp(knots,t):
    i=0
    while i+2<len(knots) and knots[i+1][0]<t:
        i+=1
    ta,a=knots[i]
    tb,b=knots[i+1]
    q=smooth((t-ta)/(tb-ta))
    return tuple(x+q*(y-x) for x,y in zip(a,b))

def pole(f,bw):
    r=exp(-pi*bw/RATE)
    a=2*r*cos(tau*f/RATE)
    b=-r*r
    return 1.-a-b,a,b

def rms(seq):
    return sqrt(sum(x*x for x in seq)/len(seq))

def fricative(symbol,rand):
    duration,_,amp,peaks=ONSETS[symbol]
    n=duration*MS
    wave=[0.]*n
    if not n:
        return wave
    src=[2*rand()-1 for _ in range(n)]
    for f,bw,m in peaks:
        g,a,b=pole(f,bw)
        y1=y2=0.
        for i,x in enumerate(src):
            y=g*x+a*y1+b*y2
            wave[i]+=(y-y1)*m/f
            y2,y1=y1,y
    norm=amp/rms(wave)
    for i,y in enumerate(wave):
        u=i/n
        if symbol in ('b','g'):
            env=exp(-u*5)+.18
        elif symbol=='h':
            env=smooth(u*2.50)
        else:
            env=.61+2.23*exp(-u*14)
        wave[i]=y*norm*env*smooth(u/.018)*smooth((1-u)/.34)
    return wave

def syllable(targets,pitches,rand,aspirate):
    length=targets[-1][0]
    n=MS*length
    knots=[(t,VOWELS[k]) for t,k in targets]
    contour=[(t,(p,)) for t,p in zip((0,.25*length,.74*length,length),pitches)]
    y1=[0.]*5
    y2=y1[:]
    wave=[]
    amps=[]
    phase=.92
    jitter=1.
    for i in range(n):
        if i%12==0:
            t=i/MS
            f1,f2,f3,f4,amp,nasal=interp(knots,t)
            hz=interp(contour,t)[0]+1.95*sin(t*.037)+.75*sin(t*.122)
            poles=(pole(f1,85+70*nasal), pole(f2,109+160*nasal), pole(f3,152+200*nasal),
                   pole(f4,230),pole(4470,330))
        # Short glottal pulse with a sharp closing edge plus weak aspiration.
        phase+=hz/RATE*jitter
        if phase>=1.:
            phase-=1.
            jitter=.986+.028*rand()
        src=sin(pi*phase/.32) if phase<.32 else 0.
        if .32<=phase<.425:
            src=-.32/.105*sin(pi*(phase-.32)/.105)
        voice=smooth((i/MS-3)/41.) if aspirate else 1.
        x=voice*src+(.083*voice+1.32*(1-voice))*(rand()*2-1)*(.75+src*.6)
        for j,(g,a,b) in enumerate(poles):
            x=x*g+y1[j]*a+y2[j]*b
            y2[j],y1[j]=y1[j],x
        wave.append(x)
        amps.append(amp)
    # Slow, symmetric level control for formant changes, before syllable fades.
    energy=[0.]
    for x in wave:
        energy.append(energy[-1]+x*x)
    w=20*MS
    for i,x in enumerate(wave):
        lo=max(i-w,0)
        hi=min(i+w,n)
        env=smooth(i/(16*MS))*smooth((n-1-i)/(28*MS))
        wave[i]=x*amps[i]*env/sqrt(.0001+(energy[hi]-energy[lo])/(hi-lo))
    return wave

def speech():
    rand=Random(0x524144494F).random
    line=[0.]*(2650*MS)
    for ms,symbol,rhyme,pitches,gain in LINE:
        hiss=fricative(symbol,rand)
        onset=ms*MS
        voice=onset+len(hiss)-ONSETS[symbol][1]*MS
        for j,x in enumerate(hiss):
            line[onset+j]+=gain*x
        for j,x in enumerate(syllable(rhyme,pitches,rand,symbol=='h')):
            line[voice+j]+=gain*x
    # Narrow intercom band. Low-pass the saturation and add very short metallic returns.
    hf=1.-exp(-tau*175/RATE)
    lf=1.-exp(-tau*5280/RATE)
    low=high=0.
    wet=[]
    for i,x in enumerate(line):
        low+=hf*(x-low)
        x=tanh(.60*(x-low))
        high+=lf*(x-high)
        wet.append(high)
    out=array('h')
    for i,x in enumerate(wet):
        early = wet[i-17*MS] if i>=17*MS else 0.
        late = wet[i-29*MS] if i>=29*MS else 0.
        y=x+.077*early-.048*late
        out.append(round(y*15200*smooth((len(wet)-1-i)/(13*MS))))
    return out
