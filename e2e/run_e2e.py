#!/usr/bin/env python3
"""Keel Auto Automated E2E Test Runner (Phone Emulator + Android Auto DHU).

Usage:
  python3 e2e/run_e2e.py --setup-check
  python3 e2e/run_e2e.py --bootstrap-avd
  python3 e2e/run_e2e.py
  python3 e2e/run_e2e.py --skip-build --filter browser
  python3 e2e/run_e2e.py --dhu-config config/dhu/bmw-g20-2020.ini
"""

from __future__ import annotations

import argparse
import datetime
import shutil
import subprocess
import sys
import time
import traceback
from pathlib import Path
from typing import Callable

REPO_ROOT = Path(__file__).resolve().parent.parent
if str(REPO_ROOT) not in sys.path:
    sys.path.insert(0, str(REPO_ROOT))

from e2e.drivers.adb_driver import GEARHEAD_PACKAGE, AdbDriver, discover_android_sdk  # noqa: E402
from e2e.drivers.fixture_server import FixtureServer  # noqa: E402
from e2e.tests import (  # noqa: E402
    test_01_phone_companion,
    test_02_dhu_connection,
    test_03_web_browser,
    test_04_media_and_iptv,
    test_05_mirroring_and_touch,
)
from e2e.tests.context import E2eContext  # noqa: E402

SUITES: list[tuple[str, Callable[[E2eContext], None]]] = [
    ("01_phone_companion", test_01_phone_companion.run),
    ("02_dhu_connection", test_02_dhu_connection.run),
    ("03_web_browser", test_03_web_browser.run),
    ("04_media_and_iptv", test_04_media_and_iptv.run),
    ("05_mirroring_and_touch", test_05_mirroring_and_touch.run),
]

DEFAULT_AVD = "Medium_Phone_API_36.1"
DEFAULT_DHU_CONFIG = REPO_ROOT / "config" / "dhu" / "e2e-720p.ini"
DEBUG_APK = REPO_ROOT / "app" / "build" / "outputs" / "apk" / "debug" / "app-debug.apk"


def run_setup_check(adb: AdbDriver, dhu_config: Path) -> int:
    print("=== Keel Auto E2E Setup Check ===")
    ok = True

    def check(label: str, passed: bool, detail: str) -> None:
        nonlocal ok
        icon = "PASS" if passed else "FAIL"
        print(f"  [{icon}] {label}: {detail}")
        if not passed:
            ok = False

    check("Android SDK", adb.sdk_dir.is_dir(), str(adb.sdk_dir))
    check("adb binary", adb.adb_path.exists(), str(adb.adb_path))
    check("emulator binary", adb.emulator_path.exists(), str(adb.emulator_path))
    check("desktop-head-unit", adb.dhu_path.exists(), str(adb.dhu_path))
    check("DHU config", dhu_config.exists(), str(dhu_config))

    ffmpeg = shutil.which("ffmpeg") or "/opt/homebrew/bin/ffmpeg"
    check("ffmpeg", Path(ffmpeg).exists(), str(ffmpeg))

    try:
        import PIL  # noqa: F401

        check("Pillow (PIL)", True, "installed")
    except ImportError:
        check("Pillow (PIL)", False, "missing (pip install Pillow)")

    devices = adb.list_devices()
    online = [s for s, st in devices if st == "device"]
    check("ADB device/emulator", bool(online), ", ".join(online) if online else "none online")

    if online:
        if not adb.serial:
            emulators = [s for s in online if s.startswith("emulator-")]
            adb.serial = emulators[0] if emulators else online[0]
        check("Selected target", True, adb.serial)
        has_aa = adb.is_package_installed(GEARHEAD_PACKAGE)
        check(
            "Android Auto (gearhead)",
            has_aa,
            "installed" if has_aa else "not installed on emulator",
        )
        hus_listening = adb.is_port_listening_on_device(5277)
        check(
            "Head Unit Server (port 5277)",
            hus_listening,
            "listening" if hus_listening else "not listening (start HUS in Android Auto Developer Settings)",
        )

    return 0 if ok else 1


