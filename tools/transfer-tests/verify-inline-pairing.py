"""Verify direct pairing and trusted receiving using the signed OTA emulator."""
import hashlib
from pathlib import Path
import re
import secrets
import sys
import time
from urllib.parse import urlparse

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "nexus-qa"))
import visual as ui
from transfer_probe import PinnedNative

ui.nav("Передача")
screen, qr = ui.wait("QR подключения", attempts=10)
assert not ui.matches(screen, ("@transfer.mode.receive", "@transfer.mode.send"))
frame = ui.out / "qr.png"
frame.write_bytes(ui.capture_png())
try:
    jar = next((Path.home() / ".gradle/caches/modules-2/files-2.1/com.google.zxing/core").glob("*/*/core-*.jar"))
    reader = Path(__file__).resolve().parents[1] / "nexus-qa/ReadQr.java"
    decoded = ui.cmd(["java", "-cp", str(jar), str(reader), str(frame), *map(str, ui.bounds(qr))]).decode()
finally:
    frame.unlink()
address = urlparse(decoded)
claim = re.fullmatch(r"pfm2=(\d+)\.([0-9A-Fa-f]{64})\.[A-Za-z0-9_-]+\.([a-f0-9]{64})", address.fragment)
assert claim is not None
assert address.scheme == "http" and address.hostname is not None
port, fingerprint, pairing_code = claim.groups()
forward = ui.cmd(["adb", "forward", "tcp:0", f"tcp:{port}"]).decode().strip()
identity = secrets.token_hex(32)

def pair(peer, qr_code=None):
    request = {"name": "OTA fixture", "deviceKey": identity}
    if qr_code is None:
        request["automatic"] = True
    else:
        request["pairingCode"] = qr_code
    pending = peer.request("POST", "/pair", request)["id"]
    result = peer.request("GET", "/pair/" + pending)
    assert result["trusted"] and result["token"], "Trusted pairing required an interaction on TV"
    peer.credential = result["token"]

def send(peer, filename):
    payload = b"OTA transfer disposable fixture"
    digest = hashlib.sha256(payload).hexdigest()
    receipt = peer.request("POST", "/offer", {"name": filename, "size": len(payload), "sha256": digest})["id"]
    route = "/upload/" + receipt
    peer.request("PUT", route, payload, {"X-Offset": "0", "X-SHA256": digest})
    peer.request("POST", route)
    saved = peer.request("GET", route)
    assert saved["done"] and saved["size"] == len(payload) and saved["sha256"] == digest

try:
    peer = PinnedNative(address.hostname, int(port), forward, fingerprint.lower())
    pair(peer, pairing_code)
    send(peer, "ota-inline-qr-first.txt")

    ui.shell("am", "force-stop", ui.pkg)
    ui.shell("am", "start", "-W", "-n", ui.pkg + "/.MainActivity")
    ui.wait("@hub-tab-TRANSFER", attempts=8)
    for attempt in range(5):
        try:
            peer = PinnedNative(address.hostname, int(port), forward, fingerprint.lower())
            break
        except OSError:
            if attempt == 4:
                raise
            time.sleep(.5)
    pair(peer)
    send(peer, "ota-inline-qr-trusted.txt")
    print("PASS: TV showed the QR directly, received after QR pairing and received after app restart without additional approval")
finally:
    ui.cmd(["adb", "forward", "--remove", f"tcp:{forward}"])
