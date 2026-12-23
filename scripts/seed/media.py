"""Media for the seed: CC0 downloads from Wikimedia Commons plus generated PDFs, SVG avatars and VTT subtitles.

Files land in `.cache/` under the object key they get in MinIO, so the database can refer to them before they exist.
"""
from __future__ import annotations

import colorsys
import json
import pathlib
import shutil
import subprocess
import time
import urllib.error
import urllib.parse
import urllib.request

HERE = pathlib.Path(__file__).resolve().parent
CACHE = HERE / ".cache"
MANIFEST = json.loads((HERE / "media_manifest.json").read_text())
ALLOWED_LICENSES = {"CC0", "Public domain"}
USER_AGENT = "cinx-seed/1.0 (local development seed data)"
PREFIX = "seed"


class Ref:
    """A file in the bucket: its key, public URL, and size once it exists on disk."""

    def __init__(self, plan, key, file_name, mime, duration=None):
        self.plan, self.key, self.file_name, self.mime, self.duration = plan, key, file_name, mime, duration

    @property
    def url(self):
        return f"{self.plan.public_base}/{self.key}"

    def size(self):
        path = CACHE / self.key
        return path.stat().st_size if path.exists() else 0


class MediaPlan:
    def __init__(self, public_base: str):
        self.public_base = public_base.rstrip("/")
        self.generated: dict[str, tuple[str, str]] = {}

    def video(self, index: int) -> Ref:
        items = MANIFEST["videos"]
        i = index % len(items)
        return Ref(self, f"{PREFIX}/video/{i:02d}.mp4", f"bai-giang-{i + 1:02d}.mp4", "video/mp4", items[i]["duration"])

    def image(self, index: int, tag: str | None = None) -> Ref:
        items = MANIFEST["images"]
        pool = [i for i, item in enumerate(items) if tag in item["tags"]] if tag else []
        i = pool[index % len(pool)] if pool else index % len(items)
        return Ref(self, f"{PREFIX}/image/{i:02d}.jpg", f"anh-{i + 1:02d}.jpg", "image/jpeg")

    def pdf(self, name: str, text: str) -> Ref:
        return self._generated(f"{PREFIX}/doc/{name}.pdf", "pdf", text, "application/pdf")

    def svg(self, name: str, text: str) -> Ref:
        return self._generated(f"{PREFIX}/avatar/{name}.svg", "svg", text, "image/svg+xml")

    def vtt(self, name: str, text: str) -> Ref:
        return self._generated(f"{PREFIX}/subtitle/{name}.vtt", "vtt", text, "text/vtt")

    def binary(self, path: str, mime: str, make, duration=None) -> Ref:
        """A file whose bytes `make()` returns when the files step writes it."""
        key = f"{PREFIX}/{path}"
        self.generated[key] = ("bytes", make)
        return Ref(self, key, key.rsplit("/", 1)[1], mime, duration)

    def _generated(self, key, kind, text, mime):
        self.generated[key] = (kind, text)
        return Ref(self, key, key.rsplit("/", 1)[1], mime)


def avatar_svg(initials: str, hue: int) -> str:
    # absolute coordinates and a hex fill: iOS's SVG decoder ignores % positions, dominant-baseline and hsl()
    r, g, b = colorsys.hls_to_rgb(hue / 360, 0.45, 0.55)
    fill = f"#{round(r * 255):02x}{round(g * 255):02x}{round(b * 255):02x}"
    return (f'<svg xmlns="http://www.w3.org/2000/svg" width="256" height="256" viewBox="0 0 256 256">'
            f'<rect width="256" height="256" rx="128" fill="{fill}"/>'
            f'<text x="128" y="165" text-anchor="middle" font-family="Helvetica,Arial,sans-serif" '
            f'font-size="104" font-weight="600" fill="#ffffff">{initials}</text></svg>')


def _open(url: str, timeout: int):
    """Commons answers 429 to bursts; wait as long as it asks (or back off) and try again."""
    for attempt in range(6):
        try:
            return urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": USER_AGENT}), timeout=timeout)
        except urllib.error.HTTPError as e:
            if e.code not in (429, 503) or attempt == 5:
                raise
            time.sleep(int(e.headers.get("Retry-After") or 0) or 5 * 2 ** attempt)


def _commons_file(title: str, width: int | None) -> tuple[str, str]:
    params = {"action": "query", "format": "json", "titles": title, "prop": "imageinfo",
              "iiprop": "url|extmetadata", "iiextmetadatafilter": "LicenseShortName"}
    if width:
        params["iiurlwidth"] = str(width)
    url = "https://commons.wikimedia.org/w/api.php?" + urllib.parse.urlencode(params)
    with _open(url, 30) as resp:
        page = next(iter(json.load(resp)["query"]["pages"].values()))
    if "imageinfo" not in page:
        raise RuntimeError(f"{title}: not found on Commons")
    info = page["imageinfo"][0]
    license_name = info.get("extmetadata", {}).get("LicenseShortName", {}).get("value", "")
    return (info.get("thumburl") if width else None) or info["url"], license_name


