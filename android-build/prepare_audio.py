"""Prepare hash-checked Media3 audio sources and JNI libraries only."""
from __future__ import annotations

import argparse
import hashlib
import io
import subprocess
from pathlib import Path
from zipfile import ZipFile


HERE = Path(__file__).resolve().parent
GENERATED = HERE / "build" / "ffmpeg"
FFMPEG_SRC = "https://raw.githubusercontent.com/androidx/media/1.4.1/libraries/decoder_ffmpeg/src/main/java/androidx/media3/decoder/ffmpeg/"
FFMPEG_AAR = "media3-ffmpeg-decoder-1.5.0+1.aar"
FFMPEG_URL = "https://repo.maven.apache.org/maven2/org/jellyfin/media3/media3-ffmpeg-decoder/1.5.0+1/"
FFMPEG_ABIS = ("armeabi-v7a", "arm64-v8a", "x86", "x86_64")


def write(path: Path, value: bytes) -> None:
    if path.is_file() and path.read_bytes() == value:
        return
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(value)


def artifact(path: Path, url: str, sha: str, online: bool) -> bytes:
    value = path.read_bytes() if path.is_file() else b""
    if hashlib.sha256(value).hexdigest() != sha:
        if not online:
            raise SystemExit(f"Missing or modified {path.name}. Run python prepare_audio.py --fetch from android-build.")
        print("Downloading", path.name, flush=True)
        value = subprocess.check_output([
            "curl", "--proto", "=https", "--proto-redir", "=https",
            "-fsSL", "--retry", "2", "--connect-timeout", "10", "--max-time", "120", url
        ])
        if hashlib.sha256(value).hexdigest() != sha:
            raise SystemExit("Checksum mismatch: " + path.name)
        write(path, value)
    return value


def check_files(folder: Path, expected: set[Path]) -> None:
    unexpected = {p for p in folder.rglob("*") if p.is_file()} - expected
    if unexpected:
        raise SystemExit("Untracked file in generated inputs: " + str(min(unexpected)))


def prepare_audio(online: bool) -> bytes:
    # Compile only the official audio sources against our locked Media3 1.4.1.
    # Never mix in the AAR's classes.jar, video renderer or Media3 1.5.x.
    lock = (HERE / "audio.sha256list").read_bytes()
    hashes = dict(line.split() for line in lock.decode("ascii").splitlines())
    sources = {"Ffmpeg" + n + ".java" for n in ("AudioDecoder", "AudioRenderer", "Library", "DecoderException")}
    if hashes.keys() != sources | {FFMPEG_AAR}:
        raise SystemExit("Unexpected FFmpeg lock entries")
    for name in sorted(sources):
        src = artifact(HERE / "build" / "cache" / name, FFMPEG_SRC + name, hashes[name], online)
        write(GENERATED / "audio" / name, src)
    check_files(GENERATED / "audio", {GENERATED / "audio" / name for name in sources})
    binary = artifact(HERE / "build" / "cache" / FFMPEG_AAR, FFMPEG_URL + FFMPEG_AAR, hashes[FFMPEG_AAR], online)
    libs = set()
    with ZipFile(io.BytesIO(binary)) as aar:
        for abi in FFMPEG_ABIS:
            so = aar.read(f"jni/{abi}/libffmpegJNI.so")
            if not so.startswith(b"\x7fELF") or b"ff_eac3_decoder" not in so or b"Java_androidx_media3_decoder_ffmpeg_FfmpegAudioDecoder_ffmpegDecode" not in so:
                raise SystemExit("Missing audio JNI for " + abi)
            dest = GENERATED / "lib" / abi / "libffmpegJNI.so"
            write(dest, so)
            libs.add(dest)
    check_files(GENERATED / "lib", libs)
    return lock


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--fetch", action="store_true")
    prepare_audio(parser.parse_args().fetch)
