from pathlib import Path
from io import BytesIO
import base64
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import Mock

from PIL import Image, ImageChops

from desktop.pilot.check_camera import compare, summary, PATCHES
from desktop.pilot.eyes import Verdict
from desktop.pilot.phone import Frame, Phone, Stop
from desktop.pilot.screen import photo_box, rectify
from desktop.pilot.runner import Runner


def sample(index, enabled, guard="A"):
    return Frame(Image.new("RGB", (640, 360), "white"), index, index*100, guard,
                 [2, 2, 638, 2, 638, 358, 2, 358], True, 1, 1, False, enabled)


class CameraChecks(unittest.TestCase):
    def test_phone_crop_perspective_and_drift(self):
        corners = [120, 150, 1810, 92, 1723, 970, 171, 963]
        size = (2560, 1600)
        image = Image.linear_gradient("L").resize((1920, 1080))
        for roi in ((0, 0, 200, 100), (1160, 755, 1400, 845), (2300, 1490, 2560, 1600)):
            box = photo_box(corners, size, roi)
            photo = image.crop(box)
            actual = rectify(photo, corners, size, roi, crop=box, full_size=image.size)
            expected = rectify(image, corners, size, roi)
            self.assertLessEqual(ImageChops.difference(actual, expected).getextrema()[1], 1)
            moved = [x+85 if i%2 == 0 else x for i, x in enumerate(corners)]
            with self.assertRaises(ValueError):
                rectify(photo, moved, size, roi, crop=box, full_size=image.size)

    def test_wire_crop_and_invalid_bounds(self):
        phone = Phone("192.168.1.8")
        jpeg = BytesIO()
        Image.new("RGB", (320, 80)).save(jpeg, "JPEG")
        roi = [8, 14, 168, 54]
        meta = dict(input_guard="a"*36+"/1/1", frame_id=4, time_ms=7, width=320, height=80,
                    full_width=3840, full_height=2160, crop=[16, 28, 336, 108], roi=roi)
        phone._call = Mock(return_value=dict(structuredContent=meta, content=[
            dict(mimeType="image/jpeg", data=base64.b64encode(jpeg.getvalue()).decode())]))
        frame = phone.photo(roi=roi)
        phone._call.assert_called_once_with("take_photo", device_id="phone", hd=True, roi=roi)
        self.assertEqual(frame.crop, tuple(meta["crop"]))
        self.assertEqual(frame.full_size, (3840, 2160))
        with self.assertRaises(Stop):
            phone.photo()
        meta["crop"][0] += 2
        with self.assertRaises(Stop):
            phone.photo(roi=roi)
        for invalid in ([True, 0, 5, 5], [0, 0, 5, 1081], [6, 1, 5, 9]):
            with self.assertRaises(ValueError):
                phone.photo(roi=invalid)
        self.assertEqual(phone._call.call_count, 3)

    def test_view_falls_back_without_input(self):
        phone = Phone("192.168.1.8")
        state = dict(online=True, sharing=True, camera=True,
                     screen_corners=[10, 5, 1890, 5, 1890, 1060, 10, 1060])
        phone.devices = Mock(return_value=state)
        phone.send = Mock()
        roi = [200, 150, 440, 240]
        runner = Runner(phone, None, ".")
        phone.photo = Mock(return_value=sample(1, True))
        self.assertEqual(runner.view(roi).size, (240, 90))
        phone.photo.assert_called_once_with()
        phone.can_crop = True
        phone.photo = Mock(side_effect=[Frame(Image.new("RGB", (100, 50)), 2, 3, "A", None),
                                       sample(3, True)])
        self.assertEqual(runner.view(roi).size, (240, 90))
        self.assertIn("roi", phone.photo.call_args_list[0].kwargs)
        self.assertEqual(phone.photo.call_count, 2)
        phone.send.assert_not_called()

    def test_chart_literals(self):
        html = (Path(__file__).resolve().parents[1]/"examples/screen-check.html").read_text(encoding="utf-8")
        for _, x, y, expected in PATCHES:
            self.assertIn(f'left:{x}%;top:{y}%">{expected}</div>', html)

    def test_unknown_is_not_a_pass(self):
        phone = Mock()
        phone.photo.side_effect = [sample(1, True), sample(2, False)]
        with TemporaryDirectory() as tmp:
            out = Path(tmp)/"new"
            rows = compare(phone, out, 1)
            self.assertEqual(len(list(out.glob("*.png"))), 10)
            self.assertEqual(summary(rows)["on"], dict(total=5, exact=0, unverified=5, failed=0))
            self.assertFalse(phone.send.called)

    def test_eyes_failure_and_exact_scoring(self):
        phone, eyes = Mock(), Mock()
        phone.photo.side_effect = [sample(1, True), sample(2, False)]
        eyes.check.side_effect = [Verdict(True, "ok")]*4+[Verdict(False, "service")]+[Verdict(False, "mismatch")]*5
        with TemporaryDirectory() as tmp:
            result = summary(compare(phone, Path(tmp)/"new", 1, eyes))
        self.assertEqual(result["on"], dict(total=5, exact=4, unverified=1, failed=0))
        self.assertEqual(result["off"]["failed"], 5)

    def test_stale_or_unsupported_rejected(self):
        for second in (sample(1, False), sample(2, False, "B"), sample(2, None)):
            phone = Mock()
            phone.photo.side_effect = [sample(1, True), second]
            with TemporaryDirectory() as tmp, self.assertRaises(Stop):
                compare(phone, Path(tmp)/"new", 1)
