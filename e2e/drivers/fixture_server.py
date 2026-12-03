"""Local HTTP fixture server for deterministic Browser and Media/IPTV E2E tests."""

from __future__ import annotations

import shutil
import subprocess
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path


PAGE1_HTML = """<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <title>Keel E2E Page 1</title>
  <style>
    html, body {
      margin: 0; padding: 0; width: 100%; height: 100%;
      background: #0066FF; color: #FFFFFF; font-family: sans-serif;
    }
    a#next-page {
      display: flex; align-items: center; justify-content: center;
      width: 100vw; height: 100vh;
      color: #FFFFFF; font-size: 42px; font-weight: 700; text-decoration: none;
    }
  </style>
</head>
<body>
  <a id="next-page" href="/browser/page2.html">KEEL E2E PAGE 1 — TAP FOR PAGE 2</a>
</body>
</html>
"""

PAGE2_HTML = """<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <title>Keel E2E Page 2</title>
  <style>
    html, body {
      margin: 0; padding: 0; width: 100%; height: 100%;
      background: #FF9900; color: #111111; font-family: sans-serif;
      display: flex; align-items: center; justify-content: center;
      font-size: 42px; font-weight: 700;
    }
  </style>
</head>
<body>
  KEEL E2E PAGE 2 — ORANGE TARGET
</body>
</html>
"""


def generate_test_mp4(output_path: Path) -> Path:
    """Generate a deterministic 5-second solid cyan (#00E5FF) H.264 MP4 with 440Hz AAC tone."""
    ffmpeg = shutil.which("ffmpeg") or "/opt/homebrew/bin/ffmpeg"
    if not Path(ffmpeg).exists():
        raise FileNotFoundError("ffmpeg not found; required to generate test.mp4 fixture.")

    output_path.parent.mkdir(parents=True, exist_ok=True)
    if output_path.exists() and output_path.stat().st_size > 1000:
        return output_path

    cmd = [
        ffmpeg,
        "-y",
        "-f",
        "lavfi",
        "-i",
        "color=c=0x00E5FF:s=640x360:d=15:r=30",
        "-f",
        "lavfi",
        "-i",
        "sine=frequency=440:duration=15",
        "-c:v",
        "libx264",
        "-preset",
        "ultrafast",
        "-pix_fmt",
        "yuv420p",
        "-c:a",
        "aac",
        "-b:a",
        "64k",
        "-movflags",
        "+faststart",
        str(output_path),
    ]
    subprocess.run(cmd, capture_output=True, text=True, check=True, timeout=30.0)
    return output_path


class FixtureServer:
    """Background ThreadingHTTPServer serving HTML, M3U, and Range-capable MP4 fixtures."""

    def __init__(self, work_dir: Path, port: int = 18080) -> None:
        self.work_dir = work_dir
        self.port = port
        self.mp4_path = generate_test_mp4(work_dir / "test.mp4")
        self._server: ThreadingHTTPServer | None = None
        self._thread: threading.Thread | None = None

    @property
    def base_url(self) -> str:
        return f"http://127.0.0.1:{self.port}"

    def start(self) -> None:
        mp4_bytes = self.mp4_path.read_bytes()
        m3u_content = (
            "#EXTM3U\n"
            '#EXTINF:-1 tvg-id="keel-e2e-1" group-title="E2E",Keel E2E Cyan Stream\n'
            f"{self.base_url}/media/test.mp4\n"
        ).encode("utf-8")

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, format: str, *args: object) -> None:  # noqa: A002
                return

            def do_GET(self) -> None:  # noqa: N802
                path = self.path.split("?", 1)[0]
                if path == "/browser/page1.html":
                    self._send_bytes(PAGE1_HTML.encode("utf-8"), "text/html; charset=utf-8")
                elif path == "/browser/page2.html":
                    self._send_bytes(PAGE2_HTML.encode("utf-8"), "text/html; charset=utf-8")
                elif path == "/media/playlist.m3u":
                    self._send_bytes(m3u_content, "audio/x-mpegurl; charset=utf-8")
                elif path == "/media/test.mp4":
                    self._send_range_bytes(mp4_bytes, "video/mp4")
                else:
                    self.send_response(404)
                    self.end_headers()

            def _send_bytes(self, data: bytes, content_type: str) -> None:
                self.send_response(200)
                self.send_header("Content-Type", content_type)
                self.send_header("Content-Length", str(len(data)))
                self.send_header("Cache-Control", "no-store")
                self.end_headers()
                self.wfile.write(data)

            def _send_range_bytes(self, data: bytes, content_type: str) -> None:
                total = len(data)
                range_hdr = self.headers.get("Range")
                if range_hdr and range_hdr.startswith("bytes="):
                    spec = range_hdr.split("=", 1)[1].split(",", 1)[0]
                    start_s, end_s = spec.split("-", 1)
                    start = int(start_s) if start_s else 0
                    end = int(end_s) if end_s else total - 1
                    end = min(end, total - 1)
                    chunk = data[start : end + 1]
                    self.send_response(206)
                    self.send_header("Content-Type", content_type)
                    self.send_header("Accept-Ranges", "bytes")
                    self.send_header("Content-Range", f"bytes {start}-{end}/{total}")
                    self.send_header("Content-Length", str(len(chunk)))
                    self.end_headers()
                    self.wfile.write(chunk)
                else:
                    self.send_response(200)
                    self.send_header("Content-Type", content_type)
                    self.send_header("Accept-Ranges", "bytes")
                    self.send_header("Content-Length", str(total))
                    self.end_headers()
                    self.wfile.write(data)

        self._server = ThreadingHTTPServer(("127.0.0.1", self.port), Handler)
        self._thread = threading.Thread(target=self._server.serve_forever, daemon=True)
        self._thread.start()

    def stop(self) -> None:
        if self._server is not None:
            self._server.shutdown()
            self._server.server_close()
            self._server = None