def bootstrap_avd(adb: AdbDriver, avd_name: str, save_snapshot: str | None) -> int:
    print(f"=== Bootstrapping AVD: {avd_name} ===")
    online = [s for s, st in adb.list_devices() if st == "device"]
    emulators = [s for s in online if s.startswith("emulator-")]
    target = adb.serial or (emulators[0] if emulators else None)
    if not target:
        print(f"  Starting emulator `{avd_name}` in background...")
        subprocess.Popen(
            [
                str(adb.emulator_path),
                "-avd",
                avd_name,
                "-no-boot-anim",
                "-no-audio",
                "-gpu",
                "auto",
            ],
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
            start_new_session=True,
        )
        adb.wait_for_boot(timeout=180.0)
    else:
        adb.serial = target
        print(f"  Using already-running emulator: {adb.serial}")

    has_aa = adb.is_package_installed(GEARHEAD_PACKAGE)
    print(f"  Android Auto installed: {has_aa}")
    if not has_aa:
        print("  ERROR: com.google.android.projection.gearhead is not installed on this AVD.")
        return 1

    # Check if Head Unit Server is already listening
    if adb.is_port_listening_on_device(5277):
        print("  Head Unit Server is already listening on port 5277.")
    else:
        print("  Attempting to start Android Auto Head Unit Server...")
        # Try launching Android Auto developer head unit server service/activity
        adb.shell(
            "am start -n com.google.android.projection.gearhead/"
            "com.google.android.projection.gearhead.companion.settings.DefaultSettingsActivity",
            check=False,
        )
        time.sleep(2.0)
        # Check again
        if not adb.is_port_listening_on_device(5277):
            print(
                "  NOTE: Port 5277 not yet open. If Android Auto Developer Mode / Unknown Sources / "
                "Head Unit Server is not yet enabled on this AVD, enable it once in Android Auto Settings."
            )

    if save_snapshot and adb.is_port_listening_on_device(5277):
        print(f"  Saving AVD snapshot `{save_snapshot}`...")
        res = adb.run(["emu", "avd", "snapshot", "save", save_snapshot], timeout=60.0, check=False)
        print(f"  Snapshot save output: {res.stdout.strip()} {res.stderr.strip()}")

    return 0


def build_debug_apk() -> None:
    print("=== Building :app:assembleDebug ===")
    subprocess.run(
        [str(REPO_ROOT / "gradlew"), ":app:assembleDebug"],
        cwd=str(REPO_ROOT),
        check=True,
    )


def write_report(
    ctx: E2eContext,
    results: list[tuple[str, bool, float, str | None]],
) -> Path:
    report_path = ctx.artifacts_dir / "report.md"
    lines = [
        "# Keel Auto E2E Test Report",
        "",
        f"- **Timestamp:** `{datetime.datetime.now().isoformat(timespec='seconds')}`",
        f"- **Device:** `{ctx.adb.serial}`",
        f"- **DHU Config:** `{ctx.dhu_config_path.relative_to(REPO_ROOT)}`",
        "",
        "## Suite Results",
        "",
        "| Suite | Status | Duration | Notes |",
        "| --- | --- | --- | --- |",
    ]
    for name, passed, duration, error in results:
        status = "PASS" if passed else "FAIL"
        note = error.splitlines()[0] if error else f"{len(ctx.details.get(name, []))} checks"
        lines.append(f"| `{name}` | **{status}** | `{duration:.1f}s` | {note} |")

    lines.append("")
    lines.append("## Detailed Logs")
    lines.append("")
    for name, passed, _, error in results:
        lines.append(f"### `{name}` ({'PASS' if passed else 'FAIL'})")
        for entry in ctx.details.get(name, []):
            lines.append(f"- {entry}")
        if error:
            lines.append("")
            lines.append("```text")
            lines.append(error)
            lines.append("```")
        lines.append("")

    if ctx.screenshots:
        lines.append("## Captured Screenshots")
        lines.append("")
        for label, path in ctx.screenshots:
            rel = path.name
            lines.append(f"### {label}")
            lines.append(f"![{label}]({rel})")
            lines.append("")

    report_path.write_text("\n".join(lines), encoding="utf-8")
    return report_path


