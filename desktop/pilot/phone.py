"""Direct, bounded LAN MCP client. No proxy, redirects or retries on input."""
import base64
from dataclasses import dataclass
import http.client
from io import BytesIO
import ipaddress
import itertools
import json
import re

from PIL import Image

from .screen import _box, near_edge_corners


@dataclass(frozen=True)
class Frame:
    image: Image.Image
    frame_id: int
    time_ms: int
    guard: str
    corners: list | None
    focused: bool | None = None
    zoom: float | None = None
    preview_zoom: float | None = None
    near_edge: bool = False
    screen_detail: bool | None = None
    focus_mode: str | None = None
    focus_samples: int | None = None
    crop: tuple | None = None
    full_size: tuple | None = None


class Stop(Exception):
    """A short reason code safe to display or persist."""


class Phone:
    def __init__(self, address, *, hd=False, zoom=None):
        ip = ipaddress.IPv4Address(address)
        if not any(ip in ipaddress.ip_network(net) for net in
                   ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16")):
            raise ValueError("use the phone's private Wi-Fi IPv4 address")
        self.address = str(ip)
        self.hd = hd
        self.can_crop = False
        if zoom is not None and zoom != "auto" and not (type(zoom) in (int, float) and 1 <= zoom <= 2):
            raise ValueError("zoom must be auto or 1 to 2")
        self.zoom = zoom
        self.ids = itertools.count(1)

    def _rpc(self, method, params):
        ident = next(self.ids)
        body = json.dumps(dict(jsonrpc="2.0", id=ident, method=method, params=params)).encode()
        conn = http.client.HTTPConnection(self.address, 47843, timeout=20)
        limit = 12 * 1024 * 1024
        try:
            conn.request("POST", "/mcp", body, {"Content-Type": "application/json",
                         "Accept": "application/json, text/event-stream",
                         "MCP-Protocol-Version": "2025-03-26"})
            response = conn.getresponse()
            if response.status != 200:
                raise Stop("phone_http")
            data = response.read(limit + 1)
            if len(data) > limit:
                raise Stop("phone_size")
            reply = json.loads(data)
            if reply.get("id") != ident or reply.get("jsonrpc") != "2.0" or "error" in reply:
                raise Stop("phone_protocol")
            result = reply["result"]
            if result.get("isError"):
                raise Stop("phone_rejected")
            return result
        finally:
            conn.close()

    def _call(self, name, **args):
        return self._rpc("tools/call", dict(name=name, arguments=args))

    def devices(self):
        hello = self._rpc("initialize", dict(protocolVersion="2025-03-26", capabilities={},
                          clientInfo=dict(name="field-lens-pilot", version="0.13.3")))
        if hello["serverInfo"]["name"] != "FieldLens LAN":
            raise Stop("wrong_server")
        tools = self._rpc("tools/list", {})["tools"]
        self.can_crop = any(t["name"] == "take_photo" and
                            "roi" in t["inputSchema"]["properties"] for t in tools)
        if not any(t["name"] == "act_and_observe" and
                   "input_guard" in t["inputSchema"]["properties"] for t in tools):
            raise Stop("upgrade_phone")
        phone, = json.loads(self._call("devices")["content"][0]["text"])
        if phone.get("device_id") != "phone":
            raise Stop("wrong_device")
        return phone

    def photo(self, *, focus=None, screen_detail=None, roi=None):
        options = {"hd": True} if self.hd else {}
        if roi is not None:
            options.update(roi=list(_box((1920, 1080), roi)), hd=True)
        if screen_detail is not None:
            if type(screen_detail) is not bool:
                raise ValueError("screen_detail must be a boolean")
            options["screen_detail"] = screen_detail
        if self.zoom is not None:
            options["zoom"] = self.zoom
        if focus is not None:
            x, y = focus
            if type(x) is not int or type(y) is not int or not (0 <= x < 1920 and 0 <= y < 1080):
                raise ValueError("focus outside 1920x1080")
            options.update(focus_x=x, focus_y=y)
        result = self._call("take_photo", device_id="phone", **options)
        info, part = result["structuredContent"], result["content"][0]
        if (part.get("mimeType") != "image/jpeg" or
                not re.fullmatch(r"[0-9a-f-]{36}/-?[0-9]+/[0-9]+", info.get("input_guard", "")) or
                any(type(info[k]) is not int or info[k] < 0 for k in ("frame_id", "time_ms"))):
            raise Stop("invalid_frame")
        buf = BytesIO(base64.b64decode(part["data"], validate=True))
        with Image.open(buf, formats=("JPEG",)) as image:
            if image.width * image.height > 12_000_000:
                raise Stop("frame_size")
            if (info.get("width", image.width), info.get("height", image.height)) != image.size:
                raise Stop("frame_dimensions")
            if focus is not None and (info.get("focus_x"), info.get("focus_y")) != (x, y):
                raise Stop("focus_unsupported")
            if self.zoom is not None and "zoom" not in info:
                raise Stop("zoom_unsupported")
            corners = info.get("screen_corners")
            crop = full_size = None
            recovered = False
            if roi is not None:
                full_size = info.get("full_width"), info.get("full_height")
                if full_size not in ((1920, 1080), (3840, 2160)):
                    raise Stop("invalid_crop")
                scale = full_size[0] // 1920
                crop = tuple(n * scale for n in roi)
                if (info.get("roi") != list(roi) or info.get("crop") != list(crop) or
                        image.size != (crop[2]-crop[0], crop[3]-crop[1])):
                    raise Stop("invalid_crop")
                corners = info.get("full_screen_corners")
            elif "crop" in info:
                raise Stop("unexpected_crop")
            elif corners is None and info.get("zoom") == info.get("preview_zoom") == 1:
                corners = near_edge_corners(image)
                recovered = corners is not None
            return Frame(image.convert("RGB"), info["frame_id"], info["time_ms"],
                         info["input_guard"], corners, info.get("focused"), info.get("zoom"),
                         info.get("preview_zoom"), recovered, info.get("screen_detail"),
                         info.get("focus_mode"), info.get("focus_samples"), crop, full_size)

    def send(self, params, guard):
        base, serial = guard.rsplit("/", 1)
        action = int(serial) + 1
        event = self._call("act_and_observe", device_id="phone", detail="none",
                           input_guard=guard, **params)["structuredContent"]
        if (event.get("source") != "agent" or event.get("state") != "sent" or
                event.get("type") != params["action"].removesuffix("_pointer") or
                event.get("action_id") != action or event.get("buttons") != 0):
            raise Stop("uncertain_input")
        return f"{base}/{action}"
