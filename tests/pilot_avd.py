"""Optional end-to-end bench restricted to the LensCheck / LensPeer emulator pair."""
import http.client
from pathlib import Path
import re
import runpy
import socket
import subprocess
import sys
import time
from unittest.mock import patch

from controls import ADB, adb
from audio_avd import endpoint
from keyboard_avd import receiver, peer

root = Path(__file__).resolve().parents[1]


def pilot(addr, host):
    sys.path.insert(0, str(root))
    from desktop.pilot.phone import Phone,Stop
    class ToLocal(http.client.HTTPConnection):
        def connect(self):
            assert self.host==host and self.port==47843
            self.sock=socket.create_connection(addr, timeout=self.timeout)
    with patch('http.client.HTTPConnection', ToLocal):
        phone=Phone(host)
        info=phone.devices()
        assert all(info[k] for k in ('keyboard','sharing','camera','pointer'))
        print('pilot.devices()',info['text_speeds'])
        peer("shell","am","start","-W","-S","-n","cn.fieldlens.fixture/.Receiver")
        assert 'Text []' in receiver()
        frame=phone.photo()
        print('pilot.photo()',frame.image.size,frame.frame_id,'guard format OK; screen_corners',frame.corners)
        guard=phone.send(dict(action='text',text='Pilot7!',speed='fast'),frame.guard)
        assert guard != frame.guard
        try:
            phone.send(dict(action='text',text='ignored'),frame.guard)
            raise AssertionError('stale token was accepted')
        except Stop as e:
            assert str(e)=='phone_rejected',e
        status=receiver()
        assert 'Text [Pilot7!]' in status and 'KeyUps 7 /' in status
        fresh=phone.photo()
        assert fresh.guard==guard
        print('pilot.send() verified and stale token rejected')
        peer("shell","am","start","-W","-S","-n","cn.fieldlens.fixture/.Receiver")
        assert 'Text []' in receiver()
        guard=phone.photo().guard
        chunks=[f'{idx:02}:'+'Aa77==B!C0xyZ;9'*3 for idx in range(22)]
        assert len(set(chunks))==22 and all(len(s)==48 for s in chunks)
        start=time.perf_counter()
        for idx,part in enumerate(chunks):
            guard=phone.send(dict(action='text',text=part,speed='turbo'),guard)
            if idx%5==4:print('sent',idx+1,'chunks')
        elapsed=time.perf_counter()-start
        status=receiver()
        actual=status.split('Text [',1)[1].rsplit(']',1)[0]
        expected=''.join(chunks)
        ups=int(re.search(r'KeyUps (\d+) /',status)[1])
        print(f'22 x 48: expected {len(expected)} got {len(actual)} with {ups} releases; send + HTTP {elapsed:.3f}s, {len(actual)/elapsed:.2f} cps; identical={actual==expected}')
        assert actual==expected and ups==len(expected) and 'Enters 0 /' in status
        assert phone.photo().guard==guard
        print('next fresh guard matches last .send result')


def main():
    if not __debug__ or len(sys.argv) != 2 or sys.argv[1] not in ("sdk", "pilot"):
        raise SystemExit("use python -B tests/pilot_avd.py pilot|sdk with assertions enabled")
    assert adb("emu","avd","name").splitlines()[0] == "LensCheck" and peer("emu","avd","name").splitlines()[0] == "LensPeer"
    host=endpoint()
    assert re.fullmatch(r'10\.0\.2\.\d+',host) and (host + '/24') in adb("shell","ip","-4","addr","show","wlan0")
    assert "Address: 02:00:00:BB:BB:BB" in peer("shell","dumpsys","bluetooth_manager")
    assert "02:00:00:BB:BB:BB [" in adb("shell","dumpsys","bluetooth_manager")
    port=adb('forward','tcp:0','tcp:14726').strip()
    assert port.isdigit()
    try:
        cmd=f'echo $$; exec toybox nc -s 127.0.0.1 -L -p 14726 toybox nc -w 15 {host} 47843'
        with subprocess.Popen([ADB,'-P','15045','-s','emulator-5576','shell',cmd],stdout=subprocess.PIPE) as service:
            pid=service.stdout.readline().strip().decode()
            try:
                assert pid.isdigit()
                time.sleep(0.4)
                assert service.poll() is None
                if sys.argv[-1]=='pilot':
                    pilot(('127.0.0.1',int(port)), host)
                elif sys.argv[-1]=='sdk':
                    sys.argv=[str(root/'tests/mcp_lan.py'), 'http://127.0.0.1:'+port+'/mcp',host+':47843']
                    runpy.run_path(sys.argv[0],run_name='__main__')
            finally:
                if service.poll() is None and pid.isdigit():
                    ident=adb('shell','ps','-p',pid,'-o','ARGS')
                    if 'nc -s 127.0.0.1 -L -p 14726' in ident:
                        adb('shell','kill',pid)
                    else:
                        print('Checking relay stopped:',ident)
                        service.terminate()
    finally:
        adb('forward','--remove','tcp:'+port)


if __name__ == "__main__":
    main()
