"""Verified optical batches. No shell, DOM access or arbitrary model actions."""
from dataclasses import replace
from hashlib import sha256
from http.client import HTTPException
import json
import math
from pathlib import Path
import time

from PIL import ImageOps
from .detail import compare_detail

from .jobs import Job, atomic, digest, exclusive
from .phone import Stop
from .plan import SPEEDS, validate
from .screen import CursorGuide, Stability, calibrate_gain, hover_cursor, locate_cursor, photo_box, rectify, supports_fixed


class Runner:
    def __init__(self, phone, eyes, directory, *, size=(1920, 1080), corners=None,
                 template=None, hotspot=(0, 0), gain=(1, 1)):
        self.phone, self.eyes, self.directory = phone, eyes, Path(directory)
        self.size, self.corners, self.template = tuple(size), corners, template
        self.hotspot, self.gain = tuple(hotspot), tuple(gain)
        CursorGuide(self.size, (0, 0), gain=self.gain)
        self.limit = self.directory / ("speed-" + digest(phone.address)[:16] + ".json")

    def _ready(self, steps):
        info = self.phone.devices()
        needs = {"online", "camera", "sharing"}
        for s in steps:
            if s["op"] in ("key", "text"):
                needs.add("keyboard")
            if s["op"] in ("calibrate", "click", "point", "scroll"):
                needs.add("pointer")
            if s["op"] == "text" and s.get("speed", "normal") not in info.get("text_speeds", ["normal"]):
                raise Stop("unsupported_speed")
        if any(info.get(n) is not True for n in needs):
            raise Stop("device_not_ready")
        return info

    def _rectify(self, frame, roi=None):
        corners = self.corners if self.corners is not None else frame.corners
        if corners is None:
            raise Stop("screen_missing")
        if self.corners is not None and frame.corners is None and not supports_fixed(frame.image, corners):
            raise Stop("calibration_changed")
        if self.corners is not None and frame.corners is not None:
            fixed = corners if len(corners)==8 else [v for xy in corners for v in xy]
            measured = frame.corners if len(frame.corners)==8 else [v for xy in frame.corners for v in xy]
            offsets = [abs(a-b)/frame.image.size[i%2] for i,(a,b) in enumerate(zip(fixed, measured))]
            # A black title bar can shift only the top edge. Disagreement
            # around the rest of the screen invalidates fixed calibration.
            if len(offsets)!=8 or sum(v>.025 for v in offsets)>=3 or max(offsets)>.085:
                raise Stop("calibration_changed")
        return rectify(frame.image, corners, self.size, roi, crop=frame.crop, full_size=frame.full_size)

    def view(self, roi=None, *, raw=False, focus=None, best=False):
        info = self._ready([])
        if best:
            if raw or focus is not None:
                raise ValueError("use best with a screen ROI only")
            image, self.view_info = compare_detail(self.phone, self._rectify, self.size, self.corners, roi)
            return image
        if (roi is not None and not raw and focus is None and self.corners is None
                and getattr(self.phone, "can_crop", False) and self.phone.zoom is None
                and info.get("screen_corners") is not None):
            box = photo_box(info["screen_corners"], self.size, roi)
            frame = self.phone.photo(roi=box)
            if frame.corners is not None:
                try:
                    image = self._rectify(frame, roi)
                except ValueError:
                    pass  # Framing changed during capture. Reacquire the full field once.
                else:
                    self.view_info = dict(zoom=frame.zoom, preview_zoom=frame.preview_zoom,
                                          focused=frame.focused, photo_size=frame.image.size,
                                          near_edge=False, crop=frame.crop, full_size=frame.full_size)
                    return image
        frame = self.phone.photo() if focus is None else self.phone.photo(focus=focus)
        self.view_info = dict(zoom=frame.zoom, preview_zoom=frame.preview_zoom,
                              focused=frame.focused, photo_size=frame.image.size, near_edge=frame.near_edge)
        return frame.image if raw else self._rectify(frame, roi)

    def _save(self, **changes):
        self.data.update(changes)
        atomic(self.job.path, self.data)

    def _check_cancel(self):
        if self.job.cancelled.exists():
            raise Stop("cancelled")

    def _photo(self):
        self._check_cancel()
        frame = self.phone.photo()
        self.data["frames"] += 1
        if self.guard is not None and frame.guard != self.guard:
            raise Stop("intervening_input")
        if self.frame and (frame.frame_id <= self.frame.frame_id or frame.time_ms <= self.frame.time_ms):
            raise Stop("stale_frame")
        self.guard = frame.guard
        self.frame = replace(frame, image=self._rectify(frame))
        return self.frame

    def _observe(self, kind, target, expected=None, *, image=None):
        self._check_cancel()
        self.data["checks"] += 1
        verdict = self.eyes.check(self.frame.image if image is None else image, kind, target, expected=expected)
        self._check_cancel()
        return verdict

    def _require(self, kind, target, expected=None):
        verdict = self._observe(kind, target, expected)
        if not verdict.ok:
            raise Stop(verdict.reason)
        return verdict

    def _send(self, params, pending):
        # The perception call can take seconds. Refuse a visibly different page
        # before dispatch, then have the phone compare the guard atomically.
        watch = Stability(samples=2, quiet_ms=0)
        check_cursor = params["action"] in ("click_pointer", "move_pointer")
        before = self._cursor() if check_cursor else None
        self._update(watch, self.frame)
        if self._update(watch, self._photo())["change_detected"]:
            raise Stop("scene_changed")
        if check_cursor and math.dist(before, self._cursor()) > 2:
            raise Stop("cursor_changed")
        if params["action"] == "text" and getattr(self.eyes, "ime_roi", None):
            self._require("ime", "")
        self._check_cancel()
        self._save(pending=pending, actions=self.data["actions"] + 1)
        self.guard = self.phone.send(params, self.guard)
        if pending["op"] in ("key", "click", "scroll"):
            self._save(pending={**pending, "ack": True})
        time.sleep(.12)

    @staticmethod
    def _update(watch, frame):
        return watch.update(frame.image, frame.frame_id, frame.time_ms)

    def _wait(self, s, *, after=False, confirming=False):
        until = s.get("after" if after else "until")
        kind = s.get("after_kind" if after else "kind", "state")
        watch = Stability(s.get("roi"))
        require_change = (after and not confirming) or s.get("change", False)
        self._update(watch, self.frame)
        deadline = time.monotonic() + s.get("timeout", 60)
        while time.monotonic() < deadline:
            time.sleep(.10)
            observed = self._update(watch, self._photo())
            if not observed["settled"]:
                continue
            if "abort" in s:
                forbidden = self._observe("dialog", s["abort"])
                if forbidden.ok:
                    raise Stop("unexpected_dialog")
                if forbidden.reason != "unconfirmed":
                    raise Stop(forbidden.reason)
            if require_change and not observed["change_detected"]:
                continue
            if until:
                verdict = self._observe(kind, until)
                if not verdict.ok:
                    if verdict.reason != "unconfirmed":
                        raise Stop(verdict.reason)
                    time.sleep(.25)
                    continue
            if time.monotonic() <= deadline:
                return
        raise Stop("timeout")

    def _text_verdict(self, s, end):
        value = s["text"][:end]
        if not end or "rows" not in s:
            return self._observe("text", s["target"], value)
        # Only for a fixed, fully visible editor. The original, uncropped frame
        # must still establish focus and IME independently on every readback.
        field = self._require("focus", s["target"])
        left, top, right, height, columns = s["rows"]
        image = self.frame.image
        for start in range(0, end, columns):
            y = top + (start // columns) * height
            row = image.crop((left, y, right, y+height))
            expected = value[start:start+columns]
            signature = (expected, sha256(row.tobytes()).digest())
            if self.verified_rows.get(start) == signature:
                continue
            # Preserve glyphs while avoiding an excessively thin model input.
            padding = max(height, (row.width//5 - height)//2)
            band = ImageOps.expand(row, border=(height, padding), fill=row.getpixel((0, 0)))
            verdict = self._observe("line", "完整的一行编辑区文字", expected, image=band)
            if not verdict.ok:
                return verdict
            self.verified_rows[start] = signature
        # Require a blank line beneath the last occupied row. An automatic
        # line wrap can leave a thin insertion caret at the left margin.
        margin = 3 if end % columns == 0 else 0
        spare = image.crop((left+margin, y+height, right, y+2*height))
        if any(hi - lo >= 40 for lo, hi in spare.getextrema()):
            raise Stop("row_overflow")
        return field

    def _readback(self, s, end):
        verdict = self._text_verdict(s, end)
        if not verdict.ok:
            if verdict.reason == "mismatch" and self.data["pending"]:
                # Lower the ceiling for future packets, never repair by retyping.
                slower = SPEEDS[max(0, SPEEDS.index(self.data["speed"]) - 1)]
                atomic(self.limit, slower)
                self.data["speed_limit"] = slower
            raise Stop(verdict.reason)
        self._save(offset=end, pending=None)

    def _type(self, s):
        # The first check requires an empty, editable, English input. The last
        # verified prefix of a resumed task must still be there in full.
        self._readback(s, self.data["offset"])
        speed = s.get("speed", "normal")
        if self.limit.exists():
            limit = json.loads(self.limit.read_text(encoding="utf-8"))
            speed = min(speed, limit, key=SPEEDS.index)
        self.data["speed"] = speed
        value = s["text"]
        while self.data["offset"] < len(value):
            start = self.data["offset"]
            chunk = value[start:start+48]
            end = start + len(chunk)
            self._send(dict(action="text", text=chunk, speed=speed), dict(op="text", end=end))
            self._photo()
            self._readback(s, end)

    def _cursor(self):
        point, score = locate_cursor(self.frame.image, self.template, hotspot=self.hotspot)
        if point is None and self.hover is not None:
            baseline, box = self.hover
            point = hover_cursor(baseline, self.frame.image, self.template, self.hotspot, box)
            if point is not None:
                return point
        if point is None or score < .82:
            raise Stop("cursor_missing")
        return point

    def _move(self, dx, dy):
        self._send(dict(action="move_pointer", dx=dx, dy=dy), dict(op="move"))
        self._photo()
        point = self._cursor()
        self._save(pending=None)
        return point

    def _calibrate(self, s):
        self._require("state", s["target"])
        before = self._cursor()
        trials = []
        for axis in range(2):
            delta = [0, 0]
            delta[axis] = 24 if before[axis] < self.size[axis] / 2 else -24
            after = self._move(*delta)
            trials.append((before, delta, after))
            before = after
        self._save(gain=calibrate_gain(self.size, trials))

    def _aim(self, s):
        click = s["op"] == "click"
        observed = self._require("control" if click else "state", s["target"])
        target = observed.point if click else (s["x"], s["y"])
        guide = CursorGuide(self.size, target, gain=self.data.get("gain", self.gain))
        point = self._cursor()
        box = s.get("hitbox")
        def inside(p):
            return box and box[0] <= p[0] < box[2] and box[1] <= p[1] < box[3]
        if box:
            if not inside(target):
                raise Stop("control_outside_hitbox")
            w,h = self.template.size
            if not (box[0]-2*w < point[0] < box[2]+2*w and box[1]-2*h < point[1] < box[3]+2*h):
                self.hover = self.frame.image, box
        while True:
            if inside(point):
                break
            step = guide.step(point)
            if step["status"] == "stop":
                raise Stop(step["reason"])
            if step["status"] == "arrived":
                break
            point = self._move(step["dx"], step["dy"])
            if self.hover is not None and not inside(point):
                w,h = self.template.size
                if box[0]-w <= point[0] <= box[2]+w and box[1]-h <= point[1] <= box[3]+h:
                    self.hover = None
        if click:
            # Hover can open a menu, hide the control, or move it elsewhere.
            updated = self._require("control", s["target"])
            if box and not (inside(point) and inside(updated.point) and math.dist(updated.point,target)<=4):
                raise Stop("control_moved")
            if not box and math.dist(updated.point, point) > 4:
                raise Stop("control_moved")

    def _step(self, s):
        self.hover = None
        op = s["op"]
        if op == "wait":
            return self._wait(s)
        if op == "assert":
            return self._require(s.get("kind", "state"), s["target"])
        if op == "calibrate":
            return self._calibrate(s)
        if op == "text":
            return self._type(s)
        if op in ("point", "click"):
            self._aim(s)
            if op == "point":
                return
            params = dict(action="click_pointer", button="left")
        else:
            self._require(s.get("kind", "state"), s["target"])
            if op == "scroll":
                params = dict(action="scroll_pointer", ticks=s["ticks"])
            else:
                if self.data["step"] and self.steps[self.data["step"]-1]["op"] == "text":
                    previous = self.steps[self.data["step"]-1]
                    verdict = self._text_verdict(previous, len(previous["text"]))
                    if not verdict.ok:
                        raise Stop(verdict.reason)
                params = dict(action="key", key=s["key"], modifiers=s.get("modifiers", []))
        self._send(params, dict(op=op))
        self._wait(s, after=True)

    def _execute(self, confirm_after):
        start = self.data["step"]
        pending = self.data["pending"]
        acknowledged = pending and pending.get("ack") and pending["op"] in ("key", "click", "scroll")
        if confirm_after and not acknowledged:
            raise Stop("no_acknowledged_action")
        if pending and pending["op"] != "text" and not confirm_after:
            raise Stop("review_required")
        self._ready(self.steps[start:])
        self.verified_rows = {}
        self.frame = self.guard = None
        for index in range(start, len(self.steps)):
            s = self.steps[index]
            self._photo()
            if self.data["pending"] and confirm_after:
                # Explicit human reconciliation of an acknowledged action whose
                # observation failed. Never replay it, even when the check fails.
                self._wait(s, after=True, confirming=True)
                self._save(step=index+1, offset=0, pending=None)
                confirm_after = False
                continue
            if self.data["pending"]:
                # Ambiguous text is recoverable only when the entire new prefix
                # is actually visible. Never infer that nothing was sent.
                self._readback(s, self.data["pending"]["end"])
            self._step(s)
            self._save(step=index+1, offset=0, pending=None)

    def run(self, job, steps, *, resume=False, confirm_after=False):
        if confirm_after and not resume:
            raise ValueError("confirm_after requires resume")
        validate(steps, self.size)
        if any(s["op"] in ("calibrate", "point", "click") for s in steps):
            if self.template is None:
                raise ValueError("a cursor template is required")
            if (max(self.template.size) > 128 or len(self.hotspot) != 2 or
                    not all(type(x) is int and 0 <= x < n
                            for x, n in zip(self.hotspot, self.template.size))):
                raise ValueError("invalid cursor template or hotspot")
        template = None if self.template is None else [
            self.template.size, sha256(self.template.convert("RGBA").tobytes()).hexdigest()]
        plan = digest([1, self.phone.address, steps, self.size, self.corners, template, self.hotspot,
                       self.gain, getattr(self.eyes, "model", None), getattr(self.eyes, "ime_roi", None),
                       getattr(self.phone, "hd", False), getattr(self.phone, "zoom", None)])
        record = Job(self.directory, job)
        try:
            with exclusive(self.directory):
                self.job, self.steps = record, steps
                self.data = record.start(plan, resume)
                if self.data["status"] == "completed":
                    return record.status()
                try:
                    self._execute(confirm_after)
                except Stop as error:
                    reason = str(error)
                except (OSError, HTTPException):
                    reason = "connection_or_disk"
                except (ValueError, TypeError, KeyError, IndexError, AttributeError):
                    reason = "invalid_observation"
                except KeyboardInterrupt:
                    reason = "cancelled"
                else:
                    self._save(status="completed")
                    return record.status()
                status = "review" if self.data["pending"] else (
                    "cancelled" if reason == "cancelled" else "paused")
                self._save(status=status, reason=reason)
                return record.status()
        except Stop as error:
            return {"status": "refused", "reason": str(error)}
