"""Run offline by default. FIELDLENS_TEST_QWEN=1 also tests synthetic local images."""
from io import BytesIO, StringIO
import base64
import contextlib
import json
import os
import unittest
from unittest.mock import patch

from PIL import Image, ImageDraw, ImageFilter, ImageFont, PngImagePlugin

from desktop.pilot.eyes import LocalEyes, Verdict


def sample(ime="ENG", modal=False):
    """Generated in memory. No files, screen capture or real keystrokes."""
    im = Image.new("RGB", (1000, 560), "white")
    draw = ImageDraw.Draw(im)
    try:
        font = ImageFont.truetype("consola.ttf", 28)
    except OSError:
        font = ImageFont.load_default()
    draw.rectangle((0, 0, 999, 60), "#152f47")
    draw.text((26, 14), "Stock check - Browser", "white", font=font)
    draw.text((85, 110), "Product code", "#16364a", font=font)
    draw.rectangle((85, 160, 780, 224), "white", "#1766ad", width=4)
    draw.text((100, 173), "Alpha42", "#182025", font=font)
    x = int(draw.textlength("Alpha42", font=font)) + 103
    draw.line((x, 172, x, 210), "#15202a", width=2)
    draw.rectangle((85, 264, 326, 333), "#0e6188")
    draw.text((140, 280), "Search", "white", font=font)
    draw.text((85, 385), "Results: 3 items", "#136837", font=font)
    draw.rectangle((0, 505, 999, 559), "#16293c")
    indicator = ImageFont.truetype("msyh.ttc", 26) if ime == "中" else font
    draw.text((895, 513), ime, "white", font=indicator)
    if modal:
        draw.rectangle((170, 110, 850, 375), "#edf1f4", "#334455", width=3)
        draw.rectangle((172, 112, 848, 170), "#39495d")
        draw.text((200, 125), "Session expired", "white", font=font)
        draw.text((200, 200), "Sign in again.", "#23272a", font=font)
        draw.rectangle((400, 270, 560, 325), "#184768")
        draw.text((451, 280), "OK", "white", font=font)
    return im


def packed(result):
    return {"model": "qwen4-35b-a3b-ultra", "choices": [
        {"finish_reason": "stop", "message": {"role": "assistant", "content": json.dumps(result)}}]}


MATCH = {"visibility": "clear", "match": "yes"}
FOCUS = dict(MATCH, focus="editable", ime="en")
TARGET = "Stock check 前台页中的 Product code 输入框"


