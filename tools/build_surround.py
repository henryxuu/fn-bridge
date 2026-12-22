"""Build the arm64 bridge against the exact FFmpeg ABI bundled by Jellyfin."""
from pathlib import Path
import hashlib
import platform
import subprocess
import sys
import tarfile
import tempfile
import urllib.request
import zipfile

FFMPEG_URL = "https://codeload.github.com/FFmpeg/FFmpeg/tar.gz/b67a6631a27e63e1040ef8b484b20b657798b227"
FFMPEG_SHA = "7e00231af83f3b8126b59266ad4fc339528e544810f032bb4072e16bd28999c3"
JNI_SHA = "ec20c3b09a65164c61873f6c37b1bdb17df4a95d9cc63704b17ddb4af67e4a3b"


def checked(data, sha256):
    if hashlib.sha256(data).hexdigest() != sha256:
        raise RuntimeError("Unexpected FFmpeg revision. Check LICENSING.md before changing the ABI.")
    return data


def fetch(archive):
    # Invoked separately by Gradle only when online and no local archive exists.
    with urllib.request.urlopen(FFMPEG_URL, timeout=90) as response:
        data = checked(response.read(32 * 1024 * 1024), FFMPEG_SHA)
    archive.parent.mkdir(exist_ok=True, parents=True)
    with archive.open("xb") as dest:
        dest.write(data)


def build(ndk, archive, aar, source, output):
    properties = (ndk / "source.properties").read_text()
    if "Pkg.Revision = 27.2.12479018" not in properties.splitlines():
        raise RuntimeError(f"Expected Android NDK r27c (27.2.12479018) at {ndk}. See docs/BUILD.md.")
    host = {"Darwin": "darwin-x86_64", "Linux": "linux-x86_64", "Windows": "windows-x86_64"}[platform.system()]
    bindir = ndk / "toolchains/llvm/prebuilt" / host / "bin"
    compiler = ([bindir / "clang.exe", "--target=aarch64-linux-android35"] if host == "windows-x86_64"
                else [bindir / "aarch64-linux-android35-clang"])
    output.parent.mkdir(exist_ok=True, parents=True)
    with tempfile.TemporaryDirectory() as work:
        tmp = Path(work)
        checked(archive.read_bytes(), FFMPEG_SHA)
        with tarfile.open(archive, "r:gz") as ffmpeg:
            for item in ffmpeg:
                path = Path(item.name)
                if (item.isfile() and len(path.parts) == 3 and path.parts[1] in ("libavcodec", "libavutil")
                        and path.suffix == ".h"):
                    header = tmp / path.parts[1] / path.name
                    header.parent.mkdir(exist_ok=True)
                    header.write_bytes(ffmpeg.extractfile(item).read())
        (tmp / "libavutil/avconfig.h").write_text("#define AV_HAVE_BIGENDIAN 0\n#define AV_HAVE_FAST_UNALIGNED 1\n")
        lib = tmp / "libffmpegJNI.so"
        with zipfile.ZipFile(aar) as artifact:
            lib.write_bytes(checked(artifact.read("jni/arm64-v8a/libffmpegJNI.so"), JNI_SHA))
        subprocess.run([*compiler, "-std=c11", "-fPIC", "-fvisibility=hidden", "-shared", "-O2",
                        "-Wall", "-Wextra", "-Werror", "-Wl,-z,defs,-z,max-page-size=16384,-soname,libguarded_dts.so",
                        "-I", tmp, source, lib, "-lm", "-o", output], check=True)


if __name__ == "__main__":
    if sys.argv[1] == "--fetch":
        fetch(Path(sys.argv[2]))
    else:
        build(*map(Path, sys.argv[1:]))
