"""Exercise the desktop client and production Java protocol through an offline browser."""
from pathlib import Path
import os
import subprocess
import sys
import tempfile
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
from desktop.lab import LabError, run_lab, match_photo


class LabPipe:
    def __init__(self, classes, output, case):
        self.case = case
        self.p = subprocess.Popen(["java", "-Djava.awt.headless=true", "-cp", str(classes),
                                   "cn.fieldlens.mobile.LabHarness", str(output), case],
                                  stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        self.checks = 0

    def sendall(self, data):
        if data.startswith(b"ACK "):
            self.checks += 1
            if self.case == "drop" and self.checks == 2:
                self.p.stdin.close()
                return
        if self.case == "stale" and data.startswith(b"PICK "):
            data = b"PICK 8 1\n"
        self.p.stdin.write(data)
        self.p.stdin.flush()

    def makefile(self, mode):
        return self.p.stdout

    def finish(self):
        self.p.stdin.close()
        self.p.wait(timeout=20)
        lines = self.p.stderr.read().decode(errors="replace").strip()
        if self.p.returncode or not lines.startswith("TEST "):
            raise AssertionError(lines)
        return tuple(int(x) for x in lines.split()[1:])


def run(classes, folder, scenario):
    expected = {
        "ok": ("PASS", 10, 3, 3),
        "direct": ("PASS", 10, 3, 3),
        "align": ("PASS", 12, 3, 3),
        "alignstop": ("BOARD", 3, 1, 0),
        "limit": ("BOARD", 30, 0, 0),
        "faded": ("PASS", 10, 3, 3),
        "retry": ("PASS", 11, 3, 3),
        "wrong": ("WRONG", 4, 1, 1),
        "pin": ("PIN", 0, 0, 0),
        "stale": ("STALE", 1, 0, 0),
        "corner": ("BOARD", 1, 0, 0),
        "stripe": ("BOARD", 1, 0, 0),
        "cover": ("BOARD", 2, 0, 0),
        "button": ("BOARD", 3, 1, 0),
        "border": ("BOARD", 3, 1, 0),
        "reset": ("STALE", 2, 0, 0),
        "drop": ("LINK", 3, 1, 0),
        "move": ("BOARD", 3, 1, 0),
        "ignored": ("SELECT", 3, 1, 0),
        "noclick": ("SUBMIT", 4, 1, 1),
    }
    work = Path(tempfile.mkdtemp(prefix=scenario+"-", dir=folder))
    print("Testing", scenario, flush=True)
    device = LabPipe(classes, work, scenario)

    def pick(path, jpeg):
        if scenario == "retry" and path.name.startswith("01"):
            return "r"
        choice = match_photo(jpeg)
        return str(int(choice) % 3 + 1) if scenario == "wrong" else choice

    try:
        if scenario in ("direct","align","alignstop","limit"):
            with patch("desktop.lab.time.sleep") as pause:
                try:
                    result = run_lab(device, None, work / "photos", pick, verified_lan=lambda: None,
                                     align=scenario!="direct")
                finally:
                    assert pause.call_count == {"align":2,"limit":29}.get(scenario,0)
        else:
            result = run_lab(device, "004271" if scenario != "pin" else "000000", work / "photos", pick)
    except LabError as e:
        if "(" not in str(e):
            raise
        result = str(e).rsplit("(", 1)[1].rstrip(")")
    finally:
        counts = device.finish()
    actual = (result, *counts)
    assert actual == expected[scenario], (actual, expected[scenario])
    print("Verified", scenario, actual, flush=True)


if __name__ == "__main__":
    os.chdir(ROOT)
    folder = ROOT / "build" / "lab-test"
    folder.mkdir(exist_ok=True, parents=True)
    classes = Path(tempfile.mkdtemp(prefix="classes-", dir=folder))
    src = ROOT / "tests/legacy"
    subprocess.run(["javac", "--release", "8", "-Xlint:-options", "-encoding", "UTF-8", "-d", str(classes),
                    str(src / "LabBoard.java"), str(src / "LabProtocol.java"), "tests/LabHarness.java"], check=True)
    cases = sys.argv[1:] or "ok direct retry wrong pin stale corner stripe cover button border reset drop move ignored noclick".split()
    for scenario in cases:
        run(classes, folder, scenario)
    print(f"Passed {len(cases)} browser tests")
