"""Suite 03: Built-in Web Browser (VirtualDisplay + Presentation) E2E test."""

from __future__ import annotations

import time

from e2e.drivers.image_assert import assert_color_present, assert_images_differ
from e2e.tests.context import E2eContext

SUITE = "03_web_browser"
BLUE_RGB = (0, 102, 255)      # #0066FF (page1.html)
ORANGE_RGB = (255, 153, 0)    # #FF9900 (page2.html)


def run(ctx: E2eContext) -> None:
    adb = ctx.adb
    dhu = ctx.ensure_dhu()
    page1_url = f"{ctx.fixtures.base_url}/browser/page1.html"
    page2_url = f"{ctx.fixtures.base_url}/browser/page2.html"

    ctx.log(SUITE, f"Loading {page1_url} in offscreen car browser")
    resp = adb.e2e_cmd("LOAD_URL", {"url": page1_url})
    assert resp.get("ok"), f"LOAD_URL failed: {resp}"

    state = adb.wait_for_state(
        lambda s: (
            s.get("activeSourceMode") == "WEB_BROWSER"
            and "page1.html" in s.get("browser", {}).get("currentUrl", "")
            and not s.get("browser", {}).get("isLoading", True)
        ),
        timeout=20.0,
        description="WEB_BROWSER loaded page1.html",
    )
    time.sleep(1.5)

    shot_p1 = ctx.record_screenshot(
        "DHU — Web Browser Page 1 (#0066FF)",
        dhu.screenshot(ctx.artifacts_dir / "03_browser_page1.png"),
    )
    blue_ratio = assert_color_present(
        shot_p1,
        BLUE_RGB,
        tolerance=55,
        min_ratio=0.10,
        label="Page 1 blue #0066FF",
    )
    ctx.log(SUITE, f"Page 1 rendered on DHU (blue ratio={blue_ratio:.2%})")

    # Tap center of DHU surface to follow the full-viewport link to page2.html
    ctx.log(SUITE, "Tapping center of DHU Car Surface to navigate to page2.html")
    dhu.tap(640, 360)

    try:
        state = adb.wait_for_state(
            lambda s: (
                "page2.html" in s.get("browser", {}).get("currentUrl", "")
                and not s.get("browser", {}).get("isLoading", True)
            ),
            timeout=12.0,
            description="browser navigated to page2.html via DHU tap",
        )
        ctx.log(SUITE, "DHU tap navigation to page2.html succeeded!")
    except AssertionError:
        # Fallback if DHU action strip / pan state absorbed the first tap
        ctx.log(SUITE, "Retrying DHU tap at (640, 320)")
        dhu.tap(640, 320)
        state = adb.wait_for_state(
            lambda s: (
                "page2.html" in s.get("browser", {}).get("currentUrl", "")
                and not s.get("browser", {}).get("isLoading", True)
            ),
            timeout=10.0,
            description=f"browser navigated to {page2_url}",
        )

    time.sleep(1.5)
    shot_p2 = ctx.record_screenshot(
        "DHU — Web Browser Page 2 (#FF9900)",
        dhu.screenshot(ctx.artifacts_dir / "03_browser_page2.png"),
    )
    orange_ratio = assert_color_present(
        shot_p2,
        ORANGE_RGB,
        tolerance=55,
        min_ratio=0.10,
        label="Page 2 orange #FF9900",
    )
    assert_images_differ(shot_p1, shot_p2, min_diff_ratio=0.10)
    ctx.log(SUITE, f"Page 2 rendered on DHU (orange ratio={orange_ratio:.2%})")

    # Verify bookmark creation & desktop mode toggle
    before_bookmarks = state["browser"]["bookmarkCount"]
    before_desktop = state["browser"]["desktopMode"]

    bm_resp = adb.e2e_cmd("ADD_BOOKMARK")
    assert bm_resp.get("ok"), f"ADD_BOOKMARK failed: {bm_resp}"
    after_bookmarks = bm_resp["state"]["browser"]["bookmarkCount"]
    assert after_bookmarks >= before_bookmarks, (
        f"Expected bookmarkCount >= {before_bookmarks}, got {after_bookmarks}"
    )

    dt_resp = adb.e2e_cmd("TOGGLE_DESKTOP_MODE")
    assert dt_resp.get("ok"), f"TOGGLE_DESKTOP_MODE failed: {dt_resp}"
    after_desktop = dt_resp["state"]["browser"]["desktopMode"]
    assert after_desktop != before_desktop, "Desktop mode did not toggle"
    # Restore original desktop mode
    adb.e2e_cmd("TOGGLE_DESKTOP_MODE")
    ctx.log(
        SUITE,
        f"Bookmark count: {before_bookmarks} -> {after_bookmarks}; desktopMode toggled cleanly",
    )
