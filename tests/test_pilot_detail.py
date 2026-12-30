"""Fixed-size optical checks. No actual phone, screenshots or network."""
from dataclasses import replace
import unittest
from unittest.mock import Mock

from PIL import Image, ImageDraw, ImageFilter

from desktop.pilot.detail import compare_detail, edge_score
from desktop.pilot.phone import Frame, Phone, Stop
from desktop.pilot.runner import Runner
from desktop.pilot.screen import hover_cursor, locate_cursor, near_edge_corners


class DetailTests(unittest.TestCase):
    def setUp(self):
        picture = Image.new("L", (384, 96), 230)
        for x in range(12, 358, 16):
            ImageDraw.Draw(picture).rectangle((x, 18, x+5, 70), fill=100)
        self.size = picture.size
        self.roi = (0,0,*self.size)
        self.frame = Frame(picture, 10, 100, "a", [0,0,384,0,384,96,0,96], True, 1, 1)
        self.phone = Mock(address="local")
        self.sharper = replace(self.frame, frame_id=11, time_ms=110)
        self.last = replace(self.frame, frame_id=12, time_ms=120)

    def compare(self, *frames):
        self.phone.photo.side_effect = frames
        return compare_detail(self.phone, lambda f,r: f.image.crop(r), self.size, None, self.roi)

    def test_sharpest_focused_frame_and_fixed_geometry(self):
        blur = self.frame.image.filter(ImageFilter.GaussianBlur(1.25))
        self.assertLess(edge_score(blur), edge_score(self.frame.image))
        image, info = self.compare(replace(self.frame, image=blur), self.sharper, replace(self.last, image=blur))
        self.assertEqual(info["selected"], 11)
        self.assertEqual(image.tobytes(), self.frame.image.tobytes())
        self.assertEqual(self.phone.photo.call_args.kwargs["focus"], (960,540))
        self.phone.send.assert_not_called()
        self.assertEqual(edge_score(Image.new("L", (60,60))), 0)

    def test_refuse_focus_failure_content_or_camera_change(self):
        for args in [dict(guard="b"), dict(frame_id=10), dict(time_ms=100), dict(zoom=1.5), dict(preview_zoom=2)]:
            with self.assertRaisesRegex(Stop, "view_changed"):
                self.compare(self.frame, replace(self.sharper, **args))
        with self.assertRaisesRegex(Stop, "detail_changed"):
            self.compare(self.frame, replace(self.sharper, image=Image.new("L", self.size)))
        with self.assertRaisesRegex(Stop, "no_clear_detail"):
            self.compare(*(replace(f, focused=False) for f in [self.frame,self.sharper,self.last]))

    def test_zoom_focus_and_region_validation(self):
        for value in (True, 0, 2.1, float("nan"), "3"):
            with self.assertRaises(ValueError):
                Phone("192.168.1.1", zoom=value)
        phone = Phone("192.168.1.1", hd=True, zoom="auto")
        with self.assertRaises(ValueError):
            phone.photo(focus=(1920,34))
        with self.assertRaises(ValueError):
            compare_detail(self.phone, None, self.size, None, (1,1,5,6))
        self.phone.photo.assert_not_called()

    def test_near_edge_requires_four_borders_and_checks_old_calibration(self):
        photo = Image.new("L", (1920,1080), 20)
        corners = [(68,90), (1650,38), (1636,1075), (103,1021)]
        ImageDraw.Draw(photo).polygon(corners, fill=210)
        result = near_edge_corners(photo)
        self.assertIsNotNone(result)
        self.assertLessEqual(max(abs(a-b) for a,b in zip(result,sum(corners,()))), 3)
        fixed = Runner(self.phone, None, ".", size=(320,200), corners=corners)
        frame = replace(self.frame, image=photo, corners=None)
        self.assertEqual(fixed._rectify(frame).size, (320,200))
        old = Runner(self.phone, None, ".", corners=[180,140,1480,140,1480,930,180,930])
        for measured in (None, result):
            with self.assertRaisesRegex(Stop, "calibration_changed"):
                old._rectify(replace(frame, corners=measured))
        cropped = photo.crop((200,120,1700,990)).resize(photo.size)
        self.assertIsNone(near_edge_corners(cropped))
        self.assertIsNone(near_edge_corners(Image.new("L", (1920,1080), 220)))

    def test_faint_arrow_ambiguous_and_unrelated_hover_change(self):
        paper = Image.new("L", (160,100), 225)
        arrow = Image.new("L", (16,20), 225)
        ImageDraw.Draw(arrow).polygon([(2,2),(2,16),(6,12),(10,18),(12,16),(9,11),(14,11)], 172)
        screen = paper.copy()
        screen.paste(arrow, (40,40))
        self.assertEqual(locate_cursor(screen,arrow,hotspot=(2,2))[0], (42,42))
        self.assertEqual(hover_cursor(paper,screen,arrow,(2,2),(29,24,72,76)), (42,42))
        screen.paste(arrow, (70,40))
        self.assertIsNone(locate_cursor(screen,arrow)[0])
        self.assertIsNone(hover_cursor(paper,screen,arrow,(2,2),(29,24,92,76)))
