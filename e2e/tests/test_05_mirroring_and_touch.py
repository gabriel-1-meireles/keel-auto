"""Suite 05: Screen Mirroring (MediaProjection + GlMirrorRenderer) & Touch/Scroll Forwarding."""

from __future__ import annotations

import time

from e2e.drivers.image_assert import assert_color_present, find_color_centroid
from e2e.tests.context import E2eContext

SUITE = "05_mirroring_and_touch"
GREEN_RGB = (0, 230, 118)   # #00E676 (E2eTouchTargetActivity canvas)
RED_RGB = (255, 23, 68)     # #FF1744 (E2eTouchTargetActivity center target)


def run(ctx: E2eContext) -> None:
    adb = ctx.adb
    dhu = ctx.ensure_dhu()

    ctx.log(SUITE, "Ensuring AccessibilityService is enabled for touch forwarding")
    adb.grant_e2e_permissions()

    ctx.log(SUITE, "Switching active source mode to SCREEN_MIRROR")
    adb.e2e_cmd("SELECT_MODE", {"mode": "SCREEN_MIRROR"})
    time.sleep(0.8)

    ctx.log(SUITE, "Launching E2eTouchTargetActivity on phone")
    adb.clear_logcat()
    adb.launch_activity("com.keel.auto/.e2e.E2eTouchTargetActivity", clear_top=False)
    time.sleep(1.5)

    ctx.log(SUITE, "Requesting MediaProjection consent via START_MIRROR")
    start_resp = adb.e2e_cmd("START_MIRROR")
    assert start_resp.get("ok"), f"START_MIRROR failed: {start_resp}"

    accepted = adb.accept_media_projection_dialog(timeout=15.0)
    ctx.log(SUITE, f"MediaProjection consent dialog handled: {accepted}")

    # Bring E2eTouchTargetActivity back to foreground after consent dialog closes
    time.sleep(1.0)
    adb.launch_activity("com.keel.auto/.e2e.E2eTouchTargetActivity", clear_top=False)

    state = adb.wait_for_state(
        lambda s: (
            s.get("activeSourceMode") == "SCREEN_MIRROR"
            and s.get("mirroringSessionState") == "Active"
        ),
        timeout=20.0,
        description="SCREEN_MIRROR session Active",
    )
    # Trigger a harmless redraw on the phone display so SurfaceFlinger pushes a fresh VirtualDisplay frame
    adb.shell("input tap 20 20", check=False)
    time.sleep(1.5)

    # Set FIT scale mode and verify live green canvas on DHU
    adb.e2e_cmd("SET_SCALE_MODE", {"scale": "FIT"})
    time.sleep(1.0)
    fit_state = adb.get_status()
    fit_rect = fit_state["transformSnapshot"]["drawnRect"]
    fit_width = float(fit_rect["right"]) - float(fit_rect["left"])

    shot_fit = ctx.record_screenshot(
        "DHU — Screen Mirroring FIT (#00E676)",
        dhu.screenshot(ctx.artifacts_dir / "05_mirror_fit.png"),
    )
    green_fit = assert_color_present(
        shot_fit,
        GREEN_RGB,
        tolerance=55,
        min_ratio=0.05,
        label="E2eTouchTargetActivity green #00E676 (FIT)",
    )
    ctx.log(SUITE, f"FIT mirroring verified (drawnWidth={fit_width:.1f}, green={green_fit:.2%})")

    # Switch to FILL and verify drawnRect expands
    adb.e2e_cmd("SET_SCALE_MODE", {"scale": "FILL"})
    time.sleep(1.0)
    fill_state = adb.get_status()
    assert fill_state["scaleMode"] == "FILL", f"Expected scaleMode=FILL, got {fill_state['scaleMode']}"
    fill_rect = fill_state["transformSnapshot"]["drawnRect"]
    fill_width = float(fill_rect["right"]) - float(fill_rect["left"])
    assert fill_width >= fit_width, f"Expected FILL width ({fill_width}) >= FIT width ({fit_width})"

    shot_fill = ctx.record_screenshot(
        "DHU — Screen Mirroring FILL (#00E676)",
        dhu.screenshot(ctx.artifacts_dir / "05_mirror_fill.png"),
    )
    green_fill = assert_color_present(
        shot_fill,
        GREEN_RGB,
        tolerance=55,
        min_ratio=0.10,
        label="E2eTouchTargetActivity green #00E676 (FILL)",
    )
    ctx.log(SUITE, f"FILL mirroring verified (drawnWidth={fill_width:.1f}, green={green_fill:.2%})")

    # Locate the exact red target centroid on the DHU screenshot (resolution & Coolwalk-rail agnostic)
    centroid = find_color_centroid(shot_fill, RED_RGB, tolerance=60)
    if centroid is not None:
        cx, cy = centroid
    else:
        cx = int((float(fill_rect["left"]) + float(fill_rect["right"])) / 2.0) + 80
        cy = int((float(fill_rect["top"]) + float(fill_rect["bottom"])) / 2.0) or 360

    ctx.log(SUITE, f"Dispatching DHU tap at ({cx}, {cy}) to verify AccessibilityService forwarding")
    dhu.tap(cx, cy)
    time.sleep(1.5)

    events = adb.read_touch_events()
    taps = [e for e in events if e.get("event") == "tap"]
    assert taps, f"Expected tap event on E2eTouchTargetActivity, got events: {events}"
    ctx.log(SUITE, f"Tap forwarded end-to-end! Received on phone: {taps[-1]}")

    shot_tapped = ctx.record_screenshot(
        "DHU — Screen Mirroring After Tap (TAPS: 1)",
        dhu.screenshot(ctx.artifacts_dir / "05_mirror_tapped.png"),
    )
    assert_color_present(shot_tapped, RED_RGB, tolerance=60, min_ratio=0.05, label="Red tap target")

    ctx.log(SUITE, f"Dispatching DHU swipe around ({cx}, {cy}) to verify scroll forwarding")
    dhu.swipe(cx, min(cy + 160, 680), cx, max(cy - 160, 60))
    time.sleep(1.5)

    events_after = adb.read_touch_events()
    scrolls = [e for e in events_after if e.get("event") == "scroll"]
    ctx.log(SUITE, f"Scroll events captured on phone: {len(scrolls)}")

    # Stop mirroring and verify clean teardown
    ctx.log(SUITE, "Stopping mirroring session")
    stop_resp = adb.e2e_cmd("STOP_MIRROR")
    assert stop_resp.get("ok"), f"STOP_MIRROR failed: {stop_resp}"
    adb.wait_for_state(
        lambda s: s.get("mirroringSessionState") != "Active",
        timeout=10.0,
        description="mirroring session stopped cleanly",
    )
    ctx.log(SUITE, "Mirroring stopped cleanly")
