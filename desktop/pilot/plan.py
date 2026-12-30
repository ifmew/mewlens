"""Validate the entire batch before opening a device connection."""
import re

from .screen import CursorGuide

SPEEDS = ("normal", "fast", "turbo")
_MODS = ("ctrl", "shift", "alt", "meta")
_KEYS = set(("enter esc escape backspace tab space capslock printscreen scrolllock pause "
             "insert home pageup delete end pagedown right arrowright left arrowleft "
             "down arrowdown up arrowup numlock menu").split()) | set(_MODS)
_KEYS.update(f"f{i}" for i in range(1, 13))
_AFTER = {"after", "after_kind", "timeout", "roi", "abort"}
_FIELDS = {
    "assert": {"target", "kind"},
    "wait": {"until", "kind", "change", "timeout", "roi", "abort"},
    "key": {"target", "kind", "key", "modifiers"} | _AFTER,
    "scroll": {"target", "ticks"} | _AFTER,
    "text": {"target", "text", "speed", "rows"},
    "calibrate": {"target"},
    "point": {"target", "x", "y"},
    "click": {"target", "hitbox"} | _AFTER,
}


def _require(test, index):
    if not test:
        raise ValueError(f"invalid step {index + 1}")


def _description(s):
    return type(s) is str and 0 < len(s) <= 512 and s.strip()


def validate(steps, size):
    if not isinstance(steps, list) or not 1 <= len(steps) <= 64:
        raise ValueError("supply 1 to 64 steps")
    CursorGuide(size, (0, 0))
    if size[0] * size[1] > 12_000_000:
        raise ValueError("screen too large")
    for i, step in enumerate(steps):
        _require(type(step) is dict and type(step.get("op")) is str, i)
        op = step["op"]
        _require(op in _FIELDS and not step.keys() - _FIELDS[op] - {"op"}, i)
        if op != "wait":
            _require(_description(step.get("target")), i)
        elif "until" in step:
            _require(_description(step["until"]), i)
        else:
            _require(step.get("change") is True and "kind" not in step, i)
        if op in ("key", "scroll", "click"):
            _require(_description(step.get("after")), i)
        for field in ("kind", "after_kind"):
            _require(step.get(field, "state") in ("state", "focus", "dialog", "ime", "control"), i)
        _require(type(step.get("change", False)) is bool, i)
        timeout = step.get("timeout", 60)
        _require(type(timeout) is int and 1 <= timeout <= 3600, i)
        if "abort" in step:
            _require(_description(step["abort"]), i)
        for field in ("roi", "hitbox"):
            if field not in step:
                continue
            box = step[field]
            _require(type(box) is list and len(box) == 4 and all(type(v) is int for v in box)
                     and 0 <= box[0] < box[2] <= size[0] and 0 <= box[1] < box[3] <= size[1], i)
            if field == "hitbox":
                _require(max(box[2]-box[0],box[3]-box[1]) <= 128, i)
        if op == "key":
            key, mods = step.get("key"), step.get("modifiers", [])
            _require(type(key) is str and key.isascii() and
                     (re.fullmatch(r"[ -~]", key) or key.lower() in _KEYS), i)
            _require(type(mods) is list and all(m in _MODS for m in mods)
                     and len(mods) == len(set(mods)), i)
        elif op == "text":
            _require(type(step.get("text")) is str and re.fullmatch(r"[ -~]{1,4096}", step["text"])
                     and step.get("speed", "normal") in SPEEDS, i)
            if "rows" in step:
                rows = step["rows"]
                _require(type(rows) is list and len(rows) == 5 and all(type(v) is int for v in rows), i)
                left, top, right, height, columns = rows
                _require(0 <= left < right <= size[0] and 12 <= height <= 256 and 8 <= columns <= 128
                         and right-left >= columns*5 and 0 <= top
                         and top+((len(step["text"])+columns-1)//columns+1)*height <= size[1], i)
                # Invisible spaces at wrap boundaries cannot be verified from pixels.
                _require(all(chunk.strip() == chunk for chunk in (
                    step["text"][k:k+columns] for k in range(0, len(step["text"]), columns)))
                    and all(step["text"][j] != " " for j in range(47, len(step["text"]), 48)), i)
        elif op == "scroll":
            _require(type(step.get("ticks")) is int and 1 <= abs(step["ticks"]) <= 127, i)
        elif op == "point":
            _require(all(type(step.get(k)) is int and 0 <= step[k] < n
                         for k, n in zip(("x", "y"), size)), i)
    return {"status": "valid", "steps": len(steps)}
