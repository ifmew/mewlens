"""Only the isolated LensCheck / LensPeer AVDs. Run with the test Receiver installed."""
import json
import re
import time
import xml.etree.ElementTree as ET
from concurrent.futures import ThreadPoolExecutor

from audio_avd import endpoint, request
from controls import adb, tap, ui


def peer(*args):
    return adb(*args, port=5578)


def receiver():
    dump = peer("exec-out", "uiautomator", "dump", "/dev/tty")
    tree = ET.fromstring(dump[dump.index("<hierarchy"):dump.index("</hierarchy>")+12])
    return next(n.get("text") for n in tree.iter("node")
                if n.get("package") == "cn.fieldlens.fixture" and "Chords" in n.get("text", ""))


def select_wifi(ip):
    tap(ui(), "MCP 与相机")
    tap(ui(), "选择网络")
    network = ui()
    tap(network, next(t for t,n in network.items() if n.get("class") == "android.widget.EditText"))
    if ip:
        adb("shell", "input", "text", ip)
    else:
        adb("shell", "input", "keyevent", "KEYCODE_DEL")
    network = ui()
    assert (ip or "电脑 IPv4 地址") in network
    tap(network, next(t for t in network if t.lower()=="wi-fi"))
    time.sleep(2)


def check_lens_guard(host, state, guard, reject_stale):
    previous = receiver()
    source = state()["facing"]
    target = "back" if source == "front" else "front"
    token = guard()
    tap(ui(), "切前置" if target == "front" else "切后置")
    for _ in range(12):
        current = state()
        if current["keyboard"] and current["facing"] == target:
            break
        time.sleep(0.35)
    else:
        raise AssertionError("manual lens switch did not settle")
    reject_stale(token)
    current_token = guard()
    assert current_token != token
    assert not request(host, "switch_camera", facing=source).get("isError")
    assert state()["facing"] == source
    reject_stale(current_token)
    assert previous == receiver()
    print("Manual and MCP lens changes invalidate older guards", flush=True)


def check_interrupt(host):
    # Force real window focus loss during the burst, then check all delivered
    # keys were released and that resuming the camera never resumes a burst.
    nodes = ui()
    previous = receiver()
    sample = "Z7a!"*12
    with ThreadPoolExecutor(max_workers=1) as pool:
        sending = pool.submit(request, host, "act_and_observe", action="text",
                              text=sample, speed="turbo", detail="none")
        time.sleep(0.32)
        tap(nodes, "帮助" if "帮助" in nodes else "使用帮助")
        result = sending.result()
    assert result["isError"] and result["structuredContent"]["state"] == "interrupted"
    assert sample not in json.dumps(result)
    paused = receiver()
    def stats(status):
        match = re.search(r"KeyUps (\d+) / Text \[(.*)\]", status)
        return int(match[1]), match[2]
    prior_ups, prior_text = stats(previous)
    ups, text = stats(paused)
    count = ups - prior_ups
    assert 0 < count < len(sample) and text == prior_text + sample[:count]
    tap(ui(), "完成")
    assert paused == receiver()
    print(f"Interrupted turbo at {count}/48, all releases received, no resume", flush=True)