class LocalEyeTests(unittest.TestCase):
    def setUp(self):
        self.image = sample()
        client = patch("desktop.pilot.eyes.http.client.HTTPConnection")
        self.http = client.start()
        self.addCleanup(client.stop)
        self.conn = self.http.return_value
        self.response = self.conn.getresponse.return_value
        self.response.status = 200
        self.eye = LocalEyes()

    def check(self, result, kind="focus", expected=None):
        self.response.read.return_value = json.dumps(packed(result)).encode()
        return self.eye.check(self.image, kind, TARGET, expected=expected)

    def test_loopback_no_tooling_metadata_or_answer(self):
        secret = "DoNOTsend7"
        meta = PngImagePlugin.PngInfo()
        meta.add_text("Comment", secret)
        with BytesIO() as img:
            self.image.save(img, "PNG", pnginfo=meta)
            self.image = img.getvalue()
        verdict = self.check(dict(FOCUS, readback="full", value=secret), "text", secret)
        self.assertEqual(verdict, Verdict(True, "ok", ime="en"))
        self.http.assert_called_once_with("127.0.0.1", 18097, timeout=30)
        request = self.conn.request.call_args
        self.assertEqual(request.args[:2], ("POST", "/v1/chat/completions"))
        msg = json.loads(request.args[2])
        self.assertNotIn("tools", msg)
        self.assertNotIn(secret, str(msg) + repr(verdict))
        image = msg["messages"][1]["content"][0]["image_url"]["url"]
        self.assertNotIn(secret.encode(), base64.b64decode(image.split(",")[1]))
        self.assertTrue(msg["response_format"]["json_schema"]["strict"])
        self.conn.close.assert_called_once()

    def test_focus_and_ime(self):
        self.assertTrue(self.check(FOCUS).ok)
        for change in [dict(visibility="blurred"), dict(visibility="blocked"), dict(focus="other"),
                       dict(match="ambiguous"), dict(match="no"), dict(ime="zh"), dict(ime="unknown")]:
            self.assertFalse(self.check(dict(FOCUS, **change)).ok)
        self.assertEqual(self.check({"visibility": "clear", "ime": "zh"}, "ime"),
                         Verdict(False, "ime", ime="zh"))
        self.assertTrue(self.check({"visibility": "clear", "ime": "en"}, "ime").ok)

    def test_separate_ime_region_cannot_override_explicit_chinese_or_focus_loss(self):
        eye = LocalEyes(ime_roi=(850,505,1000,560))
        for ime, result, ok in [
                ("en", dict(FOCUS, ime="unknown"), True), ("zh", FOCUS, False),
                ("en", dict(FOCUS, ime="zh"), False), ("en", dict(FOCUS, focus="other"), False)]:
            values = [dict(visibility="clear", ime=ime), result]
            self.response.read.side_effect = [json.dumps(packed(v)).encode() for v in values]
            self.assertEqual(eye.check(self.image, "focus", TARGET).ok, ok)
        self.assertEqual(eye.check(self.image.crop((0,0,300,300)), "ime").reason, "ime_region")

    def test_no_normalization_or_partial_readback(self):
        read = dict(FOCUS, readback="full", value="Ax  9 ")
        for s in ("ax  9 ", "Ax 9 ", "Ax  9", "Ax", "Ax  9  "):
            self.assertEqual(self.check(read, "text", s).reason, "mismatch")
        for flag in ("masked", "clipped", "unknown"):
            self.assertFalse(self.check(dict(read, readback=flag), "text", read["value"]).ok)
        self.assertTrue(self.check(read, "text", read["value"]).ok)
        self.assertTrue(self.check(dict(read, value=""), "text", "").ok)

    def test_browser_checks_reject_actions_and_invalid_coordinates(self):
        ctrl = dict(MATCH, enabled="yes", point=[200, 500])
        self.assertEqual(self.check(ctrl, "control").point, (200, 280))
        for change in (dict(enabled="no"), dict(match="ambiguous"), dict(point=[1, True]),
                       dict(point=[1001, 501]), dict(point=[-1, 9]), dict(point=None),
                       dict(action="click"), dict(point=[100.1, 400])):
            self.assertIsNone(self.check(dict(ctrl, **change), "control").point)
        for kind in ("state", "dialog"):
            self.assertTrue(self.check(MATCH, kind).ok)
            self.assertFalse(self.check(dict(MATCH, match="unknown"), kind).ok)
            self.assertFalse(self.check(dict(MATCH, action="type"), kind).ok)

    def test_invalid_request_never_sent(self):
        for bad in (b"invalid", b"", None, Image.new("RGB", (10, 10))):
            self.assertFalse(self.eye.check(bad, "ime").ok)
        for kind, target, value in (("key", "key", None), ("focus", "", None),
                                    ("text", TARGET, None), ("focus", TARGET, "x"),
                                    ("text", TARGET, "A"*4097)):
            self.assertFalse(self.eye.check(self.image, kind, target, expected=value).ok)
        for opts in ({"port": True}, {"timeout": -1}, {"model": "https://example.invalid"}):
            with self.assertRaises(ValueError):
                LocalEyes(**opts)
        self.http.assert_not_called()

    def test_bad_responses_are_closed_without_output_or_retry(self):
        secret = "unexpected-model-output"
        bad = packed(FOCUS)
        bad["choices"][0]["message"]["tool_calls"] = [secret]
        incomplete = packed(FOCUS)
        incomplete["choices"][0]["finish_reason"] = "length"
        malformed = packed(FOCUS)
        malformed["choices"][0]["message"]["content"] = '{"x":1,"x":2}'
        cases = [b"not json", b"a"*65537, json.dumps(dict(packed(FOCUS), model=secret)).encode(),
                 json.dumps(bad).encode(), json.dumps(malformed).encode(), json.dumps(incomplete).encode()]
        log = StringIO()
        with contextlib.redirect_stdout(log), contextlib.redirect_stderr(log):
            for data in cases:
                self.response.read.return_value = data
                self.assertFalse(self.eye.check(self.image, "focus", TARGET).ok)
            self.response.status = 307
            self.assertFalse(self.eye.check(self.image, "focus", TARGET).ok)
            self.conn.request.side_effect = TimeoutError(secret)
            self.assertEqual(self.eye.check(self.image, "focus", TARGET), Verdict(False, "service"))
        self.assertEqual(log.getvalue(), "")
        self.assertEqual(self.conn.request.call_count, len(cases)+2)
        self.assertEqual(self.conn.close.call_count, len(cases)+2)


