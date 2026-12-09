#!/usr/bin/env python3
"""Синхронизация общих неизменяемых ресурсов iOS -> Android (идемпотентно по SHA-256).

Копирует:
  - RadarMap/Resources/MapStyle/*.json          -> android/core/map/src/main/assets/MapStyle/
  - RadarMap/Resources/MapSeed/omt_seed.pmtiles -> android/core/map/src/main/assets/MapSeed/
  - RadarMap/Resources/cameras.json             -> android/core/data/src/main/assets/cameras.json
  - RadarMap/Resources/Licenses/*.txt           -> android/core/data/src/main/assets/Licenses/
  - RadarMap/Resources/Voice/voice-uz-{female,male}.bundle/*
                                                -> android/core/audio/src/main/assets/Voice/voice-uz-{female,male}/
  - RadarMap/Resources/alert.wav                -> android/core/audio/src/main/res/raw/alert.wav
  - RadarMap/Assets.xcassets/Cursors/*@{2x,3x}.png
                                                -> android/core/map/src/main/res/drawable-{xhdpi,xxhdpi}/
  - RadarMap/Resources/Icons/Radar.icon/Assets/icon_any.png
                                                -> android/app/src/main/res/drawable-nodpi/ic_launcher_art.png
"""
from __future__ import annotations

import hashlib
import os
import shutil
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.dirname(os.path.dirname(HERE))
IOS_RES = os.path.join(REPO, "RadarMap", "Resources")
IOS_ASSETS = os.path.join(REPO, "RadarMap", "Assets.xcassets")
ANDROID = os.path.join(REPO, "android")


def sha256(path: str) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def copy_if_changed(src: str, dst: str) -> bool:
    os.makedirs(os.path.dirname(dst), exist_ok=True)
    if os.path.exists(dst) and os.path.getsize(src) == os.path.getsize(dst) and sha256(src) == sha256(dst):
        return False
    shutil.copy2(src, dst)
    return True


def sync_dir(src_dir: str, dst_dir: str, ext_filter: tuple[str, ...] | None = None) -> tuple[int, int]:
    total = 0
    updated = 0
    for name in sorted(os.listdir(src_dir)):
        if name.startswith("."):
            continue
        src = os.path.join(src_dir, name)
        if not os.path.isfile(src):
            continue
        if ext_filter and not name.endswith(ext_filter):
            continue
        total += 1
        if copy_if_changed(src, os.path.join(dst_dir, name)):
            updated += 1
    return total, updated


def main() -> int:
    total = 0
    updated = 0

    def add(res: tuple[int, int]) -> None:
        nonlocal total, updated
        total += res[0]
        updated += res[1]

    def add_one(src: str, dst: str) -> None:
        nonlocal total, updated
        total += 1
        if copy_if_changed(src, dst):
            updated += 1

    # 1. Map styles (10 JSONs) & PMTiles seed
    add(sync_dir(
        os.path.join(IOS_RES, "MapStyle"),
        os.path.join(ANDROID, "core", "map", "src", "main", "assets", "MapStyle"),
        (".json",),
    ))
    add_one(
        os.path.join(IOS_RES, "MapSeed", "omt_seed.pmtiles"),
        os.path.join(ANDROID, "core", "map", "src", "main", "assets", "MapSeed", "omt_seed.pmtiles"),
    )

    # 2. Bundled cameras DB & third-party licenses
    add_one(
        os.path.join(IOS_RES, "cameras.json"),
        os.path.join(ANDROID, "core", "data", "src", "main", "assets", "cameras.json"),
    )
    add(sync_dir(
        os.path.join(IOS_RES, "Licenses"),
        os.path.join(ANDROID, "core", "data", "src", "main", "assets", "Licenses"),
        (".txt",),
    ))

    # 3. Recorded Uzbek voice packs (release bundles only, matching iOS) + alert.wav
    for pack in ("voice-uz-female", "voice-uz-male"):
        add(sync_dir(
            os.path.join(IOS_RES, "Voice", f"{pack}.bundle"),
            os.path.join(ANDROID, "core", "audio", "src", "main", "assets", "Voice", pack),
            (".m4a", ".json"),
        ))
    add_one(
        os.path.join(IOS_RES, "alert.wav"),
        os.path.join(ANDROID, "core", "audio", "src", "main", "res", "raw", "alert.wav"),
    )

    # 4. 3D vehicle cursors (@2x -> xhdpi, @3x -> xxhdpi)
    cursors_root = os.path.join(IOS_ASSETS, "Cursors")
    for entry in sorted(os.listdir(cursors_root)):
        if not entry.endswith(".imageset"):
            continue
        base = entry[:-len(".imageset")].replace("-", "_")
        img_dir = os.path.join(cursors_root, entry)
        for fname in sorted(os.listdir(img_dir)):
            if fname.endswith("@2x.png"):
                add_one(
                    os.path.join(img_dir, fname),
                    os.path.join(ANDROID, "core", "map", "src", "main", "res", "drawable-xhdpi", f"{base}.png"),
                )
            elif fname.endswith("@3x.png"):
                add_one(
                    os.path.join(img_dir, fname),
                    os.path.join(ANDROID, "core", "map", "src", "main", "res", "drawable-xxhdpi", f"{base}.png"),
                )

    # 5. App launcher art
    icon_src = os.path.join(IOS_RES, "Icons", "Radar.icon", "Assets", "icon_any.png")
    if os.path.exists(icon_src):
        add_one(
            icon_src,
            os.path.join(ANDROID, "app", "src", "main", "res", "drawable-nodpi", "ic_launcher_art.png"),
        )

    print(f"sync_assets: {total} files checked, {updated} copied/updated")
    return 0


if __name__ == "__main__":
    sys.exit(main())