def main() -> int:
    parser = argparse.ArgumentParser(description="Keel Auto E2E Test Runner")
    parser.add_argument("--setup-check", action="store_true", help="Validate host & emulator prerequisites")
    parser.add_argument("--bootstrap-avd", action="store_true", help="Boot/prepare AVD for E2E")
    parser.add_argument("--avd", default=DEFAULT_AVD, help=f"AVD name (default: {DEFAULT_AVD})")
    parser.add_argument("--save-snapshot", default=None, help="Save AVD snapshot name after bootstrap")
    parser.add_argument("--serial", default=None, help="Specific ADB device serial")
    parser.add_argument("--skip-build", action="store_true", help="Skip ./gradlew :app:assembleDebug")
    parser.add_argument("--filter", default=None, help="Substring filter for suite names")
    parser.add_argument(
        "--dhu-config",
        type=Path,
        default=DEFAULT_DHU_CONFIG,
        help="Path to DHU .ini profile",
    )
    args = parser.parse_args()

    sdk_dir = discover_android_sdk(REPO_ROOT)
    adb = AdbDriver(sdk_dir=sdk_dir, serial=args.serial)
    dhu_config = args.dhu_config if args.dhu_config.is_absolute() else (REPO_ROOT / args.dhu_config)

    if args.setup_check:
        return run_setup_check(adb, dhu_config)

    if args.bootstrap_avd:
        return bootstrap_avd(adb, args.avd, args.save_snapshot)

    adb.ensure_device()
    adb.wait_for_boot(timeout=60.0)

    if not args.skip_build:
        build_debug_apk()

    print(f"=== Installing Debug APK with -i com.android.vending on {adb.serial} ===")
    adb.install_apk(DEBUG_APK)

    timestamp = datetime.datetime.now().strftime("%Y%m%d_%H%M%S")
    artifacts_dir = REPO_ROOT / "e2e" / "artifacts" / timestamp
    artifacts_dir.mkdir(parents=True, exist_ok=True)

    fixtures = FixtureServer(work_dir=artifacts_dir / "fixtures", port=18080)
    fixtures.start()
    adb.reverse(18080, 18080)

    ctx = E2eContext(
        repo_root=REPO_ROOT,
        adb=adb,
        fixtures=fixtures,
        artifacts_dir=artifacts_dir,
        dhu_config_path=dhu_config,
    )

    selected = [
        (name, fn)
        for name, fn in SUITES
        if not args.filter or args.filter.lower() in name.lower()
    ]
    if not selected:
        print(f"No suites matched filter: {args.filter}")
        return 1

    results: list[tuple[str, bool, float, str | None]] = []
    try:
        for name, fn in selected:
            print(f"\n>>> Running suite: {name}", flush=True)
            t0 = time.monotonic()
            try:
                fn(ctx)
                elapsed = time.monotonic() - t0
                results.append((name, True, elapsed, None))
                print(f"<<< PASS: {name} ({elapsed:.1f}s)", flush=True)
            except Exception:
                elapsed = time.monotonic() - t0
                err = traceback.format_exc()
                results.append((name, False, elapsed, err))
                print(f"<<< FAIL: {name} ({elapsed:.1f}s)\n{err}", flush=True)
    finally:
        if ctx.dhu is not None:
            ctx.dhu.close()
        adb.reverse_remove(18080)
        fixtures.stop()

    report_path = write_report(ctx, results)
    passed_count = sum(1 for _, ok, _, _ in results if ok)
    print(f"\n=== E2E Summary: {passed_count}/{len(results)} suites passed ===")
    print(f"Report: {report_path}")
    return 0 if passed_count == len(results) else 1


if __name__ == "__main__":
    raise SystemExit(main())