def _download(url: str, target: pathlib.Path):
    target.parent.mkdir(parents=True, exist_ok=True)
    tmp = target.with_suffix(target.suffix + ".part")
    with _open(url, 300) as resp, open(tmp, "wb") as out:
        shutil.copyfileobj(resp, out)
    tmp.rename(target)


def fetch_sources(log=print):
    """Downloads every manifest file once; a file whose licence is no longer CC0 or public domain stops the run."""
    for kind, folder, ext, width in (("videos", "video", "webm", None), ("images", "image", "jpg", 1280)):
        for i, item in enumerate(MANIFEST[kind]):
            target = CACHE / PREFIX / folder / f"{i:02d}.{ext}"
            if target.exists():
                continue
            url, license_name = _commons_file(item["title"], width)
            if license_name not in ALLOWED_LICENSES:
                raise SystemExit(f"{item['title']} is licensed '{license_name}', not CC0 or public domain; replace it in media_manifest.json")
            log(f"  downloading {item['title']}")
            _download(url, target)
            time.sleep(1)  # stay under Commons' burst limit
    _transcode_videos(log)


def _transcode_videos(log=print):
    """Commons serves WebM, which iOS cannot play; each video also gets an H.264/AAC MP4, and the database points at it."""
    for source in sorted((CACHE / PREFIX / "video").glob("*.webm")):
        target = source.with_suffix(".mp4")
        if target.exists():
            continue
        if shutil.which("ffmpeg") is None:
            raise SystemExit("ffmpeg is needed to turn the WebM seed videos into MP4 (brew install ffmpeg)")
        log(f"  transcoding {source.name} to MP4")
        tmp = target.with_suffix(".part.mp4")
        subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", str(source), "-c:v", "libx264", "-profile:v", "main",
                        "-pix_fmt", "yuv420p", "-preset", "veryfast", "-crf", "23", "-c:a", "aac", "-b:a", "128k",
                        "-movflags", "+faststart", str(tmp)], check=True)
        tmp.rename(target)


def write_generated(plan: MediaPlan, log=print):
    """Writes the PDFs, avatars and subtitles the generator asked for. An empty file is a failed run: it is redone."""
    from assets import article_pdf

    for key, (kind, text) in plan.generated.items():
        target = CACHE / key
        if target.exists() and target.stat().st_size:
            continue
        target.parent.mkdir(parents=True, exist_ok=True)
        if kind == "bytes":
            target.write_bytes(text())
        elif kind == "pdf":
            title, _, body = text.partition("\n")
            target.write_bytes(article_pdf(title, body))
        else:
            target.write_text(text, encoding="utf-8")


def sync_s3(target: str, endpoint: str | None, log=print):
    """Uploads `.cache/seed` to an S3 bucket with the aws CLI and the credentials it is already configured with."""
    if shutil.which("aws") is None:
        raise SystemExit(f"aws CLI not found: upload the folder {CACHE / PREFIX} to {target.rstrip('/')}/{PREFIX}/ yourself")
    command = ["aws", "s3", "sync", str(CACHE / PREFIX), f"{target.rstrip('/')}/{PREFIX}", "--acl", "public-read"]
    subprocess.run(command + (["--endpoint-url", endpoint] if endpoint else []), check=True)
    log(f"  synced to {target.rstrip('/')}/{PREFIX}/")


def upload(container: str, bucket: str, log=print):
    """Copies `.cache/seed` into the MinIO container and mirrors it with mc; the root credentials stay in the container."""
    tmp = "/tmp/cinx-seed-upload"
    _docker(["exec", container, "rm", "-rf", tmp])
    _docker(["cp", str(CACHE / PREFIX), f"{container}:{tmp}"])
    script = (f'mc alias set seedlocal http://localhost:9000 "$MINIO_ROOT_USER" "$MINIO_ROOT_PASSWORD" >/dev/null '
              f'&& mc mb --ignore-existing seedlocal/{bucket} >/dev/null '
              f'&& mc anonymous set download seedlocal/{bucket} >/dev/null '
              f'&& mc mirror --overwrite --quiet {tmp} seedlocal/{bucket}/{PREFIX} >/dev/null '
              f'&& rm -rf {tmp}')
    _docker(["exec", container, "sh", "-c", script])
    log(f"  uploaded to {bucket}/{PREFIX}/")


def remove(container: str, bucket: str):
    script = (f'mc alias set seedlocal http://localhost:9000 "$MINIO_ROOT_USER" "$MINIO_ROOT_PASSWORD" >/dev/null '
              f'&& (mc rm --recursive --force seedlocal/{bucket}/{PREFIX} >/dev/null 2>&1 || true)')
    _docker(["exec", container, "sh", "-c", script])


def _docker(args):
    out = subprocess.run(["docker", *args], capture_output=True, text=True)
    if out.returncode != 0:
        raise SystemExit(f"docker {args[0]} failed: {out.stderr.strip()[:500]}")
    return out.stdout
