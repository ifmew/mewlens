"""Opt-in K40 calibration for the stationary FieldLens-Lab board. Horizontal moves only."""
import argparse
import base64
import http.client
import io
import json
from pathlib import Path
import statistics
import time

from PIL import Image


def call(host, name, **args):
    c = http.client.HTTPConnection(host, 47843, timeout=18)
    try:
        data = {"jsonrpc": "2.0", "id": 1, "method": "tools/call",
                "params": {"name": name, "arguments": {"device_id": "phone", **args}}}
        c.request("POST", "/mcp", json.dumps(data), headers={"Content-Type": "application/json"})
        result = json.loads(c.getresponse().read())["result"]
        if result.get("isError"):
            raise RuntimeError(str(result)[:400])
        return result
    finally:
        c.close()


def read_cursor(result):
    image = Image.open(io.BytesIO(base64.b64decode(result["content"][0]["data"]))).convert("L")
    assert image.size in [(1920, 1080), (960, 540)]
    k = 1920 // image.width
    white = {(x, y) for y in range(510//k, 590//k) for x in range(628//k, 965//k)
             if image.getpixel((x, y)) >= (170 if k == 1 else 151)}
    shapes = []
    while white:
        points = [white.pop()]
        for x, y in points:
            for p in ((x-1, y), (x+1, y), (x, y-1), (x, y+1)):
                if p in white:
                    points.append(p)
                    white.remove(p)
        if len(points)*k*k < 12:
            continue
        xs, ys = zip(*points)
        x, y = min(xs)*k, min(ys)*k
        w, h = (max(xs)-min(xs)+1)*k, (max(ys)-min(ys)+1)*k
        shapes.append((x, y, w, h, len(points)*k*k))
    # Require the fixed "中" label as a landmark and an unambiguous bright arrow nearby.
    landmark = any(687 <= x <= 704 and 530 <= y <= 550 and n > 130 for x,y,w,h,n in shapes)
    candidates = [x for x,y,w,h,n in shapes if 715 <= x <= 938 and 534 <= y <= 557
                  and 6 <= w <= 13 and 9 <= h <= 17 and 32 <= n <= 112]
    if not landmark or len(candidates) != 1:
        raise ValueError("Board or cursor ambiguous: " + str(sorted(shapes)))
    return candidates[0]


def task(host, mode, x, target):
    started = time.perf_counter()
    steps, calls = [], 0
    for attempt in range(3):
        if abs(x-target) <= 18:
            break
        dx = max(-105, min(105, round((target-x)/1.6)))
        if mode == "split":
            moved = call(host, "act_and_observe", action="move_pointer", dx=dx, dy=0, detail="none")
            result = call(host, "take_photo")
            calls += 2
            assert moved["structuredContent"]["action_id"] == result["structuredContent"]["action_id"]
        else:
            result = call(host, "act_and_observe", action="move_pointer", dx=dx, dy=0, detail=mode)
            calls += 1
        meta = result["structuredContent"]
        event = meta["input"]
        assert event["dx"] == dx and event["state"] == "sent" and event["source"] == "agent"
        assert meta["time_ms"] >= event["time_ms"] and not meta.get("intervened")
        if mode != "split":
            watch = meta["observation"]
            assert watch["before_ms"] <= event["start_ms"] <= event["time_ms"] <= watch["sample_ms"] <= meta["time_ms"]
        step = dict(dx=dx, meta=meta)
        try:
            end = read_cursor(result)
        except ValueError:
            # Reobserve, never resend a movement on missing visual feedback.
            end = read_cursor(call(host, "take_photo"))
            calls += 1
            step["recapture"] = True
        steps.append(dict(step, x=end))
        if (end-x)*dx <= 0:
            break
        x = end
    ms = round((time.perf_counter()-started)*1000)
    # A delayed full-size still is a referee, excluded from the agent's calls and time.
    time.sleep(.2)
    actual = read_cursor(call(host, "take_photo"))
    return dict(mode=mode, target=target, success=abs(actual-target) <= 18, actual=actual,
                ms=ms, calls=calls, steps=steps)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("host")
    p.add_argument("--run", action="store_true", help="move the pointer on the calibrated lab board")
    p.add_argument("--blocks", type=int, choices=range(1, 11), default=5)
    p.add_argument("--first", choices=("split","photo","preview"), default="split")
    p.add_argument("--output", type=Path, default=Path(".local/observe.jsonl"))
    args = p.parse_args()
    x = read_cursor(call(args.host, "take_photo"))
    print("Starting cursor", x, flush=True)
    if not args.run:
        return
    modes = ["split", "photo", "preview"]
    offset = modes.index(args.first)
    modes = modes[offset:] + modes[:offset]
    results = []
    with args.output.open("x", encoding="utf-8") as log:
        for block in range(args.blocks):
            order = modes[block%3:] + modes[:block%3]
            for mode in order + order[::-1]:
                goal = 890 if x < 822 else 754
                row = task(args.host, mode, x, goal)
                log.write(json.dumps(row)+"\n")
                log.flush()
                x = row["actual"]
                results.append(row)
                print(len(results), mode, goal, x, row["success"], row["calls"], row["ms"], flush=True)
    for mode in modes:
        group = [r for r in results if r["mode"] == mode]
        print(mode, "n", len(group), "success", sum(r["success"] for r in group),
              "calls", sum(r["calls"] for r in group), "corrections", sum(len(r["steps"])-1 for r in group),
              "median ms", statistics.median(r["ms"] for r in group))


if __name__ == "__main__":
    main()
