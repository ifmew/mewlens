"""Integration check for a LensCheck emulator already aimed at the static board.
Run from the project root with the emulator in its LAN waiting screen.
This transports the unmodified TLS stream over a loopback-only ADB forward to the simulator Wi-Fi IP.
"""
import os
from pathlib import Path
import socket
import ssl
import subprocess
import sys
import time
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
from desktop import lab

adb = [str(Path(os.environ["ANDROID_HOME"]) / "platform-tools/adb.exe"), "-P", "15045", "-s", "emulator-5576"]
WIFI = "10.0.2.16"
work = ROOT / "build" / "lan-check"
work.mkdir(exist_ok=True)
mode = sys.argv[1]
assert mode in ("receive", "repeat", "reject", "input")
assert subprocess.check_output(adb + ["emu","avd","name"]).splitlines()[0] == b"LensCheck"
assert b"10.0.2.16/24" in subprocess.check_output(adb + ["shell","ip","-4","addr","show","wlan0"])
if mode == "input":
    peer = adb[:-1] + ["emulator-5578"]
    assert subprocess.check_output(peer + ["emu","avd","name"]).splitlines()[0] == b"LensPeer"
    assert b"cn.fieldlens.fixture/.Receiver" in subprocess.check_output(peer + ["shell","dumpsys","window","windows"]) or b"cn.fieldlens.fixture" in subprocess.check_output(peer + ["shell","dumpsys","window"])
# ADB's console stream on Windows is not reliable for binary records.
forward = subprocess.check_output(adb + ["forward","tcp:0","tcp:14726"],text=True).strip()
proc = subprocess.Popen(adb + ["shell","toybox","nc","-s","127.0.0.1","-l","-p","14726",
                                "-w","12","toybox","nc",WIFI,str(lab.LAN_PORT)])
def pick(path, data):
    print("Verified JPEG", path.name, len(data))
    return lab.match_photo(data) if mode == "input" else "q"

left=None
try:
    time.sleep(0.55)
    if proc.poll() is not None:
        raise RuntimeError('emulator forward failed')
    left=socket.create_connection(('127.0.0.1',int(forward)),timeout=12)
    if mode == "reject":
        try:
            with lab.wrap_phone(left) as peer:
                peer.sendall(b"LENS3\n")
                assert peer.recv(32) == b"", "unauthenticated desktop received data"
        except (ssl.SSLError,ConnectionResetError) as exc:
            print("No client certificate, handshake rejected:",type(exc).__name__)
        print("No board data returned")
    else:
        pin_file = work / "phone.der"
        if mode=="repeat":
            assert pin_file.exists()
        original_load = ssl.SSLContext.load_cert_chain
        def credentials(ctx, certfile, keyfile):
            return original_load(ctx, lab.IDENTITY/"public/desktop.cer",lab.IDENTITY/"desktop.key")
        with patch.object(lab,"open_direct",return_value=left), patch.object(ssl.SSLContext,"load_cert_chain",credentials):
            try:
                response=lab.via_direct(WIFI, work / lab.datetime.now().strftime("%H%M%S-%f"), pick,
                                        identity=work,align=True)
                assert response=="STOP" and mode!="input"
                print("Verified STOP after photo")
            except lab.LabError as exc:
                if mode!="input" or "(SELECT)" not in str(exc):
                    raise
                print("Verified no click on static image")
        assert pin_file.exists()
finally:
    if left is not None:
        left.close()
    subprocess.run(adb+["forward","--remove","tcp:"+forward],check=True)
    try:
        proc.wait(timeout=3)
    except subprocess.TimeoutExpired:
        proc.terminate()
        proc.wait(timeout=4)
