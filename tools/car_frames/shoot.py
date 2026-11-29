#!/usr/bin/env python3
"""Кадры экрана машины и плитки одной командой: снимки, строки «КАДР», лист, проверка.

    python3 tools/car_frames/shoot.py --udid <UDID> --app <RadarMap.app> [--out <папка>]
        [--surfaces tile,car] [--sizes 480x400,800x480] [--themes day,night]
        [--scenes stand,city50,...] [--settle 25] [--reference docs/car_frames/<версия>]
        [--export-reference docs/car_frames/<версия>] [--dry-run]

Приложение собирает Xcode (mcp__xcode__BuildProject, DEBUG); скрипт сборку не
запускает и `booted` не трогает — только свой симулятор по UDID. На каждый кадр
матрицы «поверхность × размер × тема × сцена»: запуск с `-carplayPreview
[-carplayDashboard] -carplaySize WxH -mapAppearance light|dark -carScene <сцена>
-logDriveFrame`, ожидание `--settle` секунд, `simctl io screenshot`, строки
«КАДР» из `log stream`. Итог в <out>:

    frames/<поверхность>_<WxH>/<тема>_<сцена>.png   кадр в размере экрана машины
    lines.txt                                        все строки «КАДР»
    sheet.png                                        лист кадров
    compare.png                                      было / стало (с --reference)

и вывод check.py — код выхода скрипта тоже его.
"""
import argparse
import datetime
import os
import plistlib
import shlex
import subprocess
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.dirname(os.path.dirname(HERE))
BUNDLE = "uz.radarmap.ios"

SURFACES = {"tile": ("480x400", "320x300", "672x463"), "car": ("800x480", "940x471", "1920x720")}
THEMES = {"day": "light", "night": "dark"}
SCENES = ("stand", "city30", "city50", "road90", "alert", "turn", "noRoute", "yield")
# Эталон для docs/car_frames: половина размера, 256 цветов — до 15 МБ на выпуск.
REFERENCE_SCALE = 0.5
REFERENCE_COLORS = 256


def size_of(text):
    w, _, h = text.partition("x")
    return int(w), int(h)


def matrix(surfaces, sizes, themes, scenes):
    """Кадры по порядку: (поверхность, размер, тема, сцена); `sizes` — вместо
    размеров поверхности по умолчанию."""
    out = []
    for surface in surfaces:
        for size in sizes or SURFACES[surface]:
            for theme in themes:
                for scene in scenes:
                    out.append((surface, size, theme, scene))
    return out


def launch_arguments(surface, size, theme, scene):
    args = ["-carplayPreview", "-carplaySize", size, "-mapAppearance", THEMES[theme],
            "-carScene", scene, "-logDriveFrame"]
    if surface == "tile":
        args.insert(1, "-carplayDashboard")
    return args


def frame_path(out, surface, size, theme, scene):
    return os.path.join(out, "frames", f"{surface}_{size}", f"{theme}_{scene}.png")


class Runner:
    """Команды simctl; в `--dry-run` только печатает их."""

    def __init__(self, udid, dry):
        self.udid = udid
        self.dry = dry

    def simctl(self, *args, check=True):
        command = ["xcrun", "simctl", *args]
        if self.dry:
            print("  $", shlex.join(command))
            return ""
        result = subprocess.run(command, capture_output=True, text=True)
        if check and result.returncode != 0:
            raise SystemExit(f"simctl {' '.join(args)}: {result.stderr.strip()}")
        return result.stdout

    def log_stream(self, path):
        command = ["xcrun", "simctl", "spawn", self.udid, "log", "stream", "--level", "info", "--style", "compact",
                   "--predicate", 'subsystem == "uz.radarmap.ios" AND category == "location"']
        if self.dry:
            print("  $", shlex.join(command), ">", path, "&")
            return None
        with open(path, "w", encoding="utf-8") as handle:
            return subprocess.Popen(command, stdout=handle, stderr=subprocess.DEVNULL)

    def wait(self, seconds):
        if self.dry:
            print(f"  … ждём {seconds:g} с")
        else:
            time.sleep(seconds)


