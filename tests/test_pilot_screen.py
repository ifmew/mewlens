"""Run from the repository root: python -B -m unittest discover -s tests -p test_pilot_screen.py"""
from io import BytesIO
import math
import unittest

from PIL import Image, ImageChops, ImageDraw

from desktop.pilot.screen import CursorGuide, Stability, calibrate_gain, locate_cursor, rectify


def camera_frame(image):
    encoded = BytesIO()
    image.save(encoded, "JPEG", quality=89)
    return Image.open(BytesIO(encoded.getvalue())).convert("RGB")


def page():
    board = Image.new("RGB", (360, 240), "white")
    draw = ImageDraw.Draw(board)
    for i in range(20):
        draw.text((10, i*12), "Result " + str(i) + "   ABCD 1234", fill="black")
    draw.rectangle((100, 40, 300, 135), outline="black", width=2)
    return board


def arrow():
    cursor = Image.new("RGBA", (19, 24))
    ImageDraw.Draw(cursor).polygon([(1, 1), (1, 19), (6, 14), (11, 23),
                                    (15, 21), (11, 13), (18, 13)],
                                   fill="white", outline="black", width=2)
    return cursor


class ProjectionTests(unittest.TestCase):
    def test_identity_and_roi(self):
        source = page()
        corners = [0, 0, 360, 0, 360, 240, 0, 240]
        self.assertEqual(rectify(source, corners).tobytes(), source.tobytes())
        roi = (60, 31, 229, 156)
        self.assertEqual(rectify(source, corners, roi=roi).tobytes(), source.crop(roi).tobytes())

    def test_trapezoid_center_is_diagonal_intersection_and_roi_agrees(self):
        # Top width is twice the bottom width. The projected centre is two thirds
        # down the trapezoid, not halfway down as in bilinear interpolation.
        corners = [(20, 20), (260, 20), (200, 200), (80, 200)]
        source = Image.new("RGB", (300, 220))
        draw = ImageDraw.Draw(source)
        draw.rectangle((135, 135, 145, 145), fill="white")
        for point, color in zip(corners, ["red", "blue", "yellow", "cyan"]):
            x, y = point
            draw.rectangle((x-10, y-10, x+10, y+10), fill=color)
        full = rectify(source, corners, size=(240, 180))
        self.assertEqual(full.getpixel((120, 90)), (255, 255, 255))
        output = [(0, 0), (239, 0), (239, 179), (0, 179)]
        for pixel, corner in zip(output, corners):
            self.assertEqual(full.getpixel(pixel), source.getpixel(corner))
        roi = (86, 51, 159, 165)
        part = rectify(source, corners, size=(240, 180), roi=roi)
        self.assertLessEqual(max(high for _, high in ImageChops.difference(full.crop(roi), part).getextrema()), 1)

    def test_invalid_geometry_fails_before_sampling(self):
        source = page()
        for corners in (None, [], [0, 0, 360, 0, 360, 240, 0, math.nan],
                        [0, 0, 360, 240, 0, 240, 360, 0], [0, 0, 0, 0, 360, 240, 0, 240],
                        [0, 0, 361, 0, 360, 240, 0, 240], [360, 0, 360, 240, 0, 240, 0, 0]):
            with self.subTest(corners=corners), self.assertRaises(ValueError):
                rectify(source, corners)
        for opts in (dict(size=(10000, 10000)), dict(roi=(2, 4, 7, 4)),
                     dict(roi=(0, 0, 361, 240)), dict(size=(30, -1))):
            with self.subTest(opts=opts), self.assertRaises(ValueError):
                rectify(source, [0, 0, 360, 0, 360, 240, 0, 240], **opts)


class StabilityTests(unittest.TestCase):
    def test_repeated_and_stale_frames_are_not_progress(self):
        watch = Stability()
        image = page()
        for frame, time, fresh in [(1, 0, True), (2, 80, True), (2, 190, False),
                                   (3, 80, False), (1, 10, False)]:
            result = watch.update(image, frame, time)
            self.assertEqual(result["fresh"], fresh)
            self.assertFalse(result["settled"])
        self.assertEqual(result["samples"], 2)
        self.assertTrue(watch.update(image, 4, 160)["settled"])
        self.assertFalse(watch.update(image, 4, 160)["settled"])
        with self.assertRaises(ValueError):
            watch.update(image.resize((160, 100)), 5, 300)

    def test_static_screen_with_small_offsets_and_jpeg_noise(self):
        watch = Stability()
        source = page()
        for n, offset in enumerate([(0, 0), (1, 0), (1, -1), (2, 1)]):
            frame = camera_frame(ImageChops.offset(source, *offset))
            result = watch.update(frame, n, n*100)
            self.assertFalse(result["change_detected"])
        self.assertTrue(result["settled"])

    def test_local_change_requires_quiet_and_reverting_cannot_succeed(self):
        watch = Stability((125, 55, 255, 120), require_change=True)
        frame = page()
        for n in range(3):
            ImageDraw.Draw(frame).rectangle((0, 0, n*40, 35), fill="blue")
            result = watch.update(frame, n, n*100)
            self.assertFalse(result["change_detected"])
            self.assertFalse(result["settled"])
        new = frame.copy()
        ImageDraw.Draw(new).rectangle((150, 60, 225, 110), fill="red")
        for n in range(3, 6):
            result = watch.update(new, n, n*100)
            self.assertTrue(result["change_detected"])
            self.assertEqual(result["settled"], n == 5)
        for n in range(6, 10):
            result = watch.update(frame, n, n*100)
            self.assertFalse(result["settled"])

    def test_no_early_settle_if_frames_arrive_too_fast(self):
        image = page()
        watch = Stability(samples=2, quiet_ms=50)
        for n in range(5):
            self.assertFalse(watch.update(image, n, 10*n)["settled"])
        self.assertTrue(watch.update(image, 5, 50)["settled"])

    def test_small_cumulative_changes_still_reset_quiet_timer(self):
        board = Image.new("L", (100, 100))
        watch = Stability(jitter=0)
        watch.update(board, 0, 0)
        for n in range(1, 6):
            ImageDraw.Draw(board).line((n, 5, n, 17), fill=255)
            self.assertFalse(watch.update(board, n, n*100)["settled"])


