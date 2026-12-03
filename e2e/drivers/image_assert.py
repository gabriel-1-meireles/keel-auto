"""Pillow-based visual assertions for DHU and Phone E2E screenshots."""

from __future__ import annotations

from pathlib import Path
from typing import Tuple

from PIL import Image, ImageChops, ImageStat

Region = Tuple[int, int, int, int]  # (left, top, right, bottom)
RGB = Tuple[int, int, int]


def _load_rgb(path: Path, region: Region | None = None) -> Image.Image:
    img = Image.open(path).convert("RGB")
    if region is not None:
        img = img.crop(region)
    return img


def mean_luma(path: Path, region: Region | None = None) -> float:
    img = _load_rgb(path, region).convert("L")
    return float(ImageStat.Stat(img).mean[0])


def assert_not_black(
    path: Path,
    *,
    region: Region | None = None,
    min_mean_luma: float = 5.0,
) -> float:
    luma = mean_luma(path, region=region)
    if luma < min_mean_luma:
        raise AssertionError(
            f"Screenshot {path.name} appears black (mean luma={luma:.2f} < {min_mean_luma:.2f}, region={region})"
        )
    return luma


def color_ratio(
    path: Path,
    target_rgb: RGB,
    *,
    tolerance: int = 50,
    region: Region | None = None,
) -> float:
    img = _load_rgb(path, region)
    # Downsample slightly for fast deterministic scanning
    img.thumbnail((320, 180))
    pixels = list(img.getdata())
    if not pixels:
        return 0.0
    tr, tg, tb = target_rgb
    matches = sum(
        1
        for r, g, b in pixels
        if abs(r - tr) <= tolerance and abs(g - tg) <= tolerance and abs(b - tb) <= tolerance
    )
    return matches / len(pixels)


def assert_color_present(
    path: Path,
    target_rgb: RGB,
    *,
    tolerance: int = 50,
    min_ratio: float = 0.05,
    region: Region | None = None,
    label: str = "",
) -> float:
    ratio = color_ratio(path, target_rgb, tolerance=tolerance, region=region)
    if ratio < min_ratio:
        desc = f" ({label})" if label else ""
        raise AssertionError(
            f"Expected color RGB{target_rgb}{desc} in {path.name} at ratio >= {min_ratio:.2%}, "
            f"but measured {ratio:.2%} (tolerance={tolerance}, region={region})"
        )
    return ratio


def find_color_centroid(
    path: Path,
    target_rgb: RGB,
    *,
    tolerance: int = 55,
    region: Region | None = None,
) -> tuple[int, int] | None:
    """Return (x, y) centroid in original image coordinates of pixels matching target_rgb."""
    full_img = _load_rgb(path, region)
    orig_w, orig_h = full_img.size
    small = full_img.copy()
    small.thumbnail((320, 180))
    sw, sh = small.size
    tr, tg, tb = target_rgb
    sum_x = 0
    sum_y = 0
    count = 0
    pixels = small.load()
    for y in range(sh):
        for x in range(sw):
            r, g, b = pixels[x, y]
            if abs(r - tr) <= tolerance and abs(g - tg) <= tolerance and abs(b - tb) <= tolerance:
                sum_x += x
                sum_y += y
                count += 1
    if count == 0:
        return None
    cx = int((sum_x / count) * (orig_w / sw))
    cy = int((sum_y / count) * (orig_h / sh))
    if region is not None:
        cx += region[0]
        cy += region[1]
    return (cx, cy)


def image_diff_ratio(
    path_a: Path,
    path_b: Path,
    *,
    region: Region | None = None,
    pixel_threshold: int = 18,
) -> float:
    img_a = _load_rgb(path_a, region)
    img_b = _load_rgb(path_b, region)
    if img_a.size != img_b.size:
        img_b = img_b.resize(img_a.size)
    diff = ImageChops.difference(img_a, img_b).convert("L")
    diff.thumbnail((320, 180))
    pixels = list(diff.getdata())
    if not pixels:
        return 0.0
    changed = sum(1 for p in pixels if p >= pixel_threshold)
    return changed / len(pixels)


def assert_images_differ(
    path_a: Path,
    path_b: Path,
    *,
    min_diff_ratio: float = 0.02,
    region: Region | None = None,
) -> float:
    ratio = image_diff_ratio(path_a, path_b, region=region)
    if ratio < min_diff_ratio:
        raise AssertionError(
            f"Expected {path_a.name} and {path_b.name} to differ by >= {min_diff_ratio:.2%}, "
            f"but measured only {ratio:.2%}"
        )
    return ratio
