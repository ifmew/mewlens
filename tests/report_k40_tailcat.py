"""Extract public performance data, without frames, input guards, links or host identities."""
import argparse
import csv
import json
from pathlib import Path
import statistics


def report(source, destination, dark, bright, first):
    records = json.loads(source.read_text(encoding="utf-8"))
    samples = []
    for name, start in [("dark", dark), ("lit", bright)]:
        group = records[start-1:start+11]
        if len(group) != 12 or not all(r["tool"] == "devices" and r["network"] == "tailcat"
                                       and r["camera"] and r["facing"] == "back"
                                       and r["capture_file"]["finder_1080p"] for r in group):
            raise ValueError("Select 12 consecutive full-resolution device samples")
        for i, row in enumerate(group):
            samples.append([name, i+1, row["rpc_ms"], row["capture_file"]["finder_fps_2s"], "", "", ""])
        print(name, "median FPS", statistics.median(r["capture_file"]["finder_fps_2s"] for r in group),
              "median RPC ms", statistics.median(r["rpc_ms"] for r in group))
    burst = records[first-1:first+9]
    if len(burst) != 10 or not all(r["tool"] == "take_photo" and r["width"] == 1920 and
                                   r["height"] == 1080 and r["image_bytes"] > 0 for r in burst):
        raise ValueError("Select 10 consecutive 1080p photos")
    if any(a["time_ms"] >= b["time_ms"] or a["frame_id"]+1 != b["frame_id"]
           for a, b in zip(burst, burst[1:])):
        raise ValueError("Frame timestamps or sequence mismatch")
    for i, row in enumerate(burst):
        samples.append(["photo", i+1, row["rpc_ms"], "", row["frame_id"],
                        row["time_ms"]-burst[0]["time_ms"], row["image_bytes"]])
    ms = [r["rpc_ms"] for r in burst]
    print("photo ms", min(ms), statistics.median(ms), max(ms), "sum", sum(ms),
          "sequential photos/s", round(10000/sum(ms), 3))
    with destination.open("w", newline="", encoding="utf-8") as handle:
        writer = csv.writer(handle, lineterminator="\n")
        writer.writerow(["group", "sample", "rpc_ms", "finder_fps_2s", "frame_id",
                         "relative_frame_ms", "jpeg_bytes"])
        writer.writerows(samples)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    parser.add_argument("destination", type=Path)
    parser.add_argument("--starts", type=int, nargs=3, required=True,
                        help="one-based starts of dark, lit and photo series")
    opts = parser.parse_args()
    report(opts.source, opts.destination, *opts.starts)