def main():
    assert adb("emu","avd","name").splitlines()[0] == "LensCheck"
    assert peer("emu","avd","name").splitlines()[0] == "LensPeer"
    host = endpoint()
    assert host.startswith("10.0.2.")
    # Never send keys to a non-test host, even if the emulator has other bonds.
    remote = peer("shell","dumpsys","bluetooth_manager")
    local = adb("shell","dumpsys","bluetooth_manager")
    assert "Address: 02:00:00:BB:BB:BB" in remote
    assert "02:00:00:BB:BB:BB [" in local
    peer("shell","am","start","-W","-S","-n","cn.fieldlens.fixture/.Receiver")
    before = receiver()

    def state():
        return json.loads(request(host, "devices")["content"][0]["text"])[0]

    durations = {}

    def guard():
        photo = request(host, "take_photo")
        assert not photo.get("isError")
        return photo["structuredContent"]["input_guard"]

    def reject_stale(token):
        result = request(host, "act_and_observe", action="text", text="stale",
                         speed="turbo", input_guard=token, detail="none")
        assert result["isError"]

    def send(action, **args):
        result = request(host, "act_and_observe", action=action, **args)
        assert not result.get("isError"), result["content"][0]["text"]
        meta = result["structuredContent"]
        event = meta.get("input", meta)
        assert (event["source"],event["type"],event["state"]) == ("agent",action,"sent"), event
        assert not {"key","modifiers","text","usage"} & event.keys()
        if "speed" in args:
            durations[args["speed"]] = event["time_ms"] - event["start_ms"]
            assert args["text"] not in json.dumps(event)
        if args.get("detail") != "none":
            assert result["content"][0]["type"] == "image" and "observation" in meta
        return event["action_id"]

    # The AVD starts with a blank Wi-Fi address. Keyboard must work before any
    # voice or network configuration, while the phone still has to accept calls.
    initial = state()
    assert initial["network"] == "wifi" and not initial["voice"]["automatic"], initial
    assert initial["pointer"] and initial["keyboard_allowed"] and initial["keyboard"], initial
    assert initial["text_speeds"] == ["normal", "fast", "turbo"]
    old = guard()
    home = ui()
    tap(home, "帮助" if "帮助" in home else "使用帮助")
    paused = state()
    assert not paused["sharing"] and not paused["keyboard"] and paused["keyboard_allowed"]
    assert request(host,"act_and_observe",action="key",key="Enter",detail="none")["isError"]
    assert request(host,"act_and_observe",action="text",text="Lens",speed="turbo",detail="none")["isError"]
    tap(ui(), "完成")
    reject_stale(old)
    assert before == receiver() and state()["keyboard"]
    print("Wi-Fi keyboard ready without a voice peer, blocked while help is open", flush=True)
    check_lens_guard(host, state, guard, reject_stale)
    for bad in (dict(action="text",text="bad\n"),dict(action="key",key="F",modifiers=["ctrl","ctrl"]),
                dict(action="text", text="a", speed="quick"), dict(action="text", text="a", speed=None),
                dict(action="text", text="a", speed=16), dict(action="text", text="a"*49, speed="turbo"),
                dict(action="text", text="a\n", speed="fast"), dict(action="key", key="Tab", speed="normal"),
                dict(action="move_pointer", dx=1, dy=0, speed="fast")):
        assert request(host,"act_and_observe",**bad)["isError"]
    fresh = guard()
    ids = [send("key", key="F", modifiers=["ctrl","shift"], detail="none", input_guard=fresh)]
    reject_stale(fresh)
    ids += [
        send("text", text="Lens42! aB", detail="preview"),
        send("key", key="Right", detail="none"),
        send("key", key="Enter"),
    ]
    assert ids == sorted(set(ids))
    status = receiver()
    print(status, flush=True)
    for value in ("Arrows 1", "Chords 1", "Enters 1", "KeyUps 13", "Text [Lens42! aB]"):
        assert value in status, value
    print("Reused and pre-pause input_guard rejected without peer input", flush=True)
    expected = "Lens42! aB"
    # Read back the peer after every full-sized chunk. Count key releases as well
    # as characters, so a stuck final key cannot pass just by appearing on screen.
    for speed,period in (("normal",52),("fast",24),("turbo",16)):
        sample = "Aa77==B!C0xy"*4
        assert len(sample) == 48 and state()["keyboard"]
        send("text", text=sample, speed=speed, detail="none")
        expected += sample
        status = receiver()
        assert f"Text [{expected}]" in status, speed
        assert f"KeyUps {len(expected)+3} /" in status and "Enters 1 /" in status, speed
        elapsed = durations[speed]
        assert elapsed >= len(sample)*period-2, (speed,elapsed)
        print(f"{speed}: 48 verified characters in {elapsed} ms on sender, "
              f"{48000/elapsed:.1f} chars/s", flush=True)
    assert durations["turbo"] < durations["fast"] < durations["normal"], durations
    check_interrupt(host)
    try:
        # A different voice peer must not block input from this client.
        select_wifi("192.0.2.10")
        other = state()
        assert not other["voice"]["automatic"] and other["keyboard"], other
        send("key", key="Left", detail="none")
        assert "Arrows 2" in receiver()
        select_wifi(host)
        matched = state()
        assert matched["voice"]["automatic"] and matched["keyboard"], matched
    finally:
        select_wifi("")
    final = state()
    assert not final["voice"]["automatic"] and final["keyboard_allowed"] and final["keyboard"], final
    print("Voice peer mismatch, match and removal did not restrict keyboard", flush=True)


if __name__ == "__main__":
    main()
