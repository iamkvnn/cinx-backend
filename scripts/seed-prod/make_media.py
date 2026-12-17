"""Builds the narrated sample videos of the seed (media/*.yaml) into .cache/media/<key>.mp4.

Speech comes from the VieNeu server on the GCP worker (reached with ssh, nothing is published), slides are drawn with
Pillow and joined with ffmpeg. Needs ffmpeg on PATH and SEED_TTS_HOST (user@host) and SEED_SSH_KEY for the worker.

    python scripts/seed-prod/make_media.py [key ...]
"""
import base64
import io
import json
import os
import pathlib
import shutil
import subprocess
import sys
import tempfile
import textwrap
import wave

import yaml
from PIL import Image, ImageDraw, ImageFont

import assets

HERE = pathlib.Path(__file__).parent
SPECS = HERE / "media"
OUT = HERE / ".cache" / "media"
PAUSE_SECONDS = 0.35
SIZE = (1280, 720)

# runs inside the vieneu container: one WAV per sentence, printed as base64 lines
_REMOTE = """
import base64, json, sys, urllib.request
base = "http://127.0.0.1:8000"
voice = VOICE
if not voice:
    voices = json.load(urllib.request.urlopen(base + "/v1/voices"))["data"]
    voice = voices[0]["id"]
for i, text in enumerate(SENTENCES):
    body = json.dumps({"model": "vieneu-v3-turbo", "input": text, "voice": voice, "response_format": "wav"}).encode()
    req = urllib.request.Request(base + "/v1/audio/speech", body, {"Content-Type": "application/json"})
    data = urllib.request.urlopen(req, timeout=300).read()
    print(json.dumps({"i": i, "wav": base64.b64encode(data).decode()}), flush=True)
"""


def speak(sentences: list[str]) -> list[bytes]:
    host, key = os.environ.get("SEED_TTS_HOST"), os.environ.get("SEED_SSH_KEY")
    if not host or not key:
        raise SystemExit("Set SEED_TTS_HOST (user@host of the worker) and SEED_SSH_KEY")
    voice = os.environ.get("SEED_TTS_VOICE", "")
    script = f"SENTENCES = {json.dumps(sentences, ensure_ascii=False)}\nVOICE = {json.dumps(voice)}\n{_REMOTE}"
    run = subprocess.run(["ssh", "-i", key, "-o", "IdentitiesOnly=yes", "-o", "BatchMode=yes", host,
                          "docker exec -i vieneu-service python -"], input=script.encode("utf-8"), capture_output=True)
    if run.returncode != 0:
        raise SystemExit(f"speech failed: {run.stderr.decode('utf-8', 'replace')[:400]}")
    found = {}
    for line in run.stdout.decode("utf-8").splitlines():
        if line.startswith("{"):
            row = json.loads(line)
            found[row["i"]] = base64.b64decode(row["wav"])
    return [found[i] for i in range(len(sentences))]


def read_wav(data: bytes) -> tuple[bytes, tuple]:
    # the server announces an unknown length in the header, so read the sample bytes after the 44-byte header it writes
    try:
        with wave.open(io.BytesIO(data)) as w:
            return w.readframes(w.getnframes()), (w.getnchannels(), w.getsampwidth(), w.getframerate())
    except (wave.Error, EOFError):
        idx = data.find(b"data") + 8
        return data[idx:], (1, 2, 48000)


def join_wavs(parts: list[bytes], path: pathlib.Path) -> float:
    frames, params = [], None
    for data in parts:
        pcm, p = read_wav(data)
        params = params or p
        frames.append(pcm)
        frames.append(b"\x00" * int(params[2] * params[1] * params[0] * PAUSE_SECONDS))
    pcm = b"".join(frames)
    with wave.open(str(path), "wb") as w:
        w.setnchannels(params[0])
        w.setsampwidth(params[1])
        w.setframerate(params[2])
        w.writeframes(pcm)
    return len(pcm) / (params[2] * params[1] * params[0])


def slide_png(title: str, heading: str, bullets: list[str], number: int, total: int) -> bytes:
    img = Image.new("RGB", SIZE, (24, 31, 63))
    px = ImageDraw.Draw(img)
    for y in range(SIZE[1]):
        t = y / SIZE[1]
        px.line([(0, y), (SIZE[0], y)], fill=(int(24 + 30 * t), int(31 + 20 * t), int(63 + 50 * t)))
    small = ImageFont.truetype(assets._font(assets._REGULAR), 28)
    big = ImageFont.truetype(assets._font(assets._BOLD), 62)
    body = ImageFont.truetype(assets._font(assets._REGULAR), 40)
    px.text((80, 50), title, font=small, fill=(170, 180, 230))
    px.text((SIZE[0] - 160, 50), f"{number}/{total}", font=small, fill=(170, 180, 230))
    y = 150
    for part in textwrap.wrap(heading, width=30)[:2]:
        px.text((80, y), part, font=big, fill="white")
        y += 80
    y += 30
    for bullet in bullets:
        for i, part in enumerate(textwrap.wrap(bullet, width=52)):
            px.text((110 if i else 80, y), ("•  " if not i else "") + part, font=body, fill=(225, 230, 250))
            y += 56
        y += 14
    out = io.BytesIO()
    img.save(out, "PNG")
    return out.getvalue()


def ffmpeg(*args: str):
    run = subprocess.run(["ffmpeg", "-y", "-loglevel", "error", *args], capture_output=True)
    if run.returncode != 0:
        raise SystemExit(f"ffmpeg failed: {run.stderr.decode('utf-8', 'replace')[:500]}")


def build(spec: dict) -> pathlib.Path:
    key, slides = spec["key"], spec["slides"]
    sentences = [s for slide in slides for s in slide["narration"]]
    print(f"{key}: speaking {len(sentences)} sentences")
    clips = speak(sentences)
    OUT.mkdir(parents=True, exist_ok=True)
    out = OUT / f"{key}.mp4"
    with tempfile.TemporaryDirectory() as tmp:
        tmp = pathlib.Path(tmp)
        segments, at, total = [], 0, 0.0
        for n, slide in enumerate(slides, 1):
            count = len(slide["narration"])
            wav = tmp / f"{n}.wav"
            seconds = join_wavs(clips[at:at + count], wav)
            at += count
            png = tmp / f"{n}.png"
            png.write_bytes(slide_png(spec["title"], slide["heading"], slide["bullets"], n, len(slides)))
            seg = tmp / f"{n}.mp4"
            ffmpeg("-loop", "1", "-framerate", "25", "-i", str(png), "-i", str(wav), "-c:v", "libx264", "-tune", "stillimage",
                   "-pix_fmt", "yuv420p", "-c:a", "aac", "-b:a", "96k", "-ar", "44100", "-ac", "1", "-shortest", str(seg))
            segments.append(seg)
            total += seconds
        listing = tmp / "list.txt"
        listing.write_text("".join(f"file '{s.as_posix()}'\n" for s in segments), encoding="utf-8")
        ffmpeg("-f", "concat", "-safe", "0", "-i", str(listing), "-c", "copy", str(out))
    print(f"{key}: {out} ({out.stat().st_size // 1024} KB, about {int(total)} s)")
    return out


def main():
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    if not shutil.which("ffmpeg"):
        raise SystemExit("ffmpeg is not on PATH")
    wanted = set(sys.argv[1:])
    for path in sorted(SPECS.glob("*.yaml")):
        spec = yaml.safe_load(path.read_text(encoding="utf-8"))
        if not wanted or spec["key"] in wanted:
            build(spec)


if __name__ == "__main__":
    main()
