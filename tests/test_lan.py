"""Desktop transport tests. Run from the project root with python -B -m unittest discover -s tests."""
from pathlib import Path
import socket
import ssl
import unittest
from tempfile import TemporaryDirectory
from unittest.mock import MagicMock, patch
from desktop import lab


class LanTests(unittest.TestCase):
    def test_direct_enroll_reuse_and_reject_changed_phone(self):
        with TemporaryDirectory() as root, patch.object(lab.ssl, "SSLContext") as context, \
             patch.object(lab, "open_direct") as connect, \
             patch.object(lab, "local_entry", side_effect=AssertionError("unexpected PIN")):
            store = Path(root)
            peer = context.return_value.wrap_socket.return_value
            peer.getpeercert.return_value = b"phone-a"
            line = peer.makefile.return_value.__enter__.return_value.readline
            for step, address in enumerate(("192.168.0.81", "")):
                line.side_effect = [b"READY\n", b"ERROR TOPRIGHT\n"]
                with self.assertRaisesRegex(lab.LabError, "右上"):
                    lab.via_direct(address, store/str(step), lab.ask_agent, 15, store)
                self.assertEqual((store / "phone.der").read_bytes(), b"phone-a")
                self.assertEqual([c.args[0] for c in peer.sendall.call_args_list],
                                 [b"LENS3\n", b"LOOK\n"])
                peer.sendall.reset_mock()
            connect.assert_called_with("192.168.0.81", 15)
            context.return_value.load_verify_locations.assert_called_with(cadata=b"phone-a")
            peer.getpeercert.return_value = b"phone-b"
            with self.assertRaisesRegex(lab.LabError, "证书不匹配"):
                lab.via_direct("", store/"changed", lab.ask_agent, 0, store)
            peer.sendall.assert_not_called()
            self.assertEqual((store / "phone.der").read_bytes(), b"phone-a")

    def test_direct_never_enrolls_or_falls_back_on_failure(self):
        with TemporaryDirectory() as root, patch.object(lab.ssl, "SSLContext") as context, \
             patch.object(lab, "open_direct") as connect, \
             patch.object(lab, "via_wifi", side_effect=AssertionError("unexpected PIN fallback")):
            store = Path(root)
            wrap = context.return_value.wrap_socket
            peer = wrap.return_value
            peer.getpeercert.return_value = b"untrusted"
            peer.makefile.return_value.__enter__.return_value.readline.return_value = b"ERROR TLS\n"
            with self.assertRaises(lab.LabError):
                lab.via_direct("192.168.0.81", store/"refused", lab.ask_agent, 30, store)
            peer.sendall.assert_called_once_with(b"LENS3\n")
            wrap.side_effect = ssl.SSLError("failure")
            with self.assertRaises(lab.LabError):
                lab.via_direct("192.168.0.81", store/"failed", lab.ask_agent, 30, store)
            self.assertFalse((store/"phone.der").exists())
            self.assertFalse((store/"phone-ip.txt").exists())
            self.assertEqual(connect.call_count, 2)

    def test_wait_only_retries_before_connection(self):
        with patch.object(lab.time, "sleep"), patch.object(socket, "create_connection") as connect:
            conn = object()
            connect.side_effect = [ConnectionRefusedError(), conn]
            self.assertIs(lab.open_direct("192.168.0.81", 15), conn)
            self.assertEqual(connect.call_count, 2)
            connect.side_effect = TimeoutError()
            with self.assertRaises(lab.LabError):
                lab.open_direct("192.168.0.81", 15)
            self.assertEqual(connect.call_count, 3)

    def test_private_ipv4_only(self):
        for ip in ("10.0.2.16", "172.31.0.4", "192.168.0.81"):
            self.assertEqual(lab.phone_address(" " + ip + " "), ip)
        for ip in ("localhost", "127.0.0.1", "::1", "192.168.10.5:47261", "0.0.0.0", "192.0.2.1",
                   "169.254.1.2", "172.32.1.1", "239.0.0.4", "10.44.5", "example.org", ""):
            with self.assertRaises(lab.LabError):
                lab.phone_address(ip)

    def test_cancel_sends_no_pin(self):
        peer = MagicMock()
        peer.getpeercert.return_value = b"abc"
        self.assertEqual(lab.check_string(peer), "BA78 16BF 8F01 CFEA")
        with patch.object(lab, "local_entry", side_effect=lab.LabError("cancel")) as ask:
            with self.assertRaises(lab.LabError):
                lab.run_wifi(peer, Path("unused"), lab.ask_agent, True)
            self.assertIn("BA78 16BF 8F01 CFEA", ask.call_args.args[0])
        peer.sendall.assert_not_called()

    def test_lan_without_adb(self):
        secured = MagicMock()
        secured.__enter__.return_value = secured
        secured.getpeercert.return_value = b"abc"
        with patch.object(lab, "locate_adb", side_effect=AssertionError("adb")), \
             patch.object(lab, "forward", side_effect=AssertionError("usb")), \
             patch.object(lab, "local_entry", side_effect=["192.168.0.81", "000007"]), \
             patch.object(socket, "create_connection") as connect, \
             patch.object(lab, "wrap_phone", return_value=secured), \
             patch.object(lab, "run_lab", return_value="PASS") as run, \
             patch.object(lab.sys, "argv", ["lab.py", "--lan", "--window-pin"]):
            self.assertEqual(lab.main(), 0)
            connect.assert_called_once_with(("192.168.0.81", 47261), timeout=8)
            self.assertEqual(run.call_args.args[:2], (secured, "000007"))
            self.assertIs(run.call_args.args[3], lab.ask_agent)

    def test_failed_handshake_never_falls_back(self):
        with patch.object(socket, "create_connection") as connect, \
             patch.object(lab, "wrap_phone", side_effect=ssl.SSLError("handshake")), \
             patch.object(lab, "run_lab") as run:
            with self.assertRaises(ssl.SSLError):
                lab.via_wifi("10.1.1.1", Path("unused"), lab.ask_agent, True)
            run.assert_not_called()
            connect.return_value.__exit__.assert_called_once()

    def test_address_prompt_cancel(self):
        with patch.object(lab, "local_entry", side_effect=lab.LabError("cancel")), \
             patch.object(socket, "create_connection") as connect:
            with self.assertRaises(lab.LabError):
                lab.via_wifi("", Path("unused"), lab.ask_agent, True)
            connect.assert_not_called()
