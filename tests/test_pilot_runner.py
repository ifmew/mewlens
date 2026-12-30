"""Regression tests for input boundaries, visual confirmation and crash recovery."""
from io import BytesIO
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from PIL import Image, ImageDraw

from desktop.pilot.eyes import Verdict
from desktop.pilot.jobs import Job, exclusive
from desktop.pilot.phone import Frame, Phone, Stop
from desktop.pilot.plan import validate
from desktop.pilot.runner import Runner


class Receiver:
    address = "192.168.10.44"
    size = (360, 220)

    def __init__(self):
        self.frame = 0
        self.serial = 0
        self.sent = []
        self.value = ""
        self.ready = True
        self.page = 0
        self.position = (96, 80)
        self.template = Image.new("RGBA", (19, 24))
        ImageDraw.Draw(self.template).polygon(
            [(1, 1), (1, 19), (6, 14), (11, 23), (15, 21), (11, 13), (18, 13)],
            fill="white", outline="black", width=2)
        self.after_send = self.before_frame = None

    def devices(self):
        return dict(camera=True, sharing=True, online=True, keyboard=self.ready, pointer=True,
                    text_speeds=["normal", "fast", "turbo"])

    def photo(self):
        self.frame += 1
        if self.before_frame:
            self.before_frame()
        screen = Image.new("RGB", self.size, "white" if self.page == 0 else "lightblue")
        x, y = self.position
        screen.paste(self.template, (x-1, y-1), self.template)
        return Frame(screen, self.frame, self.frame*100, f"phone/1/{self.serial}",
                     [0, 0, 360, 0, 360, 220, 0, 220])

    def send(self, params, guard):
        assert guard == f"phone/1/{self.serial}"
        self.serial += 1
        self.sent.append(params)
        if params["action"] == "text":
            self.value += params["text"]
        elif params["action"] == "move_pointer":
            x, y = self.position
            self.position = (x+2*params["dx"], y+params["dy"])
        else:
            self.page += 1
        if self.after_send:
            self.after_send()
        return f"phone/1/{self.serial}"


class Observer:
    def __init__(self, phone):
        self.phone, self.block, self.verified = phone, None, []

    def check(self, image, kind, target="", *, expected=None):
        if self.block:
            return Verdict(False, self.block)
        if kind == "text":
            if expected != self.phone.value:
                return Verdict(False, "mismatch")
            self.verified.append(expected)
        if target == "done" and not self.phone.page:
            return Verdict(False, "unconfirmed")
        return Verdict(True, "ok", (250, 150), "en")


TEXT = dict(op="text", target="Search", text="abc", speed="turbo")
ENTER = dict(op="key", target="Search", key="Enter", after="done")


class RunTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.directory = Path(tmp.name)
        self.phone = Receiver()
        self.eyes = Observer(self.phone)
        self.job = Job(self.directory, "one")
        sleep = patch("desktop.pilot.runner.time.sleep")
        sleep.start()
        self.addCleanup(sleep.stop)

    def runner(self):
        return Runner(self.phone, self.eyes, self.directory, size=self.phone.size,
                      template=self.phone.template, hotspot=(1, 1))

    def test_all_steps_valid_before_any_action(self):
        for item in (dict(TEXT, text="x"*4097), dict(TEXT, text="bad\n"), dict(TEXT, text="中文"),
                     dict(TEXT, speed="warp"), dict(ENTER, key="foo"), dict(ENTER, modifiers=["alt"]*2),
                     dict(ENTER, roi=[0, 0, 1, 221]), dict(ENTER, timeout=False), dict(ENTER, typo=1),
                     dict(op="scroll", ticks=0, target="page", after="done"),
                     dict(op="wait"), dict(op="point", x=360, y=85, target="page")):
            with self.assertRaises(ValueError):
                self.runner().run("one", [TEXT, item])
        self.assertEqual((self.phone.frame, self.phone.serial), (0, 0))
        with self.assertRaises(ValueError):
            validate([TEXT]*65, self.phone.size)
        with self.assertRaises(ValueError):
            Job(self.directory, "../escape")

    def test_long_text_checked_before_enter_and_idempotent(self):
        value = "Lens42! a? "*96
        steps = [dict(TEXT, text=value), ENTER, dict(op="assert", target="done")]
        result = self.runner().run("one", steps)
        self.assertEqual(result["status"], "completed", result)
        self.assertEqual(self.eyes.verified, [""] + [value[:i] for i in range(48, 1057, 48)] + [value])
        self.assertEqual(self.phone.value, value)
        self.assertEqual([s["action"] for s in self.phone.sent], ["text"]*22 + ["key"])
        self.assertTrue(all(s["speed"] == "turbo" for s in self.phone.sent[:-1]))
        self.assertNotIn("Lens42", self.job.path.read_text())
        self.assertEqual(self.runner().run("one", steps), result)
        self.assertEqual(self.phone.serial, 23)

    def test_cancel_uncertain_packet_and_confirm_visible_prefix_on_resume(self):
        steps = [dict(TEXT, text="0123456789"*10)]
        self.phone.after_send = self.job.cancel
        result = self.runner().run("one", steps)
        self.assertEqual((result["reason"], result["pending"]["end"]), ("cancelled", 48))
        self.assertEqual(self.runner().run("one", steps)["reason"], "resume_required")
        self.assertEqual(self.runner().run("one", [TEXT], resume=True)["reason"], "plan_changed")
        self.phone.after_send = None
        self.assertEqual(self.runner().run("one", steps, resume=True)["status"], "completed")
        self.assertEqual(self.phone.value, steps[0]["text"])
        self.assertEqual([len(p["text"]) for p in self.phone.sent], [48, 48, 4])

    def test_disconnect_after_verified_packet_resumes_only_tail(self):
        steps = [dict(TEXT, text="a"*75)]
        def broken():
            if self.phone.frame == 4:
                raise ConnectionResetError()
        self.phone.before_frame = broken
        result = self.runner().run("one", steps)
        self.assertEqual((result["status"], result["offset"]), ("paused", 48))
        self.phone.serial += 1
        self.assertEqual(self.runner().run("one", steps, resume=True)["status"], "completed")
        self.assertEqual([len(p["text"]) for p in self.phone.sent], [48, 27])

    def test_wrong_text_stops_and_limits_speed_without_automatic_replay(self):
        def drop_one():
            self.phone.value = self.phone.value[:-1]
        self.phone.after_send = drop_one
        result = self.runner().run("one", [TEXT, ENTER])
        self.assertEqual((result["reason"], result["speed_limit"]), ("mismatch", "fast"))
        self.assertEqual(self.runner().run("one", [TEXT, ENTER], resume=True)["status"], "review")
        self.assertEqual(self.phone.serial, 1)
        self.phone.value, self.phone.after_send = "", None
        self.runner().run("two", [TEXT])
        self.assertEqual(self.phone.sent[1]["speed"], "fast")

    def test_missing_enter_ack_never_replays(self):
        def lost():
            raise TimeoutError()
        self.phone.after_send = lost
        self.assertEqual(self.runner().run("one", [ENTER])["status"], "review")
        self.assertEqual(self.runner().run("one", [ENTER], resume=True)["reason"], "review_required")
        self.assertEqual(self.runner().run("one", [ENTER], resume=True,
                         confirm_after=True)["reason"], "no_acknowledged_action")
        self.assertEqual(self.phone.sent, [dict(action="key", key="Enter", modifiers=[])])

    def test_confirm_visible_result_after_ack_and_disconnect(self):
        def disconnect():
            if self.phone.serial:
                raise ConnectionResetError()
        steps = [ENTER, dict(op="assert", target="done")]
        self.phone.before_frame = disconnect
        result = self.runner().run("one", steps)
        self.assertTrue(result["pending"]["ack"])
        self.assertEqual(self.runner().run("one", steps, resume=True)["reason"], "review_required")
        self.phone.before_frame = None
        result = self.runner().run("one", steps, resume=True, confirm_after=True)
        self.assertEqual((result["status"], result["step"]), ("completed", 2))
        self.assertEqual(self.phone.serial, 1)

    def test_scroll_and_small_roi(self):
        steps = [dict(op="scroll", target="list", ticks=-3, after="done", roi=[20, 20, 80, 60])]
        self.assertEqual(self.runner().run("one", steps)["status"], "completed")
        self.assertEqual(self.phone.sent, [dict(action="scroll_pointer", ticks=-3)])

    def test_repeated_frame_id_is_rejected(self):
        def stuck():
            self.phone.frame = 1
        self.phone.before_frame = stuck
        result = self.runner().run("one", [TEXT])
        self.assertEqual(result["reason"], "stale_frame")
        self.assertFalse(self.phone.sent)

    def test_unavailable_keyboard_chinese_or_missing_focus_send_nothing(self):
        for reason in ("ime", "focus", "incomplete", "service"):
            self.eyes.block = reason
            self.assertEqual(self.runner().run(reason, [TEXT])["reason"], reason)
        self.phone.ready = False
        self.assertEqual(self.runner().run("one", [TEXT])["reason"], "device_not_ready")
        self.assertFalse(self.phone.sent)

    def test_interleaved_input_or_changed_scene(self):
        def intervene():
            if self.phone.frame == 2:
                self.phone.serial += 1
            if self.phone.frame == 4:
                self.phone.page = 1
        self.phone.before_frame = intervene
        self.assertEqual(self.runner().run("one", [TEXT])["reason"], "intervening_input")
        self.assertEqual(self.runner().run("two", [TEXT])["reason"], "scene_changed")
        self.assertFalse(self.phone.sent)

    def test_timeout_and_unexpected_dialog(self):
        with patch("desktop.pilot.runner.time.monotonic", side_effect=range(10)):
            result = self.runner().run("one", [dict(op="wait", until="done", timeout=5), ENTER])
        self.assertEqual(result["reason"], "timeout")
        result = self.runner().run("two", [dict(op="wait", until="done", abort="Error"), ENTER])
        self.assertEqual(result["reason"], "unexpected_dialog")
        self.assertFalse(self.phone.sent)

    def test_exclusive_writer(self):
        with exclusive(self.directory):
            self.assertEqual(self.runner().run("one", [TEXT])["reason"], "controller_busy")
        self.assertFalse(self.phone.sent)

    def test_self_calibration_closed_loop_and_click(self):
        result = self.runner().run("one", [
            dict(op="calibrate", target="window"), dict(op="point", target="window", x=180, y=130),
            dict(op="click", target="details", after="done")])
        self.assertEqual(result["status"], "completed", result)
        self.assertEqual(result["gain"], [2, 1])
        self.assertEqual(self.phone.sent[-1]["action"], "click_pointer")
        self.assertLessEqual(abs(self.phone.position[0]-250), 4)
        self.assertLessEqual(abs(self.phone.position[1]-150), 4)

    def test_no_cursor_no_click(self):
        self.phone.position = (-25, -25)
        result = self.runner().run("one", [dict(op="click", target="details", after="done")])
        self.assertEqual(result["reason"], "cursor_missing")
        self.assertFalse(self.phone.sent)

    def test_view_region(self):
        self.assertEqual(self.runner().view([35, 15, 285, 170]).size, (250, 155))
        self.assertFalse(self.phone.sent)


