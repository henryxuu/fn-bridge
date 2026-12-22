#!/usr/bin/env python3
"""Original procedural 7.1 cue. No inputs, recorded voices or media dependencies."""
from array import array
from hashlib import sha256
from math import cos, exp, log10, pi, sin, sqrt, tau
from pathlib import Path
from random import Random
import sys

from intercom import speech, OFFSET

RATE = 48_000
N = 30 * RATE
NAMES = 'FL FR FC LFE BL BR SL SR'.split()
FL, FR, FC, LFE, BL, BR, SL, SR = range(8)
MIX = [array('f', [0.0]) * N for _ in NAMES]
STEP = tau / RATE


def rise(x):
    x = min(1., max(0., x))
    return x * x * (3 - 2 * x)


def span(start, end):
    return range(round(start * RATE), min(N, round(end * RATE)))


def lp(hz):
    return 1.0 - exp(-STEP * hz)


def cabin():
    # Each wall has a different motor, airflow and fan modulation.
    for k, ch in enumerate((FL, FR, BL, BR, SL, SR)):
        rand = Random(0xCA81 + k).random
        band, lo = lp(530 + 129*k), lp(88 + 13*k)
        high = low = 0.0
        freq = (73.40, 109.95, 146.81, 73.67, 219.86, 147.25)[k]
        wall = MIX[ch]
        for i in span(0, 21):
            t = i / RATE
            high += band * (rand() * 2 - 1 - high)
            low += lo * (high - low)
            intro = 1 - .72*rise((t-7.3)/2) - .28*rise((t-19)/2)
            duck = 1 - .72*rise((t-2.55)/.42)*rise((5.42-t)/.42)
            fan = .84 + .16*sin(t*(1.2+.17*k) + 2*k)
            hum = sin(tau*freq*t + k + .36*sin(t*1.7 + k))
            wall[i] += intro * duck * fan * (.106*(high-low) + .012*hum)
    # Only low, slowly enveloped oscillators are ever sent to LFE.
    for i in span(0, 9):
        t = i/RATE
        duck = 1 - .68*rise((t-2.5)/.5)*rise((5.5-t)/.5)
        MIX[LFE][i] += .027*duck*rise((9-t)/1.7)*sin(tau*36.71*t + .14*sin(1.9*t))


def puff(ch, at, length, amp, cutoff, seed):
    # A mechanical pressure release, isolated from the electronic call.
    rnd = Random(seed).random
    a, b = lp(cutoff), lp(cutoff*.21)
    fast = slow = 0.0
    for i in span(at, at+length):
        t = i/RATE - at
        fast += a * (2*rnd()-1-fast)
        slow += b * (fast-slow)
        MIX[ch][i] += amp * (fast-slow) * rise(t/.026) * rise((length-t)/(.55*length))


def ping(ch, at, seconds, hz, amp, bend=0., decay=4., metal=0.):
    for i in span(at, at+seconds):
        t = i/RATE - at
        env = rise(t/.005) * rise((seconds-t)/min(.05, seconds*.42))
        env *= exp(-decay*t/seconds)
        phase = tau * (hz*t + bend*.5*t*t/seconds)
        MIX[ch][i] += amp*env*(sin(phase) + metal*sin(2.41*phase+.16))


def radio():
    # Dry, non-verbal centre locator. Leave all of 3.000-5.000 s free in FC.
    puff(FC, .66, .23, .22, 3650, 118)
    ping(FC, .735, .112, 756, .14, 142, .75, .08)
    ping(FC, .907, .21, 1174.66, .165, -22, .77, .06)
    ping(FC, 1.214, .32, 880, .177, -25, .93, .09)
    puff(FC, 1.53, .48, .112, 2820, 119)
    ping(FC, 2.034, .164, 932, .106, -107, 1.1)
    puff(FC, 2.16, .26, .154, 3580, 120)
    puff(FC, 5.25, .24, .139, 2340, 121)
    ping(FC, 5.34, .12, 880, .12, 88, .5)
    ping(FC, 5.51, .24, 1174.66, .137, -32, 1.0)
    for ch, t, f in ((SL, .28, 378), (FR, 1.85, 632), (BR, 2.49, 321),
                     (SR, 5.15, 531), (BL, 6.16, 221), (FL, 7.27, 384)):
        ping(ch, t, .147, f, .097, -22, 5.9, .52)
        ping(ch, t+.067, .092, 1.43*f, .05, 13, 6.1, .56)
    puff(BR, 5.92, 1.13, .138, 2190, 122)
    puff(SL, 6.51, .92, .132, 1370, 123)


