"""ADB, UIAutomator, and debug E2eControlReceiver driver for Keel Auto E2E tests."""

from __future__ import annotations

import json
import os
import re
import subprocess
import time
import uuid
import xml.etree.ElementTree as ET
from pathlib import Path
from typing import Any, Callable


BOUNDS_RE = re.compile(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]")
KEEL_PACKAGE = "com.keel.auto"
ACCESSIBILITY_SERVICE = "com.keel.auto/com.keel.auto.core.input.MirrorAccessibilityService"
E2E_RECEIVER = "com.keel.auto/.e2e.E2eControlReceiver"
E2E_ACTION = "com.keel.auto.e2e.ACTION"
GEARHEAD_PACKAGE = "com.google.android.projection.gearhead"


def discover_android_sdk(repo_root: Path) -> Path:
    """Resolve Android SDK path from local.properties, env vars, or macOS/Linux defaults."""
    local_props = repo_root / "local.properties"
    if local_props.exists():
        for line in local_props.read_text(encoding="utf-8").splitlines():
            line = line.strip()
            if line.startswith("sdk.dir="):
                raw = line.split("=", 1)[1].strip().replace("\\:", ":").replace("\\\\", "\\")
                candidate = Path(raw).expanduser()
                if candidate.is_dir():
                    return candidate

    for env_key in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        val = os.environ.get(env_key)
        if val:
            candidate = Path(val).expanduser()
            if candidate.is_dir():
                return candidate

    for default in (
        Path.home() / "Library" / "Android" / "sdk",
        Path.home() / "Android" / "Sdk",
    ):
        if default.is_dir():
            return default

    raise RuntimeError(
        "Android SDK not found. Set ANDROID_HOME or sdk.dir in local.properties."
    )


