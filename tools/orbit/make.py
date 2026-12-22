#!/usr/bin/env python3
"""Rebuild the original 30-second embedded film without any input media."""
from pathlib import Path
from tempfile import TemporaryDirectory
from subprocess import Popen, run
from shutil import copyfile, copyfileobj
import os
import sys
import hashlib

HERE = Path(__file__).resolve().parent


def build():
    out = Path('orbit.mkv')
    if out.exists() or out.is_symlink():
        raise SystemExit('orbit.mkv already exists. Please use an empty working directory.')
    with TemporaryDirectory(prefix='orbit-', dir='.') as scratch:
        tmp = Path(scratch).resolve()
        run([os.environ.get('CXX', 'c++'), '-std=c++17', '-O3', str(HERE/'orbit.cpp'),
             '-o', str(tmp/'eyes')], check=True, cwd=tmp)
        for name in ('orbit71.py','intercom.py'):
            copyfile(HERE/name,tmp/name)
        run([sys.executable, '-B', 'orbit71.py'], check=True, cwd=tmp)
        # Planar coordinates in the source use the order left then right.
        # Matroska PCM stores the count. Pass the layout explicitly when decoding.
        cmd = ['ffmpeg', '-hide_banner', '-nostdin', '-loglevel', 'error', '-xerror',
               '-f', 'rawvideo', '-pix_fmt', 'rgb24', '-s', '1920x540', '-r', '24', '-i', 'pipe:0',
               '-f', 's16le', '-ar', '48000', '-ch_layout', '7.1', '-i', 'orbit71.pcm',
               '-map', '0:v:0', '-map', '1:a:0', '-map_metadata', '-1',
               '-vf', 'scale=in_range=pc:out_range=tv:out_color_matrix=bt709,format=yuv420p,setsar=1',
               '-color_primaries', 'bt709', '-color_trc', 'bt709', '-colorspace', 'bt709',
               '-c:v', 'libx264', '-preset', 'medium', '-crf', '16', '-threads:v', '4',
               '-g', '48', '-sc_threshold', '0', '-c:a', 'pcm_s16le',
               '-metadata:s:v:0', 'stereo_mode=left_right',
               '-metadata:s:a:0', 'language=zho', '-metadata:s:a:0', 'title=近轨一号 · 7.1',
               '-metadata', 'title=光环之外·近轨', '-fflags', '+bitexact', '-flags:a', '+bitexact',
               '-flags:v', '+bitexact', '-n', 'orbit.mkv']
        with Popen([str(tmp/'eyes')], stdout=-1, cwd=tmp) as frames:
            run(cmd, stdin=frames.stdout, cwd=tmp, check=True)
            if frames.wait() != 0:
                raise SystemExit('Stereo rendering failed.')
        clip = tmp/'orbit.mkv'
        run([sys.executable, '-B', str(HERE/'verify.py'), str(clip), str(tmp/'orbit71.pcm')], check=True, cwd=tmp)
        with clip.open('rb') as src, out.open('xb') as dst:
            copyfileobj(src, dst)
    print(out, out.stat().st_size, hashlib.sha256(out.read_bytes()).hexdigest())


if __name__ == '__main__':
    build()