# Horizontal bed, positive angles to the right. Consecutive speakers share
# constant power. The centre and both left surround positions are distinct.
ARC = ((-150., BL), (-90., SL), (-30., FL), (0., FC), (30., FR), (90., SR))
PATH = ((8., 38.), (9.35, 30.), (10.2, 26.), (12., 0.), (14., -30.),
        (15.5, -54.), (16.55, -90.), (18., -150.), (20., -150.))


def flyby():
    rand = Random(0xF17B).random
    a, b, c, d = lp(4550), lp(1470), lp(319), lp(87)
    edge = mid = bass = rumble = rotor = turbine = sub = 0.0
    seg, speaker = 0, 4
    for i in span(8, 20):
        t = i/RATE
        if t > PATH[seg+1][0]:
            seg += 1
        t0, x0 = PATH[seg]
        t1, x1 = PATH[seg+1]
        angle = x0 + (x1-x0)*(t-t0)/(t1-t0)
        if speaker and angle < ARC[speaker][0]:
            speaker -= 1
        a0, left = ARC[speaker]
        a1, right = ARC[speaker+1]
        pan = (angle-a0)/(a1-a0) * pi/2

        # A continuous pitch curve shifts down as the ship passes the seat.
        near = exp(-((t-15.37)/1.15)**2)
        shift = 1.223 - .512*rise((t-14.0)/2.75) + .017*sin(2.55*t)
        rotor += STEP*86.9*shift
        turbine += STEP*(386*shift + 19*sin(.92*t))
        sub += STEP*39.8*shift
        edge += a*(2*rand()-1-edge)
        mid += b*(edge-mid)
        bass += c*(mid-bass)
        rumble += d*(bass-rumble)
        pulsing = 1 + .15*sin(2.7*rotor) + .077*sin(.136*rotor)
        air = (.28+.23*near)*(edge-mid) + .55*(mid-bass) + 1.4*(bass-rumble)
        engines = (.110*sin(rotor+.18*sin(4*t)) + .071*sin(2.015*rotor)
                   + .055*sin(3.082*rotor) + .026*sin(6.07*rotor+.57))
        whine = (.039*sin(turbine+.6*sin(.14*rotor))
                 + .019*sin(2.03*turbine) + .011*sin(4.17*turbine))
        env = rise((t-8)/1.54)*rise((20-t)/1.95)
        env *= .49 + .32*rise((t-9)/5.3) + .18*near - .23*rise((t-16.25)/2.5)
        dry = env * (engines + whine + pulsing*air)
        MIX[left][i] += dry*cos(pan)
        MIX[right][i] += dry*sin(pan)
        MIX[LFE][i] += env*(.085+.052*near)*sin(sub+.10*sin(4*t))
    puff(BL, 17.58, 2.33, .122, 1950, 309)


def dawn():
    # Staggered harmonics slowly open from D and A to a warm D(add9).
    # Independent vibrato, onsets and partials avoid a duplicated stereo bed.
    layers = ((FL, 146.83, 20.1, .092), (FR, 220.00, 20.22, .085),
              (BL, 220.28, 20.55, .054), (BR, 146.56, 20.73, .053),
              (SL, 293.35, 21.03, .052), (SR, 329.85, 21.65, .051),
              (FC, 293.66, 21.92, .048), (FL, 369.99, 22.55, .058),
              (FR, 440.08, 22.94, .059), (BL, 586.73, 23.5, .027),
              (BR, 739.45, 24.0, .026), (SR, 440.53, 24.33, .034),
              (SL, 370.26, 24.59, .035), (FC, 659.25, 25.41, .021))
    for k, (ch, hz, start, amp) in enumerate(layers):
        dest = MIX[ch]
        for i in span(start, 30):
            t = i/RATE - start
            opening = rise(t/3.02)
            glow = .66 + .34*rise((t+start-22.5)/5)
            ampmod = .93 + .07*sin(t*(1.07+.12*k)+k)
            p = tau*hz*t + .29*sin(t*(2.18+.085*k)+k) + .133*sin(t*.96) + 2.85*k
            dest[i] += amp*opening*ampmod*glow*(
                sin(p) + .238*sin(2.002*p+.42) + .094*glow*sin(3.0007*p+.75))
    for i in span(20, 30):
        t = (i-20*RATE)/RATE
        MIX[LFE][i] += .073*rise(t/5.49)*sin(tau*36.708*t+.13*sin(t))
    for ch, at, freq in ((BR, 22.21, 879.4), (SR, 23.12, 1174.6), (FR, 24.29, 1479.9),
                         (FL, 25.09, 1318.5), (SL, 26.05, 1174.5), (BL, 26.64, 880.3)):
        ping(ch, at, 2.8, freq, .025, -2.3, 3.3, .09)


