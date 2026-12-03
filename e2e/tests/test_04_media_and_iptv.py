"""Suite 04: Media Player & IPTV (Media3 / ExoPlayer + AudioFocus) E2E test."""

from __future__ import annotations

import time

from e2e.drivers.image_assert import assert_color_present
from e2e.tests.context import E2eContext

SUITE = "04_media_and_iptv"
CYAN_RGB = (0, 229, 255)  # #00E5FF (generated test.mp4)


def run(ctx: E2eContext) -> None:
    adb = ctx.adb
    dhu = ctx.ensure_dhu()
    m3u_url = f"{ctx.fixtures.base_url}/media/playlist.m3u"
    mp4_url = f"{ctx.fixtures.base_url}/media/test.mp4"

    ctx.log(SUITE, f"Importing local M3U playlist from {m3u_url}")
    imp_resp = adb.e2e_cmd("IMPORT_M3U", {"url": m3u_url})
    assert imp_resp.get("ok"), f"IMPORT_M3U failed: {imp_resp}"

    adb.wait_for_state(
        lambda s: s.get("media", {}).get("totalCatalogCount", 0) > 0,
        timeout=15.0,
        description="M3U playlist imported into catalog",
    )

    ctx.log(SUITE, f"Starting playback of {mp4_url}")
    play_resp = adb.e2e_cmd("PLAY_MEDIA", {"url": mp4_url, "title": "Keel E2E Cyan Stream"})
    assert play_resp.get("ok"), f"PLAY_MEDIA failed: {play_resp}"

    state = adb.wait_for_state(
        lambda s: (
            s.get("activeSourceMode") == "MEDIA_PLAYER"
            and s.get("media", {}).get("isPlaying") is True
        ),
        timeout=20.0,
        description="MEDIA_PLAYER playing test.mp4",
    )
    time.sleep(1.5)

    shot_media = ctx.record_screenshot(
        "DHU — Media Player Cyan Stream (#00E5FF)",
        dhu.screenshot(ctx.artifacts_dir / "04_media_playing.png"),
    )
    cyan_ratio = assert_color_present(
        shot_media,
        CYAN_RGB,
        tolerance=65,
        min_ratio=0.10,
        label="Media test.mp4 cyan #00E5FF",
    )
    ctx.log(SUITE, f"Media video frame verified on DHU (cyan ratio={cyan_ratio:.2%})")

    # Verify AudioFocus via dumpsys audio (best-effort informational if emulator audio HAL is muted)
    has_focus = adb.has_audio_focus()
    ctx.log(SUITE, f"dumpsys audio focus for com.keel.auto: {has_focus}")

    # Cycle playback speed (1.0x -> 1.25x)
    speed_before = float(state["media"]["playbackSpeed"])
    speed_resp = adb.e2e_cmd("CYCLE_SPEED")
    assert speed_resp.get("ok"), f"CYCLE_SPEED failed: {speed_resp}"
    speed_after = float(speed_resp["state"]["media"]["playbackSpeed"])
    assert speed_after != speed_before, (
        f"Expected playbackSpeed to change from {speed_before}, got {speed_after}"
    )
    ctx.log(SUITE, f"Playback speed cycled: {speed_before}x -> {speed_after}x")
