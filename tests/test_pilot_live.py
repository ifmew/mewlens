"""Optional end-to-end test with local Qwen4 and an offline Chrome receiver."""
import json
import os
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from desktop.pilot.eyes import LocalEyes
from desktop.pilot.runner import Runner

if __package__:
    from .test_pilot_browser import BrowserPhone
else:
    from test_pilot_browser import BrowserPhone

FIELD = "Product inventory 页 Search 左侧带橙色焦点框的输入框"


@unittest.skipUnless(os.getenv("FIELDLENS_PILOT_LIVE") == "1", "requires local Qwen4 and Chrome")
class OpticalBrowserTests(unittest.TestCase):
    def test_lost_focus_prevents_typing(self):
        with TemporaryDirectory() as directory, BrowserPhone() as phone:
            # Tab moves the actual focus ring to Search, leaving the empty field visible.
            phone.send({"action": "key", "key": "Tab"}, phone.guard)
            runner = Runner(phone, LocalEyes(), directory, size=phone.size)
            result = runner.run("unfocused", [dict(op="text", target=FIELD, text="Lens42")])
            self.assertEqual(result["status"], "paused", result)
            self.assertIn(result["reason"], ("focus", "unclear", "unconfirmed"))
            self.assertEqual(phone.actions, ["key"])

    def test_inventory(self):
        example = Path(__file__).resolve().parents[1] / "examples" / "pilot-inventory.json"
        steps = json.loads(example.read_text(encoding="utf-8"))
        first = steps[2]["after"]
        with TemporaryDirectory() as directory, BrowserPhone() as phone:
            eyes = LocalEyes()
            runner = Runner(phone, eyes, Path(directory), size=phone.size,
                            template=phone.template, hotspot=(1, 1))
            self.assertEqual(eyes.check(runner.view(), "state", first).reason, "unconfirmed")
            result = runner.run("inventory-local", steps)
            self.assertEqual(result["status"], "completed", result)
            self.assertEqual(phone.actions.count("text"), 1)
            self.assertEqual(phone.actions.count("key"), 3)
            self.assertEqual(phone.actions.count("click_pointer"), 1)
            self.assertIn("move_pointer", phone.actions)


if __name__ == "__main__":
    unittest.main()