def reflections():
    # Short asymmetric reflections. No feed to the centre or subwoofer.
    for src, dst, delay_ms, amount in (
            (FC, FL, 14.1, .09), (FC, FR, 19.7, .082),
            (FR, SR, 21.7, .116), (FL, SL, 15.3, .115),
            (FL, BR, 35.1, .062), (FR, BL, 41.2, .063),
            (SL, BL, 28.8, .091), (SR, BR, 33.2, .093),
            (BL, FL, 46.1, .062), (BR, FR, 55.4, .061)):
        delay = round(delay_ms*RATE/1000)
        a = lp(2430)
        echo = 0.
        source, dest = MIX[src], MIX[dst]
        for i in range(N-delay):
            echo += a * (source[i]-echo)
            dest[i+delay] += amount * echo


def finish():
    # The requested fade is applied to all stems after their reflections.
    for i in (*span(0, .08), *span(28.5, 30)):
        gain = rise(min(i/(.08*RATE), (N-1-i)/(1.5*RATE)))
        for stem in MIX:
            stem[i] *= gain
    peak = max(max(abs(min(a)), abs(max(a))) for a in MIX)
    fold = 0.
    for fl, fr, fc, sub, bl, br, sl, sr in zip(*MIX):
        shared = .707107*fc + .5*sub
        fold = max(fold, abs(fl + shared + .707107*(sl+bl)), abs(fr + shared + .707107*(sr+br)))
    gain = min(.69/peak, .81/fold)
    print(f'Background peak {20*log10(peak*gain):.2f} dBFS; reference stereo fold {20*log10(fold*gain):.2f} dBFS')
    # Quantize the atmosphere separately. Preserve every sample of the seven
    # other channels. The flight computer uses only the dry centre speaker.
    voice = speech()
    assert not any(MIX[FC][OFFSET:OFFSET+len(voice)])
    for t, leader in ((1.31, FC), (9.5, FR), (12, FC), (14.1, FL),
                      (15.5, FL), (16.55, SL), (18.1, BL), (27.9, None)):
        s = round((t-.14)*RATE)
        e = round((t+.14)*RATE)
        rms = [sqrt(sum(x*x for x in ch[s:e])/(e-s))*gain for ch in MIX]
        db = [20*log10(max(1e-6, x)) for x in rms]
        print(f'{t:5.2f}s RMS dBFS  ' + ' '.join(f'{n} {v:5.1f}' for n, v in zip(NAMES, db)))
        if leader is not None:
            assert db[leader] > max(db[c] for c in range(8) if c not in (leader, LFE))
    assert array('h').itemsize == 2
    raw = array('h', [0])*(N*8)
    scale = gain * 32767
    for c, stem in enumerate(MIX):
        raw[c::8] = array('h', (round(x*scale) for x in stem))
    raw[OFFSET*8+FC:(OFFSET+len(voice))*8+FC:8] = voice
    if sys.byteorder != 'little':
        raw.byteswap()
    assert len(raw)*raw.itemsize == 23_040_000
    print('SHA256', sha256(raw).hexdigest())
    return raw


if __name__ == '__main__':
    if sys.argv[1:] not in ([], ['--check']):
        raise SystemExit('usage: python3 orbit71.py [--check]')
    cabin()
    radio()
    flyby()
    dawn()
    reflections()
    audio = finish()
    if '--check' not in sys.argv:
        path = Path(__file__).resolve().with_suffix('.pcm')
        with path.open('xb') as stream:
            audio.tofile(stream)
        print(path.name)