class AdbDriver:
    """Thin, zero-dependency ADB wrapper with UIAutomator and E2eControlReceiver RPC."""

    def __init__(self, sdk_dir: Path, serial: str | None = None) -> None:
        self.sdk_dir = sdk_dir
        self.adb_path = sdk_dir / "platform-tools" / "adb"
        self.emulator_path = sdk_dir / "emulator" / "emulator"
        self.dhu_path = sdk_dir / "extras" / "google" / "auto" / "desktop-head-unit"
        self.serial = serial

        if not self.adb_path.exists():
            raise RuntimeError(f"adb binary not found at {self.adb_path}")

    def _base_cmd(self) -> list[str]:
        cmd = [str(self.adb_path)]
        if self.serial:
            cmd.extend(["-s", self.serial])
        return cmd

    def run(
        self,
        args: list[str],
        timeout: float = 30.0,
        check: bool = True,
    ) -> subprocess.CompletedProcess[str]:
        cmd = self._base_cmd() + args
        proc = subprocess.run(
            cmd,
            capture_output=True,
            text=True,
            timeout=timeout,
            check=False,
        )
        if check and proc.returncode != 0:
            raise RuntimeError(
                f"ADB command failed ({proc.returncode}): {' '.join(cmd)}\n"
                f"stdout: {proc.stdout.strip()}\nstderr: {proc.stderr.strip()}"
            )
        return proc

    def shell(
        self,
        command: str,
        timeout: float = 30.0,
        check: bool = True,
    ) -> str:
        proc = self.run(["shell", command], timeout=timeout, check=check)
        return proc.stdout.strip()

    def list_devices(self) -> list[tuple[str, str]]:
        proc = subprocess.run(
            [str(self.adb_path), "devices"],
            capture_output=True,
            text=True,
            timeout=15.0,
            check=True,
        )
        devices: list[tuple[str, str]] = []
        for line in proc.stdout.splitlines()[1:]:
            line = line.strip()
            if not line:
                continue
            parts = line.split()
            if len(parts) >= 2:
                devices.append((parts[0], parts[1]))
        return devices

    def ensure_device(self) -> str:
        if self.serial:
            return self.serial
        online = [s for s, state in self.list_devices() if state == "device"]
        if not online:
            raise RuntimeError("No online ADB device/emulator found.")
        emulators = [s for s in online if s.startswith("emulator-")]
        self.serial = emulators[0] if emulators else online[0]
        return self.serial

    def wait_for_boot(self, timeout: float = 120.0) -> None:
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            online = [s for s, state in self.list_devices() if state == "device"]
            if online:
                if not self.serial:
                    self.serial = online[0]
                res = self.shell("getprop sys.boot_completed", check=False)
                if res.strip() == "1":
                    return
            time.sleep(2.0)
        raise TimeoutError(f"Emulator did not finish booting within {timeout}s.")

    def is_package_installed(self, package: str) -> bool:
        out = self.shell(f"pm path {package}", check=False)
        return "package:" in out

    def install_apk(self, apk_path: Path) -> None:
        if not apk_path.exists():
            raise FileNotFoundError(f"APK not found: {apk_path}")
        self.run(
            ["install", "-r", "-i", "com.android.vending", str(apk_path)],
            timeout=120.0,
            check=True,
        )

    def grant_e2e_permissions(self, package: str = KEEL_PACKAGE) -> None:
        """Grant Restricted Settings, Overlay, Notifications, and enable AccessibilityService."""
        self.shell(f"appops set {package} ACCESS_RESTRICTED_SETTINGS allow", check=False)
        self.shell(f"appops set {package} SYSTEM_ALERT_WINDOW allow", check=False)
        self.shell(f"pm grant {package} android.permission.POST_NOTIFICATIONS", check=False)

        for _ in range(3):
            existing = self.shell("settings get secure enabled_accessibility_services", check=False)
            services = [
                s.strip()
                for s in existing.split(":")
                if s.strip() and s.strip().lower() != "null"
            ]
            if ACCESSIBILITY_SERVICE not in services:
                services.append(ACCESSIBILITY_SERVICE)
            joined = ":".join(services)
            self.shell(f"settings put secure enabled_accessibility_services {joined}")
            self.shell("settings put secure accessibility_enabled 1")
            time.sleep(0.8)
            verify = self.shell("settings get secure enabled_accessibility_services", check=False)
            if ACCESSIBILITY_SERVICE in verify:
                return

    def launch_activity(self, component: str, clear_top: bool = False) -> None:
        flags = "-W -S" if clear_top else "-W"
        self.shell(f"am start {flags} -n {component}")

    def force_stop(self, package: str = KEEL_PACKAGE) -> None:
        self.shell(f"am force-stop {package}", check=False)

    def clear_logcat(self) -> None:
        self.run(["logcat", "-c"], check=False)

    def e2e_cmd(
        self,
        cmd: str,
        extras: dict[str, str] | None = None,
        timeout: float = 10.0,
    ) -> dict[str, Any]:
        """Invoke E2eControlReceiver and wait for its correlated JSON response in logcat."""
        req_id = uuid.uuid4().hex[:12]
        args = [
            "shell",
            "am",
            "broadcast",
            "-n",
            E2E_RECEIVER,
            "-a",
            E2E_ACTION,
            "--es",
            "cmd",
            cmd,
            "--es",
            "req_id",
            req_id,
        ]
        for key, val in (extras or {}).items():
            args.extend(["--es", key, str(val)])

        self.run(args, timeout=15.0, check=True)

        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            proc = self.run(["logcat", "-d", "-v", "raw", "-s", "KeelE2e:I"], check=False)
            for line in reversed(proc.stdout.splitlines()):
                line = line.strip()
                if not line.startswith("{"):
                    continue
                try:
                    payload = json.loads(line)
                except json.JSONDecodeError:
                    continue
                if payload.get("reqId") == req_id and "cmd" in payload:
                    return payload
            time.sleep(0.25)

        raise TimeoutError(f"Timed out waiting for E2eControlReceiver response to {cmd} (reqId={req_id})")

    def get_status(self) -> dict[str, Any]:
        resp = self.e2e_cmd("STATUS")
        if not resp.get("ok"):
            raise RuntimeError(f"E2e STATUS failed: {resp}")
        return resp["state"]

    def wait_for_state(
        self,
        predicate: Callable[[dict[str, Any]], bool],
        timeout: float = 15.0,
        interval: float = 0.5,
        description: str = "state condition",
    ) -> dict[str, Any]:
        last_state: dict[str, Any] = {}
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            last_state = self.get_status()
            if predicate(last_state):
                return last_state
            time.sleep(interval)
        raise AssertionError(
            f"Timed out after {timeout}s waiting for {description}.\n"
            f"Last state: {json.dumps(last_state, indent=2)}"
        )

    def read_touch_events(self) -> list[dict[str, Any]]:
        proc = self.run(["logcat", "-d", "-v", "raw", "-s", "KeelE2eTouch:I"], check=False)
        events: list[dict[str, Any]] = []
        for line in proc.stdout.splitlines():
            line = line.strip()
            if not line.startswith("{"):
                continue
            try:
                events.append(json.loads(line))
            except json.JSONDecodeError:
                continue
        return events

    def dump_ui_xml(self) -> ET.Element:
        remote = "/sdcard/keel_e2e_ui.xml"
        self.shell(f"uiautomator dump {remote}", timeout=15.0, check=False)
        xml_text = self.shell(f"cat {remote}", timeout=10.0, check=True)
        return ET.fromstring(xml_text)

    def find_ui_node(
        self,
        *,
        text: str | None = None,
        text_contains: str | None = None,
        content_desc: str | None = None,
        resource_id: str | None = None,
    ) -> tuple[int, int, dict[str, str]] | None:
        root = self.dump_ui_xml()
        for node in root.iter("node"):
            attrib = node.attrib
            node_text = attrib.get("text", "")
            node_desc = attrib.get("content-desc", "")
            node_res = attrib.get("resource-id", "")

            if text is not None and node_text.lower() != text.lower():
                continue
            if text_contains is not None and text_contains.lower() not in node_text.lower():
                continue
            if content_desc is not None and content_desc.lower() not in node_desc.lower():
                continue
            if resource_id is not None and resource_id not in node_res:
                continue

            match = BOUNDS_RE.match(attrib.get("bounds", ""))
            if not match:
                continue
            x1, y1, x2, y2 = map(int, match.groups())
            return ((x1 + x2) // 2, (y1 + y2) // 2, attrib)
        return None

    def click_ui_node(
        self,
        *,
        text: str | None = None,
        text_contains: str | None = None,
        content_desc: str | None = None,
        resource_id: str | None = None,
        timeout: float = 8.0,
    ) -> bool:
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            try:
                found = self.find_ui_node(
                    text=text,
                    text_contains=text_contains,
                    content_desc=content_desc,
                    resource_id=resource_id,
                )
            except ET.ParseError:
                found = None
            if found:
                cx, cy, _ = found
                self.shell(f"input tap {cx} {cy}")
                return True
            time.sleep(0.5)
        return False

    def accept_media_projection_dialog(self, timeout: float = 15.0) -> bool:
        """Handle Android 10-16 MediaProjection consent dialog (including Entire Screen picker)."""
        deadline = time.monotonic() + timeout
        selected_entire_screen = False
        while time.monotonic() < deadline:
            try:
                root = self.dump_ui_xml()
            except Exception:
                time.sleep(0.5)
                continue

            nodes = list(root.iter("node"))
            # Android 14+ spinner may default to "Share one app" — only open it if NOT already "entire screen"
            if not selected_entire_screen:
                already_entire = any(
                    any(k in n.attrib.get("text", "").lower() for k in ("entire screen", "ecrã inteiro", "tela inteira"))
                    for n in nodes
                )
                if already_entire:
                    selected_entire_screen = True
                else:
                    opened_spinner = False
                    for node in nodes:
                        txt = node.attrib.get("text", "").lower()
                        if "a single app" in txt or "one app" in txt or "uma aplicação" in txt or "um app" in txt:
                            m = BOUNDS_RE.match(node.attrib.get("bounds", ""))
                            if m:
                                x1, y1, x2, y2 = map(int, m.groups())
                                self.shell(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")
                                opened_spinner = True
                                time.sleep(0.6)
                                break
                    if opened_spinner:
                        for option_text in ("entire screen", "ecrã inteiro", "tela inteira"):
                            if self.click_ui_node(text_contains=option_text, timeout=2.0):
                                selected_entire_screen = True
                                time.sleep(0.5)
                                # Refresh XML after closing spinner dropdown
                                root = self.dump_ui_xml()
                                nodes = list(root.iter("node"))
                                break

            # Tap the confirm button across Android 10-16 ("Share screen", "Start now", "Start", etc.)
            confirm_labels = (
                "share screen",
                "start now",
                "start recording",
                "start",
                "partilhar ecrã",
                "compartilhar tela",
                "iniciar agora",
                "iniciar",
            )
            has_projection_dialog = any(
                "screen_share_permission_dialog" in n.attrib.get("resource-id", "")
                or "mediaprojection" in n.attrib.get("package", "")
                or "share your screen" in n.attrib.get("text", "").lower()
                for n in nodes
            )
            for node in nodes:
                txt = node.attrib.get("text", "").strip().lower()
                res_id = node.attrib.get("resource-id", "")
                clickable = node.attrib.get("clickable") == "true"
                if not clickable:
                    continue
                if txt in confirm_labels or (has_projection_dialog and res_id == "android:id/button1"):
                    m = BOUNDS_RE.match(node.attrib.get("bounds", ""))
                    if m:
                        x1, y1, x2, y2 = map(int, m.groups())
                        self.shell(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")
                        return True
            time.sleep(0.5)
        return False

    def screencap(self, output_path: Path) -> Path:
        output_path.parent.mkdir(parents=True, exist_ok=True)
        cmd = self._base_cmd() + ["exec-out", "screencap", "-p"]
        proc = subprocess.run(cmd, capture_output=True, timeout=15.0, check=True)
        output_path.write_bytes(proc.stdout)
        return output_path

    def reverse(self, remote_port: int, local_port: int) -> None:
        self.run(["reverse", f"tcp:{remote_port}", f"tcp:{local_port}"], check=True)

    def reverse_remove(self, remote_port: int) -> None:
        self.run(["reverse", "--remove", f"tcp:{remote_port}"], check=False)

    def forward(self, local_port: int, remote_port: int) -> None:
        self.run(["forward", f"tcp:{local_port}", f"tcp:{remote_port}"], check=True)

    def forward_remove(self, local_port: int) -> None:
        self.run(["forward", "--remove", f"tcp:{local_port}"], check=False)

    def has_audio_focus(self, package: str = KEEL_PACKAGE) -> bool:
        dump = self.shell("dumpsys audio", timeout=15.0, check=False)
        in_focus_section = False
        for line in dump.splitlines():
            if "Audio Focus stack entries" in line:
                in_focus_section = True
                continue
            if in_focus_section:
                if line.strip() == "" or line.startswith("Multi Audio Focus"):
                    break
                if package in line:
                    return True
        return False

    def is_port_listening_on_device(self, port: int) -> bool:
        hex_port = f"{port:04X}"
        for proc_file in ("/proc/net/tcp", "/proc/net/tcp6"):
            out = self.shell(f"cat {proc_file}", check=False)
            for line in out.splitlines():
                parts = line.split()
                if len(parts) >= 4 and parts[1].endswith(f":{hex_port}") and parts[3] == "0A":
                    return True
        return False

    def restart_head_unit_server(self) -> bool:
        """Restart Android Auto's Head Unit Server via Settings UIAutomator to clear stale sockets."""
        self.force_stop(GEARHEAD_PACKAGE)
        time.sleep(1.0)
        self.shell(
            f"am start -n {GEARHEAD_PACKAGE}/"
            f"{GEARHEAD_PACKAGE}.companion.settings.DefaultSettingsActivity",
            check=False,
        )
        time.sleep(2.0)
        if not self.click_ui_node(content_desc="More options", timeout=5.0):
            return False
        time.sleep(0.8)
        if not self.click_ui_node(text_contains="Start head unit server", timeout=5.0):
            return False
        time.sleep(1.5)
        self.shell("input keyevent KEYCODE_HOME", check=False)
        return self.is_port_listening_on_device(5277)