class CursorTests(unittest.TestCase):
    def test_calibration_requires_consistent_unclipped_axis_movements(self):
        turns = [((120, 80), (30, 0), (166, 80)), ((166, 80), (-30, 0), (122, 81)),
                 ((122, 81), (0, 32), (120, 145))]
        self.assertEqual(calibrate_gain((360, 240), turns), (1.5, 2))
        for bad in [turns[:2], turns + [((50, 30), (40, 0), (215, 30))],
                    turns + [((60, 30), (-40, 0), (0, 30))],
                    turns + [((60, 60), (14, 10), (80, 80))],
                    turns + [((110, 50), (0, -20), (110, 80))]]:
            with self.subTest(trials=bad), self.assertRaises(ValueError):
                calibrate_gain((360, 240), bad)

    def test_masked_template_on_jpeg_and_absolute_roi_hotspot(self):
        screen, mark = page(), arrow()
        screen.paste(mark, (185, 90), mark)
        frame = camera_frame(screen)
        for ref in [mark, frame.crop((185, 90, 204, 114))]:
            xy, quality = locate_cursor(frame, ref, roi=(140, 50, 250, 130), hotspot=(1, 1))
            self.assertEqual(xy, (186, 91))
            self.assertGreater(quality, .9)
        shifted = camera_frame(ImageChops.offset(screen, 2, -1))
        self.assertEqual(locate_cursor(shifted, mark)[0], (187, 89))

    def test_missing_flat_or_ambiguous_cursor(self):
        screen, mark = page(), arrow()
        self.assertEqual(locate_cursor(screen, mark), (None, 0))
        self.assertEqual(locate_cursor(screen, Image.new("L", (13, 24))), (None, 0))
        for pos in [(220, 150), (171, 61)]:
            screen.paste(mark, pos, mark)
        self.assertEqual(locate_cursor(screen, mark), (None, 0))
        self.assertEqual(locate_cursor(screen, mark, roi=(200, 130, 250, 200))[0], (220, 150))
        with self.assertRaises(ValueError):
            locate_cursor(screen, mark, hotspot=(0, 24))

    def test_cursor_survives_subpixel_resampling(self):
        mark = arrow()
        corners = [0, 0, 799, 0, 799, 479, 0, 479]
        for pos, color in [((374, 410), "white"), ((623, 349), "#674a90"),
                           ((399, 239), "white"), ((400, 240), "black")]:
            screen = Image.new("RGB", (800, 480), color)
            screen.paste(mark, pos, mark)
            xy, confidence = locate_cursor(rectify(screen, corners, screen.size), mark)
            with self.subTest(pos=pos, color=color):
                self.assertGreaterEqual(confidence, .82)
                self.assertLessEqual(math.dist(xy, pos), 1.5)
        screen.paste(mark, (51, 30), mark)
        self.assertEqual(locate_cursor(rectify(screen, corners, screen.size), mark), (None, 0))

    def test_visual_feedback_converges_without_click(self):
        point, goal = (26, 30), (257, 190)
        guide = CursorGuide((360, 240), goal, gain=(1.5, 1.5), tolerance=3)
        mark = arrow()
        for _ in range(9):
            screen = page()
            screen.paste(mark, point, mark)
            result = guide.step(*locate_cursor(camera_frame(screen), mark))
            if result["status"] != "move":
                break
            self.assertEqual(set(result), {"status", "dx", "dy"})
            point = (point[0]+round(result["dx"]*1.7), point[1]+round(result["dy"]*1.2))
        self.assertEqual(result["status"], "arrived")
        self.assertLessEqual(math.dist(point, goal), 3)

    def test_stops_latch_and_cannot_issue_more_moves(self):
        for pos, confidence, reason in [(None, 0, "low_confidence"), ((30, 30), .5, "low_confidence"),
                                         ((101, 60), 1, "outside"), ((0, 80), 1, "boundary"),
                                         ((50, 20), 1, "no_progress"), ((43, 49), 1, "unexpected_motion")]:
            with self.subTest(reason=reason):
                guide = CursorGuide((100, 100), (80, 74))
                self.assertEqual(guide.step((50, 20))["status"], "move")
                stop = guide.step(pos, confidence)
                self.assertEqual(stop, {"status": "stop", "reason": reason})
                self.assertEqual(guide.step((55, 26)), stop)
        with self.assertRaises(ValueError):
            CursorGuide((100, 100), (100, 20))
        guide = CursorGuide((100, 100), (80, 74), max_steps=1)
        guide.step((10, 10))
        self.assertEqual(guide.step((35, 35))["reason"], "step_limit")