def prepare(runner, app):
    """Симулятор готов, приложение стоит, онбординг пройден, позиция снята."""
    runner.simctl("bootstatus", runner.udid, "-b")
    runner.simctl("install", runner.udid, app)
    runner.simctl("privacy", runner.udid, "grant", "location-always", BUNDLE, check=False)
    # Позицию даёт сцена (CarSceneDebug); позиция симулятора спорила бы с ней.
    runner.simctl("location", runner.udid, "clear", check=False)
    runner.simctl("terminate", runner.udid, BUNDLE, check=False)
    if runner.dry:
        print("  # онбординг: hasCompletedOnboarding=true в Library/Preferences/uz.radarmap.ios.plist контейнера")
        return
    data = runner.simctl("get_app_container", runner.udid, BUNDLE, "data").strip()
    folder = os.path.join(data, "Library", "Preferences")
    os.makedirs(folder, exist_ok=True)
    path = os.path.join(folder, f"{BUNDLE}.plist")
    prefs = {}
    if os.path.exists(path):
        with open(path, "rb") as handle:
            prefs = plistlib.load(handle)
    prefs["hasCompletedOnboarding"] = True
    with open(path, "wb") as handle:
        plistlib.dump(prefs, handle, fmt=plistlib.FMT_BINARY)


def crop(png, size):
    """Снимок телефона → кадр экрана машины в его размере (точки = пиксели).

    Предпросмотр на портретном телефоне повёрнут на 90° по часовой и вписан по
    центру (RootView): поворачиваем обратно и вырезаем середину.
    """
    from PIL import Image
    image = Image.open(png).convert("RGB")
    if image.height > image.width:
        image = image.rotate(90, expand=True)
    w, h = size
    scale = min(image.width / w, image.height / h)
    cw, ch = w * scale, h * scale
    left, top = (image.width - cw) / 2, (image.height - ch) / 2
    image = image.crop((round(left), round(top), round(left + cw), round(top + ch)))
    image.resize((w, h), Image.LANCZOS).save(png)


def shoot(runner, out, frames, settle):
    lines = []
    for index, (surface, size, theme, scene) in enumerate(frames, 1):
        print(f"[{index}/{len(frames)}] {surface} {size} {theme} {scene}")
        path = frame_path(out, surface, size, theme, scene)
        log_path = path[:-4] + ".log"
        if not runner.dry:
            os.makedirs(os.path.dirname(path), exist_ok=True)
        stream = runner.log_stream(log_path)
        runner.simctl("launch", "--terminate-running-process", runner.udid, BUNDLE,
                      *launch_arguments(surface, size, theme, scene))
        runner.wait(settle)
        runner.simctl("io", runner.udid, "screenshot", "--type=png", path)
        runner.simctl("terminate", runner.udid, BUNDLE, check=False)
        if stream is not None:
            stream.terminate()
            stream.wait(timeout=5)
            with open(log_path, encoding="utf-8", errors="replace") as handle:
                found = [line.rstrip("\n") for line in handle if "КАДР " in line]
            if not found:
                print("  ! строк «КАДР» нет")
            lines.extend(found)
            crop(path, size_of(size))
    return lines


