#!/usr/bin/env python3
"""Read the encoded film. Check stereo geometry, timing, eight channels and the spoken cue."""
from array import array
from pathlib import Path
from subprocess import check_output
from hashlib import sha256
import sys
import json
from math import sqrt, log10
from intercom import speech, OFFSET

RATE=48000
COUNT=RATE*30
NAMES='FL FR FC LFE BL BR SL SR'.split()


def validate(path, reference):
    def decode(*a):
        return check_output(['ffmpeg','-nostdin','-loglevel','error','-xerror','-i',path,*a,'pipe:1'])
    obj=json.loads(check_output(['ffprobe','-loglevel','error','-show_format','-show_streams',
                                 '-count_frames','-of','json',path]))
    video,audio=obj['streams']
    assert len(obj['streams'])==2 and float(obj['format']['duration'])==30.
    assert video['codec_name']=='h264' and (video['width'],video['height'])==(1920,540)
    assert video['tags']['stereo_mode']=='left_right'
    assert video['pix_fmt']=='yuv420p' and video['sample_aspect_ratio']=='1:1'
    assert video['r_frame_rate']=='24/1' and int(video['nb_read_frames'])==720
    assert audio['codec_name']=='pcm_s16le' and audio['channels']==8 and int(audio['sample_rate'])==RATE
    print('H.264 SBS 1920x540, 24 fps, 720 frames. PCM16 48 kHz 8 channels.')
    pcm=decode('-map','0:a','-c:a','copy','-f','s16le')
    assert len(pcm)==COUNT*16
    if reference:
        assert reference.read_bytes()==pcm
        print('Complete PCM stream matches the generated eight-channel master.')
    # Each 1 ms Matroska presentation timestamp must match the frame or
    # packet beginning within the resolution of the container time base.
    def timestamps(stream):
        args=['ffprobe','-loglevel','error','-select_streams',stream,'-show_packets',
              '-show_entries','packet=pts_time,size','-of','json',path]
        return json.loads(check_output(args))['packets']
    video_pts=sorted(float(p['pts_time']) for p in timestamps('v'))
    first_audio_frame=0
    for p in timestamps('a'):
        assert abs(float(p['pts_time'])-first_audio_frame/RATE)<=.000501
        size=int(p['size'])
        assert size%16==0
        first_audio_frame+=size//16
    assert first_audio_frame==COUNT and len(video_pts)==720
    assert all(abs(n/24-t)<=.000501 for n,t in enumerate(video_pts))
    print('All audio and video timestamps agree within 0.5 ms.')
    print('PCM SHA-256',sha256(pcm).hexdigest())
    data=array('h',pcm)
    if sys.byteorder!='little':
        data.byteswap()
    assert not any(data[:8]) and not any(data[-8:])
    channels=[data[ch::8] for ch in range(8)]
    assert len({sha256(ch).digest() for ch in channels})==8
    voice=speech()
    assert channels[2][OFFSET:OFFSET+len(voice)]==voice
    peak=max(map(abs,data))/32768.
    fold=0.
    for fl,fr,fc,sub,bl,br,sl,sr in zip(*channels):
        shared=.707107*fc+.5*sub
        fold=max(fold,abs(fl+shared+.707107*(sl+bl)),abs(fr+shared+.707107*(sr+br)))
    fold/=32768.
    assert peak<.8 and fold<.9
    def db(x):return 20*log10(max(x,1.e-7))
    print('Peak %.2f dBFS, reference fold %.2f dBFS' % (db(peak),db(fold)))
    for t,w,name in [(3.885,1.325,'FC'),(9.5,.14,'FR'),(12,.14,'FC'),(14.1,.14,'FL'),
                     (16.55,.14,'SL'),(18.1,.14,'BL'),(27.9,.14,None)]:
        i,j=round((t-w)*RATE),round((t+w)*RATE)
        levels=[db(sqrt(sum(x*x for x in ch[i:j])/(j-i))/32768) for ch in channels]
        print('%.3fs dBFS' % t, *(f'{n} {l:.2f}' for n,l in zip(NAMES,levels)))
        if name:
            assert levels[NAMES.index(name)]>max(l for n,l in zip(NAMES,levels) if n not in (name,'LFE'))
    # Check actual decoded luma, not just packing tags. Positive dx means the
    # left feature lies to the right of its right-eye counterpart.
    selected=(0,100,288,660,719)
    filt='select='+'+'.join('eq(n\\,'+str(n)+')' for n in selected)+',format=gray'
    frames=decode('-map','0:v','-vf',filt,'-fps_mode','passthrough','-f','rawvideo')
    size=1920*540
    assert len(frames)==size*len(selected)
    first,msg,ship,dawn,last=[frames[i*size:(i+1)*size] for i in range(len(selected))]
    assert max(first)<10 and max(last)<10 and sum(dawn)>sum(msg)*1.25
    for label,p,x,y,w,h,lo,hi in [
        ('console',msg,315,473,335,42,13,15),
        ('sill',msg,51,153,55,193,8,11),
        ('ship',ship,368,117,210,150,-1,2),
        ('planet',msg,176,264,415,130,-7,-4)
    ]:
        def diff(dx):
            return sum(abs(p[j*1920+i]-p[j*1920+960+i-dx]) for j in range(y,y+h,2) for i in range(x,x+w))
        dx=min(range(-18,19),key=diff)
        print(label,'L - R px',dx)
        assert lo<=dx<=hi, (label,dx)
    print('First and last frames black, warm dawn brighter than initial view.')


if __name__ == '__main__':
    if not __debug__:
        raise SystemExit('Run without -O to enable validation.')
    path=Path(sys.argv[1] if len(sys.argv)>1 else 'orbit.mkv').resolve(strict=True)
    reference=Path(sys.argv[2]).resolve(strict=True) if len(sys.argv)>2 else None
    validate(path, reference)
