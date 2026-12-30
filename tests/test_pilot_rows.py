"""Opt-in optical readback stress test. Local model sees only generated frames."""
import os
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from PIL import Image, ImageDraw, ImageFont

from desktop.pilot.eyes import LocalEyes, Verdict
from desktop.pilot.phone import Frame
from desktop.pilot.plan import validate
from desktop.pilot.runner import Runner


VALUE = "".join(f"Module{i:03}=active;" for i in range(1, 66))[:1056]
STEP = dict(op="text", target="Editor - Module list 窗口蓝色焦点框的正文编辑框",
            text=VALUE, speed="turbo", rows=[44, 74, 858, 36, 48])


class Editor:
    address = "192.168.1.5"
    size = (900, 980)

    def __init__(self):
        self.value = ""
        self.serial = self.frame = 0
        self.font = ImageFont.truetype("consola.ttf" if os.name == "nt" else "DejaVuSansMono.ttf", 26)
        self.corrupt = self.overflow = False

    def devices(self):
        return dict(camera=True, sharing=True, online=True, keyboard=True, text_speeds=["turbo"])

    def send(self, params, guard):
        assert guard == f"s/1/{self.serial}" and params["action"] == "text"
        self.serial += 1
        self.value += params["text"]
        return f"s/1/{self.serial}"

    def photo(self):
        self.frame += 1
        pic = Image.new("RGB", self.size, "#eef3f9")
        d = ImageDraw.Draw(pic)
        d.text((38, 12), "Editor - Module list", font=self.font, fill="black")
        d.rectangle((34, 60, 865, 915), "white", "#004aac", width=5)
        value = self.value
        if self.corrupt and self.serial >= 2:
            value = "X" + value[1:]
        if self.overflow and value:
            value += "X"
        for i in range(0, len(value), 48):
            d.text((51, 78+36*(i//48)), value[i:i+48], font=self.font, fill="#111111")
        y = 78+36*(len(value)//48)
        d.line((44, y, 44, y+28), "black", width=2)
        d.rectangle((0, 928, 900, 980), "#002244")
        d.text((802, 936), "ENG", font=self.font, fill="white")
        return Frame(pic, self.frame, self.frame*120, f"s/1/{self.serial}", [0, 0, 900, 0, 900, 980, 0, 980])


class RowObserver:
    def __init__(self):
        self.lines = 0

    def check(self, image, kind, target, *, expected=None):
        if kind == "line":
            self.lines += 1
        return Verdict(self.lines <= 2, "mismatch")


class RowTests(unittest.TestCase):
    def test_cannot_verify_hidden_rows_or_invisible_spaces(self):
        for s in [dict(STEP, text=" leading"), dict(STEP, text="a"*47+" "+"end"),
                  dict(STEP, rows=[44, 74, 858, 36, 0]), dict(STEP, rows=[44, 74, 858, 44, 48])]:
            with self.assertRaises(ValueError):
                validate([s], Editor.size)

    @patch("desktop.pilot.runner.time.sleep")
    def test_old_row_pixels_changed_need_new_check(self, sleep):
        with TemporaryDirectory() as root:
            editor, eyes = Editor(), RowObserver()
            editor.corrupt = True
            result = Runner(editor, eyes, root, size=editor.size).run("read", [STEP])
            self.assertEqual((result["reason"], result["offset"], editor.serial), ("mismatch", 48, 2))
            self.assertEqual(eyes.lines, 3)

    @patch("desktop.pilot.runner.time.sleep")
    def test_extra_line_blocks_input(self, sleep):
        with TemporaryDirectory() as root:
            editor = Editor()
            editor.overflow = True
            result = Runner(editor, RowObserver(), root, size=editor.size).run("read", [STEP])
            self.assertEqual((result["reason"], editor.serial), ("row_overflow", 1))

    @unittest.skipUnless(os.getenv("FIELDLENS_TEST_QWEN") == "1", "requires local visual model")
    def test_1056_characters(self):
        with TemporaryDirectory() as root:
            editor = Editor()
            result = Runner(editor, LocalEyes(), Path(root), size=editor.size).run("long", [STEP])
            self.assertEqual(result["status"], "completed", result)
            self.assertEqual((editor.value, editor.serial), (VALUE, 22))
