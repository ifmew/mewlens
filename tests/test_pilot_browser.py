"""PILOT_BROWSER=1 opts into a local Chrome fixture. No physical device or outside site."""
import base64
import json
import os
import subprocess
import time
import unittest
from io import BytesIO
from pathlib import Path
from tempfile import TemporaryDirectory

from PIL import Image, ImageDraw

from desktop.pilot.eyes import Verdict
from desktop.pilot.phone import Frame


class BrowserPhone:
    """Emulate the phone's observations and guarded input using an isolated browser."""

    address = "192.168.1.20"
    size = (800, 480)

    def __init__(self):
        self.guard = "00000000-0000-0000-0000-000000000001/1/0"
        self.frames = 0
        self.actions = []
        self.template = Image.new("RGBA", (19, 24))
        ImageDraw.Draw(self.template).polygon(
            [(1, 1), (1, 19), (6, 14), (11, 23), (15, 21), (11, 13), (18, 13)],
            fill="white", outline="black", width=2)

    def __enter__(self):
        self.node = subprocess.Popen(
            ["node", str(Path(__file__).with_name("pilot_browser.cjs"))],
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True, encoding="utf8")
        return self

    def __exit__(self, *args):
        self.node.stdin.close()
        try:
            result = self.node.wait(timeout=8)
        except subprocess.TimeoutExpired:
            self.node.kill()
            self.node.wait()
            raise
        finally:
            self.node.stdout.close()
        if result and not args[0]:
            raise RuntimeError("browser fixture failed")

    def request(self, params):
        self.node.stdin.write(json.dumps(params) + "\n")
        self.node.stdin.flush()
        reply = self.node.stdout.readline()
        if not reply:
            raise RuntimeError("browser fixture exited early")
        return json.loads(reply)

    def devices(self):
        return dict(device_id="phone", online=True, sharing=True, camera=True,
                    keyboard_allowed=True, keyboard=True, pointer=True, facing="back")

    def photo(self):
        result = self.request({"action": "photo"})
        image = Image.open(BytesIO(base64.b64decode(result["png"]))).convert("RGB")
        # Headless Chrome omits the native pointer, so paint its known shape onto the
        # receiver's frame. Neither Runner nor the test observer gets the coordinates.
        image.paste(self.template, (result["x"]-1, result["y"]-1), self.template)
        self.frames += 1
        return Frame(image, self.frames, int(time.monotonic()*1000), self.guard,
                     [0, 0, 799, 0, 799, 479, 0, 479])

    def send(self, params, guard):
        if guard != self.guard:
            raise AssertionError("guard mismatch")
        if self.request(params) != {"ok": True}:
            raise AssertionError("browser action failed")
        self.actions.append(params["action"])
        self.guard = self.guard.rsplit("/", 1)[0]+"/"+str(len(self.actions))
        return self.guard


class FixtureEyes:
    """Check actual rendered form CSS, row marks and dialog background pixels."""

    def check(self, image, kind, target="", *, expected=None):
        def at(x, y, color):
            return image.getpixel((x, y)) == tuple(bytes.fromhex(color))

        field = at(46, 112, "ef861f")
        first = at(52, 187, "177652")
        second = at(52, 242, "177652")
        page1 = first and second and at(535, 340, "205676")
        page2 = first and not second and at(535, 340, "674a90")
        detail = at(218, 160, "fff2cd") and at(306, 287, "9a4620")
        states = {"Code": field, "Page 1": page1, "Page 2": page2,
                  "Details": page2, "Dialog": detail,
                  "Checked": page2 and at(53, 408, "177652")}
        ok = states.get(target, False)
        if kind == "text":
            ok = target == "Code" and field and (
                (expected == "" and at(470, 104, "ffffff")) or
                (expected == "Lens42" and at(470, 104, "d3f7e0")))
        point = (624, 350) if kind == "control" and target == "Details" and page2 else None
        return Verdict(ok, "ok" if ok else "unconfirmed", point, "en")


@unittest.skipUnless(os.getenv("PILOT_BROWSER") == "1", "set PILOT_BROWSER=1 for offline Chrome")
class BrowserTests(unittest.TestCase):
    def test_inventory_keyboard_and_pointer(self):
        from desktop.pilot.runner import Runner
        steps = [
            dict(op="text", target="Code", text="Lens42"),
            dict(op="key", key="Enter", kind="focus", target="Code", after="Page 1"),
            dict(op="wait", until="Page 1"),
            dict(op="key", key="Enter", target="Page 1", after="Page 2"),
            dict(op="click", target="Details", after_kind="dialog", after="Dialog"),
            dict(op="key", key="Enter", kind="dialog", target="Dialog", after="Checked"),
            dict(op="assert", kind="state", target="Checked"),
        ]
        with TemporaryDirectory() as directory, BrowserPhone() as phone:
            eyes = FixtureEyes()
            runner = Runner(phone, eyes, Path(directory), size=phone.size,
                            template=phone.template, hotspot=(1, 1))
            result = runner.run("inventory", steps)
            self.assertEqual(result["status"], "completed", result)
            self.assertEqual(phone.actions.count("text"), 1)
            self.assertEqual(phone.actions.count("key"), 3)
            self.assertEqual(phone.actions.count("click_pointer"), 1)
            self.assertIn("move_pointer", phone.actions)
            self.assertTrue(eyes.check(phone.photo().image, "state", "Checked").ok)

    def test_calibration_moves_without_clicking(self):
        from desktop.pilot.runner import Runner
        steps = [dict(op="calibrate", target="Code"),
                 dict(op="point", target="Code", x=220, y=360)]
        with TemporaryDirectory() as directory, BrowserPhone() as phone:
            runner = Runner(phone, FixtureEyes(), directory, size=phone.size,
                            template=phone.template, hotspot=(1, 1))
            result = runner.run("calibration", steps)
            self.assertEqual(result["status"], "completed", result)
            for scale in result["gain"]:
                self.assertAlmostEqual(scale, 1, delta=.05)
            self.assertGreater(len(phone.actions), 2)
            self.assertEqual(set(phone.actions), {"move_pointer"})

    def test_blurred_field_stops_before_input(self):
        from desktop.pilot.runner import Runner
        with TemporaryDirectory() as directory, BrowserPhone() as phone:
            phone.send({"action": "key", "key": "Tab"}, phone.guard)
            runner = Runner(phone, FixtureEyes(), directory, size=phone.size)
            result = runner.run("focus", [dict(op="text", target="Code", text="Lens42")])
            self.assertEqual(result["status"], "paused", result)
            self.assertEqual(result["reason"], "unconfirmed")
            self.assertEqual(phone.actions, ["key"])
