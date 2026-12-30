"""Compare two photo paths on one stationary test chart. No keyboard or pointer calls."""
import argparse
import json
from pathlib import Path
import time

from PIL import Image

from .detail import edge_score
from .eyes import LocalEyes
from .phone import Phone, Stop
from .screen import rectify


# Centres are percentages of the full-screen chart, regardless of OS scaling.
PATCHES = (("tl", 10, 9, "Q7m4/59-B2"), ("tr", 90, 9, "hY8r-63/02"),
           ("center", 50, 50, "验证2组K7a9"), ("bl", 10, 91, "9.04=Zk/15"),
           ("br", 90, 91, "2031/09/17"))


def patch(frame, x, y):
    w, h = 3200, 1800
    cx, cy = x*w//100, y*h//100
    return rectify(frame.image, frame.corners, (w, h), (cx-176, cy-43, cx+176, cy+43))


def compare(phone, folder, repeats, eyes=None):
    """Keep only cropped patches locally. Never turn a sharpness score into a pass."""
    folder.mkdir(parents=True, exist_ok=False)
    previous = reference = None
    results = []
    for index in range(repeats):
        for enabled in (True, False):
            start = time.monotonic()
            frame = phone.photo(screen_detail=enabled)
            duration = round(time.monotonic()-start, 3)
            if frame.screen_detail is not enabled:
                raise Stop("screen_detail_unavailable")
            if not frame.corners or len(frame.corners)!=8 or frame.zoom != 1 or frame.preview_zoom != 1:
                raise Stop("need_full_screen_at_1x")
            if reference is None:
                reference = frame.corners
            if previous is not None and (frame.guard != previous.guard or
                    frame.time_ms <= previous.time_ms or frame.frame_id <= previous.frame_id or
                    frame.image.size != previous.image.size or
                    max(abs(a-b) for a, b in zip(frame.corners, reference)) > frame.image.width*.02):
                raise Stop("view_changed")
            previous = frame
            mode = "on" if enabled else "off"
            row = dict(run=index+1, detail=enabled, size=frame.image.size, seconds=duration,
                       mode=frame.focus_mode, samples=frame.focus_samples, focused=frame.focused, patches={})
            for label, x, y, _ in PATCHES:
                region = patch(frame, x, y)
                filename = f"{index+1}-{mode}-{label}.png"
                region.save(folder / filename)
                row["patches"][label] = dict(file=filename, edge=edge_score(region), exact=None)
            results.append(row)
    # Decouple model latency from camera timing. Only the test crop goes to localhost.
    if eyes:
        for row in results:
            for label, _, _, expected in PATCHES:
                entry = row["patches"][label]
                with Image.open(folder / entry["file"]) as image:
                    verdict = eyes.check(image.resize((1056, 258), Image.Resampling.LANCZOS),
                                         "line", "单行测试字符", expected=expected)
                if verdict.reason not in ("service", "protocol", "model", "request", "image"):
                    entry["exact"] = verdict.ok
                entry["reason"] = verdict.reason
    return results


def summary(rows):
    result = {}
    for enabled in (True, False):
        patches = [p for row in rows if row["detail"] is enabled for p in row["patches"].values()]
        exact = sum(p["exact"] is True for p in patches)
        unknown = sum(p["exact"] is None for p in patches)
        result["on" if enabled else "off"] = dict(total=len(patches), exact=exact,
                                                    unverified=unknown, failed=len(patches)-unknown-exact)
    return result


def main():
    parser = argparse.ArgumentParser(description="仅供全屏显示 examples/screen-check.html 时使用")
    parser.add_argument("address")
    parser.add_argument("folder", type=Path, help="本机保存测试裁片的新目录")
    parser.add_argument("--repeats", type=int, choices=range(1, 11), default=3)
    parser.add_argument("--ocr", action="store_true", help="用本地 Qwen4 逐项核对，不可用时保留未验证状态")
    args = parser.parse_args()
    phone = Phone(args.address, hd=True)
    if not phone.devices().get("camera"):
        raise Stop("no_camera")
    rows = compare(phone, args.folder, args.repeats, LocalEyes() if args.ocr else None)
    report = dict(summary=summary(rows), captures=rows)
    (args.folder/"report.json").write_text(json.dumps(report, indent=2, ensure_ascii=False), encoding="utf-8")
    print(json.dumps(report["summary"]))


if __name__ == "__main__":
    main()