class PhoneTests(unittest.TestCase):
    def test_no_external_destination(self):
        for address in ("example.com", "127.0.0.1", "192.168.1.7:47843", "1.1.1.1", "169.254.169.254", "100.68.1.2"):
            with self.assertRaises(ValueError):
                Phone(address)
        self.assertEqual(Phone("192.168.1.2").address, "192.168.1.2")

    def test_photo_and_guarded_event(self):
        import base64
        jpeg = BytesIO()
        Image.new("RGB", (90, 60)).save(jpeg, "JPEG")
        phone = Phone("192.168.1.5")
        guard = "00000000-0000-0000-0000-000000000001/4/23"
        metadata = dict(frame_id=5, time_ms=120, input_guard=guard)
        photo = dict(content=[dict(mimeType="image/jpeg", data=base64.b64encode(jpeg.getvalue()))],
                     structuredContent=metadata)
        ack = dict(state="sent", source="agent", type="key", action_id=24, buttons=0)
        with patch.object(phone, "_call", side_effect=[photo, dict(structuredContent=ack),
                          dict(structuredContent={**ack, "action_id": 25})]) as call:
            frame = phone.photo()
            self.assertEqual((frame.guard, frame.image.size), (guard, (90, 60)))
            key = dict(action="key", key="Tab")
            self.assertEqual(phone.send(key, guard), guard[:-1]+"4")
            call.assert_called_with("act_and_observe", device_id="phone", detail="none",
                                    input_guard=guard, **key)
            with self.assertRaises(Stop):
                phone.send(key, guard)

    def test_http_error_no_retry_or_redirect(self):
        phone = Phone("10.0.0.7")
        with patch("desktop.pilot.phone.http.client.HTTPConnection") as connection:
            transport = connection.return_value
            transport.getresponse.return_value.status = 302
            with self.assertRaises(Stop):
                phone.send({"action": "text", "text": "abc"}, "test/1/1")
            transport.request.assert_called_once()
            transport.close.assert_called_once()
