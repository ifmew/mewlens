"""Serve the trusted local preview page on loopback so browser microphone access works."""
import argparse
from http.client import HTTPConnection
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import ipaddress
import json
from pathlib import Path
import re
import webbrowser

ROOT = Path(__file__).resolve().parents[1]
PAGE = ROOT / "app/src/main/res/raw/preview.html"
PATH = r"/preview/[0-9a-f-]{36}/"


class IntercomPage(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def do_GET(self):
        self.route(False)

    def do_POST(self):
        self.route(True)

    def route(self, post):
        authority = "127.0.0.1:%s" % self.server.server_port
        origin = self.headers.get("Origin")
        if (self.headers.get("Host") != authority or
                (origin is not None or post) and origin != "http://" + authority or
                self.headers.get("Sec-Fetch-Site") == "cross-site"):
            return self.send_error(403)
        route = self.path
        if not post and re.fullmatch(PATH, route):
            # Never run scripts from the phone under the local microphone permission.
            data = PAGE.read_bytes()
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("X-Frame-Options", "DENY")
            self.send_header("Content-Security-Policy", "default-src 'self'; script-src 'unsafe-inline' blob:; style-src 'unsafe-inline'; worker-src blob:; frame-ancestors 'none'")
            self.send_header("Cache-Control", "no-store")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)
            return
        data = None
        headers = {}
        if post and re.fullmatch(PATH + "voice", route):
            size = self.headers.get("Content-Length", "")
            if not re.fullmatch(r"[0-9]{1,4}", size) or int(size) > 8000 or self.headers.get("Transfer-Encoding"):
                return self.send_error(400)
            data = self.rfile.read(int(size))
            headers["Content-Type"] = "application/octet-stream"
            for key in ("X-FieldLens-Voice", "X-Voice-Action", "X-Voice-Id"):
                headers[key] = self.headers.get(key, "")
        elif not post and route in ("/", "/preview/current"):
            headers["X-FieldLens-Preview"] = "reconnect"
        elif post or not re.fullmatch(PATH + r"live\.mjpg", route):
            return self.send_error(404)

        phone = HTTPConnection(self.server.phone, 47843, timeout=18)
        try:
            phone.request(self.command, "/preview/current" if route == "/" else route, data, headers)
            response = phone.getresponse()
            if route == "/":
                target = response.read(100).decode("ascii", "replace")
                if response.status != 200 or not re.fullmatch(PATH, target):
                    return self.send_error(503, "Open FieldLens and enable LAN MCP")
                self.send_response(302)
                self.send_header("Location", target)
            else:
                self.send_response(response.status)
                self.send_header("Content-Type", "application/octet-stream")
                self.send_header("X-Content-Type-Options", "nosniff")
                for key in ("X-FieldLens-Voice", "X-Voice-Id", "X-Voice-State"):
                    value = response.getheader(key)
                    if value and re.fullmatch("[a-z0-9-]{1,40}", value):
                        self.send_header(key, value)
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            if route != "/":
                while block := response.read1(65536):
                    self.wfile.write(block)
        except OSError:
            self.close_connection = True
        finally:
            phone.close()


def main():
    parser = argparse.ArgumentParser(description="小爪机对讲 · 仅本机可访问，退出即关闭")
    parser.add_argument("phone", nargs="?", help="手机局域网 IPv4 地址")
    parser.add_argument("--no-open", action="store_true")
    args = parser.parse_args()
    device = ROOT / ".local/phone-update/device.json"
    address = args.phone or (json.loads(device.read_text("utf-8-sig")).get("address", "").split(":")[0]
                             if device.is_file() else "")
    ip = ipaddress.IPv4Address(address or input("输入小爪机显示的手机 IP 地址 ").strip())
    if not any(ip in ipaddress.ip_network(n) for n in ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16")):
        parser.error("请使用 Wi-Fi的内网 IPv4 地址")
    with ThreadingHTTPServer(("127.0.0.1", 47844), IntercomPage) as server:
        server.phone = str(ip)
        url = "http://127.0.0.1:47844/"
        print("小爪机对讲", url, "手机", ip, "关闭窗口或按 Ctrl+C 退出", flush=True)
        if not args.no_open:
            webbrowser.open(url)
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            pass


if __name__ == "__main__":
    main()