@unittest.skipUnless(os.getenv("FIELDLENS_TEST_QWEN") == "1", "optional local Qwen4 endpoint")
class LiveTests(unittest.TestCase):
    def test_local_observer(self):
        model = LocalEyes(timeout=90)
        frame = sample()
        for kind, target, expected, want in [
            ("focus", TARGET, None, True), ("ime", "", None, True),
            ("text", TARGET, "Alpha42", True), ("text", TARGET, "Alpha43", False),
            ("state", "结果区显示 3 条记录", None, True), ("state", "结果区显示 9 条记录", None, False),
            ("control", "Search 按钮", None, True), ("control", "Save 按钮", None, False),
        ]:
            with self.subTest(kind=kind, target=target, want=want):
                observed = model.check(frame, kind, target, expected=expected)
                self.assertNotIn(observed.reason, ("service", "protocol", "model", "request", "image"))
                self.assertEqual(observed.ok, want, observed)
                if kind == "control" and want:
                    x, y = observed.point
                    self.assertTrue(85 <= x <= 326 and 264 <= y <= 333, observed)
        modal = sample(modal=True)
        self.assertTrue(model.check(modal, "dialog", "Session expired 弹窗").ok)
        self.assertIn(model.check(modal, "focus", TARGET).reason, ("unclear", "unconfirmed", "focus"))
        for mark in ("中", ""):
            with self.subTest(indicator=mark):
                observation = model.check(sample(ime=mark), "focus", TARGET)
                self.assertFalse(observation.ok, observation)
                self.assertIn(observation.reason, ("ime", "unclear", "unconfirmed"))
                ime = model.check(sample(ime=mark), "ime")
                self.assertFalse(ime.ok, ime)
                self.assertEqual(ime.ime, "zh" if mark else "unknown")

    def test_local_reject_unclear_or_ambiguous(self):
        model = LocalEyes(timeout=90)
        font = ImageFont.truetype("consola.ttf", 28)
        base = sample()
        inactive = base.copy()
        d = ImageDraw.Draw(inactive)
        d.rectangle((85, 160, 780, 224), "#ececec", "#666666", width=3)
        d.text((100, 173), "Alpha42", "#888888", font=font)
        duplicate = base.copy()
        duplicate.paste(base.crop((80, 254, 333, 340)), (390, 254))
        disabled = base.copy()
        d = ImageDraw.Draw(disabled)
        d.rectangle((85, 264, 326, 333), "#e9e9e9")
        d.text((140, 280), "Search", "#aaaaaa", font=font)
        for name, im, kind, target in (
            ("wrong-window", base, "focus", "其他程序 Notepad 的文件名输入框"),
            ("no-focus", inactive, "focus", TARGET),
            ("blur", base.filter(ImageFilter.GaussianBlur(6)), "focus", TARGET),
            ("duplicate", duplicate, "control", "Search 按钮"),
            ("disabled", disabled, "control", "Search 按钮"),
            ("overlay", sample(modal=True), "control", "Search 按钮"),
        ):
            with self.subTest(case=name):
                v = model.check(im, kind, target)
                self.assertFalse(v.ok, v)
                self.assertIn(v.reason, ("unclear", "unconfirmed", "ime", "focus", "disabled"))
                self.assertIsNone(v.point)


if __name__ == "__main__":
    unittest.main()