def contact_sheet(out, frames, path):
    from PIL import Image, ImageDraw, ImageFont
    thumbs = []
    font = None
    for candidate in ("/System/Library/Fonts/Supplemental/Arial.ttf", "/Library/Fonts/Arial.ttf"):
        if os.path.exists(candidate):
            font = ImageFont.truetype(candidate, 18)
            break
    font = font or ImageFont.load_default()
    for surface, size, theme, scene in frames:
        png = frame_path(out, surface, size, theme, scene)
        if not os.path.exists(png):
            continue
        image = Image.open(png).convert("RGB")
        image.thumbnail((420, 300))
        cell = Image.new("RGB", (420, 330), "white")
        cell.paste(image, ((420 - image.width) // 2, 0))
        ImageDraw.Draw(cell).text((6, 304), f"{surface} {size} {theme} {scene}", fill="black", font=font)
        thumbs.append(cell)
    if not thumbs:
        return None
    cols = 4
    rows = (len(thumbs) + cols - 1) // cols
    sheet = Image.new("RGB", (cols * 428, rows * 338), "white")
    for k, cell in enumerate(thumbs):
        sheet.paste(cell, ((k % cols) * 428, (k // cols) * 338))
    sheet.save(path)
    return path


def small_copy(source, target):
    """Уменьшенная копия frames/ — эталон выпуска и то, с чем он сравнивается."""
    from PIL import Image
    count = 0
    for group in sorted(os.listdir(os.path.join(source, "frames"))):
        folder = os.path.join(source, "frames", group)
        if not os.path.isdir(folder):
            continue
        for name in sorted(os.listdir(folder)):
            if not name.endswith(".png"):
                continue
            image = Image.open(os.path.join(folder, name)).convert("RGB")
            image = image.resize((max(1, round(image.width * REFERENCE_SCALE)),
                                  max(1, round(image.height * REFERENCE_SCALE))), Image.LANCZOS)
            image = image.quantize(colors=REFERENCE_COLORS, dither=Image.Dither.NONE)
            os.makedirs(os.path.join(target, "frames", group), exist_ok=True)
            image.save(os.path.join(target, "frames", group, name), optimize=True)
            count += 1
    return count


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--udid", required=True, help="свой симулятор (iOS 26.2), не booted")
    parser.add_argument("--app", required=True, help="собранный RadarMap.app (DEBUG, iphonesimulator)")
    parser.add_argument("--out", help="папка итога (по умолчанию ../shots_car_frames/<время>)")
    parser.add_argument("--surfaces", default="tile,car")
    parser.add_argument("--sizes", help="WxH через запятую вместо размеров по умолчанию")
    parser.add_argument("--themes", default="day,night")
    parser.add_argument("--scenes", default=",".join(SCENES))
    parser.add_argument("--settle", type=float, default=25,
                        help="секунд от запуска до снимка: маршрут, подъезд, сглаживание камеры")
    parser.add_argument("--reference", help="эталон docs/car_frames/<версия> для листа «было / стало»")
    parser.add_argument("--export-reference", help="записать уменьшенный эталон этого прогона сюда")
    parser.add_argument("--dry-run", action="store_true", help="напечатать план, ничего не запуская")
    args = parser.parse_args(argv)

    if args.udid.lower() == "booted":
        parser.error("нужен UDID своего симулятора, не booted")
    surfaces = args.surfaces.split(",")
    for surface in surfaces:
        if surface not in SURFACES:
            parser.error(f"поверхность {surface!r}: есть {', '.join(SURFACES)}")
    themes = args.themes.split(",")
    for theme in themes:
        if theme not in THEMES:
            parser.error(f"тема {theme!r}: есть {', '.join(THEMES)}")
    scenes = args.scenes.split(",")
    for scene in scenes:
        if scene not in SCENES:
            parser.error(f"сцена {scene!r}: есть {', '.join(SCENES)}")
    sizes = args.sizes.split(",") if args.sizes else None
    for size in sizes or []:
        try:
            size_of(size)
        except ValueError:
            parser.error(f"размер {size!r}: нужен WxH")
    if not args.dry_run and not os.path.isdir(args.app):
        parser.error(f"нет приложения {args.app} — соберите его в Xcode")

    stamp = datetime.datetime.now().strftime("%Y%m%d-%H%M%S")
    out = os.path.abspath(args.out or os.path.join(os.path.dirname(REPO), "shots_car_frames", stamp))
    frames = matrix(surfaces, sizes, themes, scenes)
    print(f"Кадров: {len(frames)}, около {len(frames) * (args.settle + 4) / 60:.1f} мин; итог — {out}")
    runner = Runner(args.udid, args.dry_run)
    prepare(runner, args.app)
    lines = shoot(runner, out, frames, args.settle)

    check_script = os.path.join(HERE, "check.py")
    compare_script = os.path.join(REPO, "tools", "map_matrix", "compare.py")
    lines_path = os.path.join(out, "lines.txt")
    if args.dry_run:
        print("  # лист кадров:", os.path.join(out, "sheet.png"))
        if args.reference:
            print("  $", shlex.join([sys.executable, compare_script, args.reference, os.path.join(out, "small"),
                                     "--sheet", os.path.join(out, "compare.png")]))
        if args.export_reference:
            print("  # эталон:", args.export_reference)
        print("  $", shlex.join([sys.executable, check_script, lines_path]))
        return 0

    with open(lines_path, "w", encoding="utf-8") as handle:
        handle.write("\n".join(lines) + "\n")
    sheet = contact_sheet(out, frames, os.path.join(out, "sheet.png"))
    if sheet:
        print("Лист:", sheet)
    if args.reference or args.export_reference:
        small = os.path.join(out, "small")
        small_copy(out, small)
        if args.reference:
            subprocess.run([sys.executable, compare_script, args.reference, small,
                            "--sheet", os.path.join(out, "compare.png")])
        if args.export_reference:
            print("Эталон:", args.export_reference, "—", small_copy(out, args.export_reference), "кадров")
    return subprocess.run([sys.executable, check_script, lines_path]).returncode


if __name__ == "__main__":
    sys.exit(main())
