"""Suite 01: Phone Companion UI & permissions bootstrap verification."""

from __future__ import annotations

import time

from e2e.drivers.image_assert import assert_not_black
from e2e.tests.context import E2eContext

SUITE = "01_phone_companion"


def run(ctx: E2eContext) -> None:
    adb = ctx.adb
    ctx.log(SUITE, "Launching MainActivity on phone emulator")
    adb.launch_activity("com.keel.auto/.MainActivity", clear_top=False)
    time.sleep(2.0)

    ctx.log(SUITE, "Granting Restricted Settings, Overlay, Notifications, and AccessibilityService")
    adb.grant_e2e_permissions()
    time.sleep(1.0)

    shot_home = ctx.record_screenshot(
        "Phone Companion — Initial Screen",
        adb.screencap(ctx.artifacts_dir / "01_phone_home.png"),
    )
    assert_not_black(shot_home)

    # Verify E2eControlReceiver responds and AccessibilityService is active
    state = adb.wait_for_state(
        lambda s: s.get("accessibilityEnabled") is True,
        timeout=15.0,
        description="accessibilityEnabled == true",
    )
    ctx.log(SUITE, f"AccessibilityService active; initial mode={state.get('activeSourceMode')}")

    # Navigate Phone Companion bottom/navigation tabs if present
    tab_candidates = [
        ("Mirroring", ("Mirror", "Espelhamento")),
        ("Browser", ("Browser", "Navegador")),
        ("Media", ("Media", "Média", "IPTV")),
    ]
    for tab_name, labels in tab_candidates:
        clicked = False
        for label in labels:
            if adb.click_ui_node(text_contains=label, timeout=2.0):
                clicked = True
                break
        if clicked:
            time.sleep(1.0)
            shot = ctx.record_screenshot(
                f"Phone Companion — {tab_name} Tab",
                adb.screencap(ctx.artifacts_dir / f"01_phone_tab_{tab_name.lower()}.png"),
            )
            assert_not_black(shot)
            ctx.log(SUITE, f"Visited phone tab: {tab_name}")
        else:
            ctx.log(SUITE, f"Tab label not matched on current layout (skipped): {tab_name}")
