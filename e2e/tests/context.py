"""Shared runtime context passed across Keel Auto E2E test suites."""

from __future__ import annotations

from dataclasses import dataclass, field
from pathlib import Path

from e2e.drivers.adb_driver import AdbDriver
from e2e.drivers.dhu_driver import DhuDriver
from e2e.drivers.fixture_server import FixtureServer


@dataclass
class E2eContext:
    repo_root: Path
    adb: AdbDriver
    fixtures: FixtureServer
    artifacts_dir: Path
    dhu_config_path: Path
    dhu: DhuDriver | None = None
    screenshots: list[tuple[str, Path]] = field(default_factory=list)
    details: dict[str, list[str]] = field(default_factory=dict)

    def ensure_dhu(self) -> DhuDriver:
        if self.dhu is None:
            self.dhu = DhuDriver(
                adb=self.adb,
                config_path=self.dhu_config_path,
                log_path=self.artifacts_dir / "dhu.log",
            )
            self.dhu.start()
        return self.dhu

    def record_screenshot(self, label: str, path: Path) -> Path:
        self.screenshots.append((label, path))
        return path

    def log(self, suite: str, message: str) -> None:
        self.details.setdefault(suite, []).append(message)
        print(f"    [{suite}] {message}", flush=True)
