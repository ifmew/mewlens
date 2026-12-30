"""No phone or network required."""
import io
from pathlib import Path
import sys
import unittest
from unittest.mock import MagicMock, patch
from k40_tailcat import Bench

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tools"))
import tailcat_dev as dev


class DevelopmentPairing(unittest.TestCase):
    def test_wait_for_hid_requires_ready_phone_and_idle_tailcat(self):
        def screen(*labels, app=dev.phone.PACKAGE):
            entries = "".join(f'<node package="{app}" text="{s}"/>' for s in labels)
            return '<?xml version="1.0"?><hierarchy>' + entries + '</hierarchy>other output'

        ready = ("Tailcat MCP", "开启 MCP", "已连接", "断开键鼠")
        self.assertTrue(dev.hid_ready(screen(*ready)))
        self.assertTrue(dev.hid_ready(screen("Tailcat MCP","关闭 MCP","帮助中复制连接信息","已连接","断开键鼠")))
        self.assertFalse(dev.hid_ready(screen("Tailcat MCP","关闭 MCP","等待自动重连","已连接","断开键鼠")))
        self.assertTrue(dev.hid_ready(screen("Tailcat MCP","关闭 MCP","等待自动重连","已连接","断开键鼠"), True))
        self.assertTrue(dev.hid_ready(screen("Tailcat MCP","关闭 MCP","帮助中复制连接信息 · 剩余 30 分钟","已连接","断开键鼠")))
        self.assertFalse(dev.hid_ready(screen("Tailcat MCP","关闭 MCP","等待智能体接入 · 剩余 29 分钟","已连接","断开键鼠")))
        self.assertFalse(dev.hid_ready(screen(*ready, app="other")))
        self.assertFalse(dev.hid_ready(screen("Tailcat MCP","关闭 MCP","已连接","断开键鼠")))
        self.assertFalse(dev.hid_ready(screen("Tailcat MCP","开启 MCP","未连接","重连")))
        self.assertFalse(dev.hid_ready(screen("核对电脑指纹")))
        self.assertFalse(dev.hid_ready("offline"))

    def test_preview_uses_existing_connector_without_another_pairing(self):
        bench = Bench.__new__(Bench)
        local = "http://127.0.0.1:54321/preview/12345678-1234-1234-1234-123456789abc/"
        bench.call = MagicMock(return_value=({"url":local},{}))
        with patch("os.startfile",create=True) as browser:
            bench.command("preview")
            browser.assert_called_once_with(local)
            bench.call.assert_called_once_with("live_preview",{"device_id":"phone"})
            for url in [local.replace("127.0.0.1","10.0.0.1"), local+"live.mjpg", local+"?x=1"]:
                bench.call.return_value = ({"url":url},{})
                with self.assertRaises(ValueError):
                    bench.command("preview")
            self.assertEqual(browser.call_count,1)

    def test_no_navigation_without_frame_or_capture_without_confirmation(self):
        bench = Bench.__new__(Bench)
        bench.last = {}
        bench.call = MagicMock()
        with self.assertRaises(ValueError):
            bench.command('nav {"action":"move_pointer","dx":1,"dy":1}')
        bench.last = {"input_guard":"dummy-guard","frame_id":1}
        with self.assertRaises(ValueError):
            bench.command('capture {"confirmed_view":false}')
        bench.call.assert_not_called()

    def test_pair_window_is_only_the_connectors_loopback(self):
        good = "http://127.0.0.1:42102/#" + "b" * 64
        self.assertEqual(dev.local_page(good).port, 42102)
        for bad in [good.replace("127.0.0.1", "localhost"), good.replace("127.0", "192.168"),
                    good.replace("/#", "/redirect#"), good.replace("127", "name@127"), good[:-1]]:
            with self.assertRaises(ValueError):
                dev.local_page(bad)

    def transfer(self, reply, content, expected):
        calls = []

        def run(*args):
            calls.append(args)
            return "45123" if args[:2] == ("reverse","tcp:0") else reply

        listener = MagicMock()
        listener.getsockname.return_value = ("127.0.0.1",49321)
        stream = listener.accept.return_value[0].__enter__.return_value
        stream.makefile.return_value = io.BytesIO(content)
        if expected:
            self.assertEqual(dev.receive_invite(run, listener),content.rstrip().decode())
            self.assertEqual(len(stream.sendall.call_args.args[0]),64)
        else:
            with self.assertRaises(RuntimeError):
                dev.receive_invite(run, listener)
        self.assertEqual(calls[0], ("reverse", "tcp:0", "tcp:49321"))
        self.assertEqual(calls[-1], ("reverse","--remove","tcp:45123"))
        self.assertEqual(len(calls),3)
        self.assertNotIn(content.rstrip().decode(),str(calls))
        self.assertNotIn("tap",calls[1])

    def test_only_one_transfer(self):
        self.transfer("Broadcast completed: result=1",b"tc-dummy-not-a-real-invitation\n",True)

    def test_bad_input_and_denied_send_clean_up(self):
        self.transfer("result=1",b"http://example.invalid\n",False)
        self.transfer("result=0",b"invalid-invitation",False)
        self.transfer("result=1",b"tc"+b"x"*8500+b"\n",False)

    def test_workstation_requires_current_channel_and_nonce_before_signing(self):
        challenge = "f"*64
        nonce = b"A"*43 + b"="
        invitation = b"tc-dummy-not-a-real-invitation"
        wire = challenge.encode()+b"\n"+invitation+b"\n"+nonce+b"\n"
        for body,result,ok in [(wire,"2",True),(wire,"1",False),(wire[1:],"2",False),
                               (wire[:-3],"2",False),(wire.replace(invitation,b"x"),"2",False)]:
            with self.subTest(result=result, length=len(body)), patch.object(dev.secrets,"token_hex",return_value=challenge):
                run=MagicMock(side_effect=["45123","result="+result,""])
                listener=MagicMock()
                listener.getsockname.return_value=("127.0.0.1",49321)
                stream=listener.accept.return_value[0].__enter__.return_value
                stream.makefile.return_value=io.BytesIO(body)
                signer=MagicMock(return_value=b"proof")
                if ok:
                    self.assertIsNone(dev.receive_invite(run,listener,signer))
                    signer.assert_called_once_with(invitation.decode(),nonce)
                    stream.sendall.assert_called_with(b"proof")
                else:
                    with self.assertRaises(RuntimeError):
                        dev.receive_invite(run,listener,signer)
                    signer.assert_not_called()
                run.assert_called_with("reverse","--remove","tcp:45123")
                self.assertNotIn(invitation.decode(),str(run.call_args_list))
                self.assertNotIn(nonce.decode(),str(run.call_args_list))

    def test_restart_reuses_connector_before_adb(self):
        proc=MagicMock()
        proc.stderr.readline.return_value=b"http://127.0.0.1:23456/#"+b"a"*64
        with patch.object(dev,"connector_phase",side_effect=["restoring","ready"]), patch.object(dev.time,"sleep"), \
                patch.object(dev.phone,"find_phone") as find, patch.object(dev,"receive_invite") as send:
            self.assertTrue(dev.pair(proc,hands_free=True))
            find.assert_not_called()
            send.assert_not_called()

    def test_pause_and_removal_do_not_pair_again(self):
        for phases in (["removed"], ["remove_failed"], ["suspended"], ["restoring","removed"], ["restoring","suspended"]):
            proc=MagicMock()
            proc.stderr.readline.return_value=b"http://127.0.0.1:23456/#"+b"a"*64
            with patch.object(dev,"connector_phase",side_effect=phases), patch.object(dev.time,"sleep"), \
                    patch.object(dev.phone,"find_phone") as find, patch.object(dev,"receive_invite") as send:
                self.assertTrue(dev.pair(proc,hands_free=True))
                find.assert_not_called()
                send.assert_not_called()

    def test_delayed_removal_does_not_issue_a_developer_invitation(self):
        proc=MagicMock()
        proc.stderr.readline.return_value=b"http://127.0.0.1:23456/#"+b"a"*64
        with patch.object(dev,"connector_phase",return_value="restoring"), \
                patch.object(dev.time,"monotonic",side_effect=[0,18]), \
                patch.object(dev.phone,"find_phone") as find, patch.object(dev,"receive_invite") as send:
            self.assertTrue(dev.pair(proc,hands_free=True))
            find.assert_not_called()
            send.assert_not_called()

    @patch.object(dev,"connector_phase",return_value="idle")
    def test_strict_mode_stops_before_broadcast_on_a_standard_phone(self, phase):
        proc=MagicMock()
        proc.stderr.readline.return_value=b"http://127.0.0.1:23456/#"+b"a"*64
        with patch.object(Path,"read_text",return_value="{}"),patch.object(dev.phone,"find_phone",return_value="7"), \
                patch.object(dev.phone,"adb",return_value="versionName=0.15.7") as adb, \
                patch.object(dev,"receive_invite") as send:
            with self.assertRaisesRegex(RuntimeError,"未安装绑定开发包"):
                dev.pair(proc,hands_free=True)
            self.assertEqual(adb.call_count,1)
            send.assert_not_called()

    def test_bad_connector_fingerprint_never_reaches_signer(self):
        for code in (None, "1234-1234", "1234-1234-1234\n", "1234-5678-XXXX"):
            with self.assertRaises(RuntimeError):
                dev.sign(b"A"*43+b"=",code)


if __name__ == "__main__":
    unittest.main()
