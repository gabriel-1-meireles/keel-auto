"""Suite 02: Android Auto DHU connection, KeelCarSession lifecycle, and day/night mode."""

from __future__ import annotations

import time

from e2e.drivers.image_assert import assert_images_differ, assert_not_black, mean_luma
from e2e.tests.context import E2eContext

SUITE = "02_dhu_connection"


def run(ctx: E2eContext) -> None:
    dhu = ctx.ensure_dhu()
    adb = ctx.adb

    ctx.log(SUITE, "Capturing initial DHU projection screenshot (waiting for non-black first frame)")
    shot_initial = ctx.artifacts_dir / "02_dhu_initial.png"
    for attempt in range(5):
        dhu.screenshot(shot_initial)
        if mean_luma(shot_initial) >= 5.0:
            break
        time.sleep(1.2)
    ctx.record_screenshot("DHU — Initial Projection", shot_initial)
    assert_not_black(shot_initial)

    # Open Keel Auto full-screen NavigationTemplate surface if currently on the Home Hub
    state = adb.get_status()
    surface_w = state.get("transformSnapshot", {}).get("carSurfaceWidth", 0)
    ctx.log(SUITE, f"Initial carSurfaceWidth={surface_w}, videoSourceState={state.get('videoSourceState')}")

    if surface_w == 0:
        ctx.log(SUITE, "Tapping 'Resume' on Keel Auto Home Hub to open Car Surface")
        dhu.tap(745, 50)
        time.sleep(2.0)

    shot_surface = ctx.record_screenshot(
        "DHU — Keel Auto Surface",
        dhu.screenshot(ctx.artifacts_dir / "02_dhu_surface.png"),
    )
    assert_not_black(shot_surface)
    if surface_w == 0:
        diff_nav = assert_images_differ(shot_initial, shot_surface, min_diff_ratio=0.02)
        ctx.log(SUITE, f"Home Hub -> NavigationTemplate transition verified ({diff_nav:.2%})")

    # Exercise DHU day and night sensor commands and verify projection stays healthy
    ctx.log(SUITE, "Switching DHU to day mode")
    dhu.set_night_mode(False)
    time.sleep(1.5)
    shot_day = ctx.record_screenshot(
        "DHU — Day Mode",
        dhu.screenshot(ctx.artifacts_dir / "02_dhu_day.png"),
    )
    assert_not_black(shot_day)

    ctx.log(SUITE, "Switching DHU to night mode")
    dhu.set_night_mode(True)
    time.sleep(1.5)
    shot_night = ctx.record_screenshot(
        "DHU — Night Mode",
        dhu.screenshot(ctx.artifacts_dir / "02_dhu_night.png"),
    )
    assert_not_black(shot_night)
    ctx.log(SUITE, "DHU day/night mode transitions completed cleanly")
