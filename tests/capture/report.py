"""Build auditable simulation results exclusively from the two completed replay logs."""
import csv
import hashlib
import io
import json
import math
import shutil
import statistics
import sys
import time
from pathlib import Path
from PIL import Image

root = Path(__file__).resolve().parents[2]
source = root / "build/capture-bench"
sample = source / "sample"
destination = root / "dist/capture-0.15.0"


def read(path):
    with path.open(encoding="utf-8-sig", newline="") as f:
        return list(csv.DictReader(f))


def write(name, rows):
    with (destination / name).open("w", encoding="utf-8-sig", newline="") as f:
        writer = csv.DictWriter(f, fieldnames=rows[0])
        writer.writeheader()
        writer.writerows(rows)


def stats(values):
    return {"n": len(values), "min": min(values), "median": statistics.median(values),
            "p95": sorted(values)[math.ceil(len(values) * .95)-1], "max": max(values)}


def main():
    if not __debug__:
        sys.exit("Do not disable validation")
    log = (root / "build/capture-avd/replay.log").read_text(encoding="utf-8-sig")
    assert "CAPTURE PASS" in log and "FAULTS PASS" in log
    keys = "trial hz app_ms accepted sampled repairs bytes wall_ms".split()
    trials = [dict(zip(keys, map(int, line[7:].split(",")), strict=True))
              for line in log.splitlines() if line.startswith("SAMPLE ")]
    baseline = [r for r in trials if r["hz"] == 10]
    assert len(baseline) >= 20 and len(set(r["trial"] for r in trials)) == len(trials)
    replay = read(source / "replay.csv")
    disturbances = read(source / "camera.csv")
    assert len(disturbances) == 4 and all(int(r["pixels_checked"]) == int(r["covered"])*1664*30 for r in disturbances)
    regression = [r for r in replay if r["mode"] in {"java", "xml", "sql", "vue"}]
    assert len(regression) == 50 and len(replay) == 80
    index, tiles = read(sample / "lines.csv"), read(sample / "tiles.csv")
    assert [int(r["line"]) for r in index] == list(range(1, 1001))
    assert len(tiles) == 5
    destination.mkdir(parents=True, exist_ok=True)
    for path in sample.iterdir():
        if path.suffix in {".png", ".csv", ".java"}:
            shutil.copyfile(path, destination / path.name)
    image = Image.open(sample / "long.png").convert("RGB")
    assert image.size == (1664, 30000)
    compression = []
    for tile in tiles:
        path = sample / tile["tile"]
        assert hashlib.sha256(path.read_bytes()).hexdigest() == tile["sha256"]
        first, last = int(tile["first"]), int(tile["last"])
        rgb = Image.open(path).convert("RGB")
        assert rgb.tobytes() == image.crop((0, (first-1)*30, 1664, last*30)).tobytes()
        for i in range(first, last+1):
            assert index[i-1]["tile"] == path.name and int(index[i-1]["tile_y"]) == (i-first)*30
        row = {"tile": path.name, "app_png_bytes": path.stat().st_size}
        for name, options in [("png", {"compress_level": 3}), ("webp", {"lossless": True, "method": 3})]:
            out = io.BytesIO()
            start = time.perf_counter()
            rgb.save(out, format=name, **options)
            row[name+"_ms"] = round((time.perf_counter()-start)*1000, 2)
            row[name+"_bytes"] = out.tell()
            assert Image.open(out).convert("RGB").tobytes() == rgb.tobytes()
        compression.append(row)
    speeds = []
    for hz in (5, 10, 15, 20, 30):
        group = [r for r in trials if r["hz"] == hz]
        median = statistics.median(r["wall_ms"] for r in group)
        row = {"target_hz": hz, "android_n": len(group), "android_wall_ms": median,
               "android_updates_s": round(statistics.median((r["accepted"]-1)*1000/r["wall_ms"] for r in group), 2),
               "android_lines_s": round(1000000/median, 2)}
        for mode in ("adaptive_replay", "continuous_replay"):
            [case] = [r for r in replay if r["mode"] == mode and int(r["target_hz"]) == hz]
            row["desktop_"+mode+"_ms"] = case["ms"]
            row["desktop_"+mode+"_updates_s"] = case["updates_per_s"]
        speeds.append(row)
    write("android.csv", trials)
    write("desktop.csv", replay)
    write("camera.csv", disturbances)
    write("speeds.csv", speeds)
    write("compression.csv", compression)
    viewer = Path(__file__).with_name("viewer.html").read_text(encoding="utf-8")
    frames = [[int(r["source_frame"]), int(r["editor_y"])] for r in index]
    (destination / "index.html").write_text(viewer.replace("__FRAMES__", json.dumps(frames)), encoding="utf-8")
    report = {
        "scope": "模拟取景和滚轮。Android 数据来自发布 APK 的 Instrumentation 测试。长图来自独立 JVM 参考样本，像素和耗时分开记录。",
        "apk_sha256": hashlib.sha256((root / "dist/小爪机-0.15.0.apk").read_bytes()).hexdigest(),
        "android_10hz_app_ms": stats([r["app_ms"] for r in baseline]),
        "android_10hz_wall_ms": stats([r["wall_ms"] for r in baseline]),
        "android_10hz_repairs": sum(r["repairs"] for r in baseline),
        "android_10hz_accepted": sum(r["accepted"] for r in baseline),
        "android_faults": "cancel, invalid input, focus, resume, no-motion timeout",
        "desktop_1000_unpaced_ms": stats([float(r["ms"]) for r in replay if r["mode"] == "unpaced"]),
        "desktop_regression": {t: sum(r["mode"] == t for r in regression) for t in ("java", "vue", "xml", "sql")},
        "desktop_disturbances": disturbances,
        "desktop_sample": {"file": "CaptureExample.java", "width": 1664, "height": 30000,
                           "coverage": [[1, 1000]], "gaps": [], "duplicates": 0, "out_of_order": 0,
                           "frames": len(set(r["source_frame"] for r in index)), "line_height": 30,
                           "pixel_comparison": "passed", "line_index": "lines.csv", "tiles": tiles},
        "compression": {key: round(sum(float(r[key]) for r in compression), 2) for key in compression[0] if key != "tile"},
        "speeds": speeds, "not_verified": ["实体相机", "真实滚轮", "正文 OCR", "两小时温升", "跨网", "两库完整计时"]
    }
    (destination / "report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(report, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
