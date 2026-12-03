"""Android Auto Desktop Head Unit (DHU) subprocess driver."""

from __future__ import annotations

import subprocess
import threading
import time
from pathlib import Path

from e2e.drivers.adb_driver import AdbDriver


class DhuDriver:
    """Controls `desktop-head-unit` via stdin commands and captures DHU PNG screenshots."""

    def __init__(
        self,
        adb: AdbDriver,
        config_path: Path,
        log_path: Path | None = None,
        port: int = 5277,
    ) -> None:
        self.adb = adb
        self.dhu_path = adb.dhu_path
        self.config_path = config_path
        self.log_path = log_path
        self.port = port
        self._proc: subprocess.Popen[str] | None = None
        self._lines: list[str] = []
        self._lock = threading.Lock()
        self._reader_thread: threading.Thread | None = None

        if not self.dhu_path.exists():
            raise FileNotFoundError(f"desktop-head-unit not found at {self.dhu_path}")
        if not self.config_path.exists():
            raise FileNotFoundError(f"DHU config not found at {self.config_path}")

    def start(self, ready_timeout: float = 20.0) -> None:
        """Forward TCP port 5277 and launch DHU with interactive stdin."""
        self.adb.forward(self.port, self.port)

        self._proc = subprocess.Popen(
            [str(self.dhu_path), "-c", str(self.config_path)],
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
            bufsize=1,
        )
        self._reader_thread = threading.Thread(target=self._read_stdout, daemon=True)
        self._reader_thread.start()

        # Wait until DHU completes TLS handshake and starts projection
        deadline = time.monotonic() + ready_timeout
        while time.monotonic() < deadline:
            if self._proc.poll() is not None:
                logs = self.recent_logs()
                raise RuntimeError(
                    f"DHU exited prematurely with code {self._proc.returncode}.\n"
                    f"Ensure Android Auto Head Unit Server is running on the emulator.\n"
                    f"DHU output:\n{logs}"
                )
            logs_lower = self.recent_logs().lower()
            if (
                "verify returned: ok" in logs_lower
                or "ssl negotiation finished" in logs_lower
                or "video focus" in logs_lower
            ):
                # Request video focus and clear driving restrictions so projection renders immediately
                time.sleep(1.5)
                self.send("restrict none")
                self.send("focus video")
                time.sleep(2.5)
                return
            time.sleep(0.4)

        # Even if DHU emits minimal stdout, verify process is still alive
        if self._proc.poll() is not None:
            raise RuntimeError(f"DHU failed to start:\n{self.recent_logs()}")
        time.sleep(2.0)

    def _read_stdout(self) -> None:
        assert self._proc is not None and self._proc.stdout is not None
        log_file = None
        if self.log_path:
            self.log_path.parent.mkdir(parents=True, exist_ok=True)
            log_file = self.log_path.open("w", encoding="utf-8")
        try:
            for line in self._proc.stdout:
                with self._lock:
                    self._lines.append(line.rstrip("\n"))
                if log_file:
                    log_file.write(line)
                    log_file.flush()
        finally:
            if log_file:
                log_file.close()

    def recent_logs(self, max_lines: int = 40) -> str:
        with self._lock:
            return "\n".join(self._lines[-max_lines:])

    def send(self, command: str) -> None:
        if self._proc is None or self._proc.stdin is None or self._proc.poll() is not None:
            raise RuntimeError(f"DHU process is not running.\nLogs:\n{self.recent_logs()}")
        self._proc.stdin.write(f"{command}\n")
        self._proc.stdin.flush()

    def tap(self, x: int, y: int) -> None:
        self.send(f"tap {int(x)} {int(y)}")

    def swipe(self, x1: int, y1: int, x2: int, y2: int) -> None:
        # DHU 2.0 stdin exposes `tap` and `dpad` (no native `drag` command).
        # Use rotary/dpad scroll in the swipe direction as a deterministic DHU scroll input.
        if y2 < y1:
            self.send("dpad down")
        elif y2 > y1:
            self.send("dpad up")
        elif x2 < x1:
            self.send("dpad right")
        else:
            self.send("dpad left")

    def keycode(self, code: str) -> None:
        self.send(f"keycode {code}")

    def set_night_mode(self, enabled: bool) -> None:
        self.send("night" if enabled else "day")

    def screenshot(self, output_path: Path, timeout: float = 15.0) -> Path:
        output_path.parent.mkdir(parents=True, exist_ok=True)
        if output_path.exists():
            output_path.unlink()

        deadline = time.monotonic() + timeout
        last_request = 0.0
        last_size = -1
        stable_ticks = 0
        while time.monotonic() < deadline:
            now = time.monotonic()
            if not output_path.exists() and (now - last_request) >= 2.0:
                if last_request > 0.0:
                    self.send("focus video")
                    time.sleep(0.3)
                self.send(f"screenshot {output_path}")
                last_request = now
            if output_path.exists():
                size = output_path.stat().st_size
                if size > 1000 and size == last_size:
                    stable_ticks += 1
                    if stable_ticks >= 2:
                        return output_path
                else:
                    stable_ticks = 0
                    last_size = size
            time.sleep(0.25)

        raise TimeoutError(
            f"DHU screenshot was not written to {output_path} within {timeout}s.\n"
            f"DHU logs:\n{self.recent_logs()}"
        )

    def close(self) -> None:
        if self._proc is not None:
            try:
                if self._proc.poll() is None and self._proc.stdin:
                    self._proc.stdin.write("exit\n")
                    self._proc.stdin.flush()
                    self._proc.wait(timeout=5.0)
            except Exception:
                try:
                    self._proc.terminate()
                    self._proc.wait(timeout=3.0)
                except Exception:
                    self._proc.kill()
            finally:
                self._proc = None
        self.adb.forward_remove(self.port)
