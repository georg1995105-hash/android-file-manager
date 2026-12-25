"""Exact signed AVD transfer acceptance. Real UI, endpoint, pairing and bytes."""
import base64
import hashlib
import http.client
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import socket
import ssl
import subprocess
import tempfile
import time
from urllib.parse import urlparse, urlunparse
import urllib.error
import urllib.request


RECEIVE = "Принять"
SEND = "Отправить"
MORE = "Дополнительно"
START = "Включить передачу"
STOP = "Остановить передачу"
ACTIVE = "Приём включён"
INACTIVE = "Приём выключен"
QR = "QR подключения"


def choose_mode(ctx, label):
    # Re-select explicit mode only when actually visible; do not rely on
    # a cached active receiver or auto-start from ordinary root navigation.
    tag = "@transfer.mode.receive" if label == RECEIVE else "@transfer.mode.send"
    ctx["wait"](tag)
    ctx["activate"](tag)
    mode = "@transfer.receive" if label == RECEIVE else "@transfer.send"
    v, _ = ctx["wait"](mode)
    return v


def receiver_ready(ctx, navigate=True):
    if navigate:
        ctx["launch"]()
        ctx["nav"]("Передача")
    initial = ctx["ui"]()
    started = not bool(ctx["matches"](initial, ACTIVE))
    if ctx["matches"](initial, START):
        # Receive normally starts the manager; if an existing Receive mode
        # was expressly stopped, start it with its own real control.
        ctx["activate"](START)
    elif not ctx["matches"](initial, QR):
        assert ctx["matches"](initial, RECEIVE), "Missing real Receive action"
        choose_mode(ctx, RECEIVE)
    v, _ = ctx["wait"](QR, attempts=14)
    assert ctx["matches"](v, ACTIVE), "Real receiver not active"
    return started, v


def parse_qr(qr):
    p = urlparse(qr)
    assert p.scheme == "http" and p.hostname and p.port and not p.username and not p.password
    assert p.path in ("", "/") and not p.query and not p.params
    m = re.fullmatch(r"pfm1=(\d{1,5})\.([a-fA-F0-9]{64})\.([A-Za-z0-9_-]+)", p.fragment)
    assert m, "QR missing native identity metadata"
    native = int(m[1])
    assert 1 <= native <= 65535 and native != p.port
    name = base64.urlsafe_b64decode(m[3] + "=" * (-len(m[3]) % 4)).decode("utf-8")
    assert name.strip(), "QR missing actual device name"
    return p._replace(fragment=""), native, m[2].lower(), name


def capture_receiver(ctx, marker, v=None):
    v = ctx["snap"](marker, v)
    bounds = ctx["bounds"](ctx["matches"](v, QR)[0])
    t = os.environ["RUNNER_TEMP"]
    qr = ctx["cmd"](["java", "-cp", t + os.pathsep + t + "/nexus-zxing.jar",
          "ReadQr", str(ctx["out"] / (marker + ".png")), *map(str, bounds)]).decode().strip()
    browser, port, pin, name = parse_qr(qr)
    # Owner moved technical addresses under Additional. Still compare the
    # actual decoded QR to REAL visible browser + native addresses there.
    read_additional(ctx, (browser,port,pin,name), marker + "-additional")
    return browser, port, pin, name


def remove_forward(ctx, fwd):
    ctx["cmd"](["adb", "forward", "--remove", "tcp:" + str(fwd)])


def actual_bytes(ctx, filename, payload):
    hits = ctx["cmd"](["adb", "shell", "find", "/sdcard/", "-type", "f",
                       "-name", filename], check=False).decode().splitlines()
    hits = [h.strip() for h in hits if h.strip().startswith("/sdcard/") and
            h.strip().endswith("/" + filename)]
    assert len(hits) == 1, "Exactly one committed received file required: " + filename
    actual = ctx["read_device_binary"](hits[0], payload)
    assert actual == payload, "Receiver saved different bytes"
    return {"file": filename, "path": hits[0], "bytes": len(actual),
            "sha256": hashlib.sha256(actual).hexdigest()}


class Browser:
    """Plain HTTP is the app's documented browser endpoint, not TLS fallback."""
    def __init__(self, browser, fwd):
        self.base = "http://127.0.0.1:" + fwd
        self.host = browser.netloc
        self.credential = None

    def request(self, method, path, data=None, headers=None, raw=False):
        hs = {"Host": self.host}
        if isinstance(data, dict):
            data = json.dumps(data).encode()
            hs["Content-Type"] = "application/json"
        if self.credential:
            hs["Authorization"] = "Bearer " + self.credential
        hs.update(headers or {})
        req = urllib.request.Request(self.base + path, data=data, headers=hs, method=method)
        with urllib.request.urlopen(req, timeout=14) as res:
            assert res.status == 200
            body = res.read(262144 if raw else 80000)
        return body if raw else json.loads(body)


def upload_two_chunks(ctx, client, filename, payload, native=False):
    """Actual initial + intermediate + commit offsets and exact final bytes."""
    batch = client.request("POST", "/batch")["id"]
    offer = {"name": filename, "size": len(payload), "batch": batch}
    if native:
        offer.update(sha256=hashlib.sha256(payload).hexdigest(), resume=True)
    file_id = client.request("POST", "/offer", offer)["id"]
    route = "/upload/" + file_id
    start = client.request("GET", route)
    assert start["accepted"] and start["offset"] == 0 and not start["done"]
    midpoint = len(payload) // 2
    for offset, chunk in [(0, payload[:midpoint]), (midpoint, payload[midpoint:])]:
        headers = {"X-Offset": str(offset)}
        if native:
            headers["X-SHA256"] = hashlib.sha256(chunk).hexdigest()
        assert client.request("PUT", route, chunk, headers)["offset"] == offset + len(chunk)
        actual = client.request("GET", route)
        assert actual["offset"] == offset + len(chunk) and not actual["done"]
    result = client.request("POST", route)
    status = client.request("GET", route)
    assert result["done"] and status["done"] and status["offset"] == len(payload)
    if native:
        assert status["id"] == file_id and status["size"] == len(payload)
        assert status["sha256"] == hashlib.sha256(payload).hexdigest()
    proof = actual_bytes(ctx, filename, payload)
    proof["offsets"] = [0, midpoint, len(payload)]
    proof["receiverCommitted"] = True
    return proof


def approved_pair(client, pair):
    # UI click and manager grant are separate observations. Do not retry
    # approvals or replace an identity; only poll the same pending request.
    for _ in range(8):
        result = client.request("GET", "/pair/" + pair)
        if result.get("token"):
            return result
        time.sleep(.35)
    raise AssertionError("Explicitly approved/known pair did not grant a token")


def browser_receive(ctx, browser, filename, payload, name):
    fwd = ctx["shell_forward"](browser.port)
    try:
        client = Browser(browser, fwd)
        html = client.request("GET", "/", raw=True)
        js = client.request("GET", "/appjs", raw=True)
        css = client.request("GET", "/style", raw=True)
        assert "Выбрать файлы".encode() in html and b'id="pick"' in html and b'id="send"' in html
        assert b"/pair" in js and b"/upload/" in js and len(css) > 10, "Actual browser assets absent"
        pair = client.request("POST", "/pair", {"name": name})["id"]
        assert client.request("GET", "/pair/" + pair).get("token") is None
        ctx["wait"]("Разрешить", attempts=10)
        ctx["activate"]("Разрешить")
        client.credential = approved_pair(client, pair)["token"]
        assert client.credential
        proof = upload_two_chunks(ctx, client, filename, payload)
        proof.update(realUiPairing=True, browserAssetSha256={
            "html": hashlib.sha256(html).hexdigest(), "css": hashlib.sha256(css).hexdigest(),
            "javascript": hashlib.sha256(js).hexdigest()})
        return proof
    finally:
        remove_forward(ctx, fwd)



def browser_dom_if_available(ctx, endpoint, role):
    """Actual Chromium DOM/file UI when existing runner capability allows it."""
    node = shutil.which("node")
    executable = next((p for p in (shutil.which("google-chrome"),
                       shutil.which("chromium-browser"), shutil.which("chromium")) if p), None)
    if not node or not executable or subprocess.run(
            [node, "-e", "require.resolve('playwright')"], capture_output=True).returncode:
        ctx["issues"].append("Live browser DOM not exercised: existing Chromium/Playwright runtime unavailable; real QR/HTTP/assets/approval/bytes proved separately")
        return
    browser, port, pin, name = endpoint
    filename = "nexus-browser-dom-" + role + ".bin"
    payload = bytes((i * 3 + 17) % 251 for i in range(188101))
    fwd = ctx["shell_forward"](browser.port)
    proc = None
    try:
        # Only the runner-to-emulator transport is forwarded; this is the real
        # HTTP page and its actual JS, not the existing mock fixture page.
        with tempfile.TemporaryDirectory(prefix="nexus-browser-dom-") as directory:
            file = Path(directory) / filename
            file.write_bytes(payload)
            fragment = "pfm1=" + str(port) + "." + pin + "." + base64.urlsafe_b64encode(name.encode()).decode().rstrip("=")
            url = "http://127.0.0.1:" + fwd + "/#" + fragment
            capture = ctx["out"] / "transfer-browser-dom.png"
            proc = subprocess.Popen([node, "tools/nexus-qa/transfer_browser_dom.js",
                url, str(file), str(capture), executable], stdout=subprocess.PIPE,
                stderr=subprocess.STDOUT, text=True)
            ctx["wait"]("Разрешить", attempts=12)
            ctx["activate"]("Разрешить")
            output, _ = proc.communicate(timeout=50)
            assert proc.returncode == 0 and capture.is_file(), "Actual browser DOM upload failed: " + output[-500:]
            proof = actual_bytes(ctx, filename, payload)
            proof.update(realUiPairing=True, browserDom=True, pngSha256=hashlib.sha256(capture.read_bytes()).hexdigest())
            (ctx["out"] / "transfer-browser-dom-proof.json").write_text(json.dumps(proof, indent=2))
    finally:
        if proc is not None and proc.poll() is None:
            proc.kill()
            proc.communicate(timeout=5)
        remove_forward(ctx, fwd)


class PinnedNative:
    """TLS to the actual receiver. Public QR pin is checked before any HTTP.
    Establish trust only for the exact self-signed receiver certificate;
    validate the DER pin again on every application-data connection.
    No unverified HTTP requests, no app/storage/ACL manipulation.
    """
    def __init__(self, host, port, fwd, pin):
        self.host = host
        self.port = port
        self.fwd = int(fwd)
        self.pin = pin
        self.credential = None
        # Certificate-only discovery carries no HTTP or credentials.
        pem = ssl.get_server_certificate(("127.0.0.1", self.fwd), timeout=12)
        der = ssl.PEM_cert_to_DER_cert(pem)
        assert hashlib.sha256(der).hexdigest() == pin, "TLS certificate differs from visible QR pin"
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        # Android uses a self-signed device identity, not a DNS-named public CA.
        # The exact UI certificate, plus per-connection SHA pin, is the trust root.
        context.check_hostname = False
        context.verify_mode = ssl.CERT_REQUIRED
        context.load_verify_locations(cadata=pem)
        self.context = context

    def request(self, method, path, data=None, headers=None, expect_failure=False):
        host = ("[" + self.host + "]") if ":" in self.host else self.host
        hs = {"Host": host + ":" + str(self.port), "Connection": "close"}
        if isinstance(data, dict):
            data = json.dumps(data).encode()
            hs["Content-Type"] = "application/json"
        if self.credential:
            hs["Authorization"] = "Bearer " + self.credential
        hs.update(headers or {})
        raw = socket.create_connection(("127.0.0.1", self.fwd), timeout=12)
        conn = http.client.HTTPConnection("127.0.0.1", self.fwd, timeout=12)
        try:
            verified = self.context.wrap_socket(raw, server_hostname=self.host)
            conn.sock = verified
            assert hashlib.sha256(verified.getpeercert(binary_form=True)).hexdigest() == self.pin, \
                "Receiver certificate changed before HTTP request"
            conn.request(method, path, body=data, headers=hs)
            res = conn.getresponse()
            body = res.read(80000)
            if expect_failure:
                assert not (200 <= res.status < 300), "Previous/unauthorized native session was accepted"
                return None
            assert 200 <= res.status < 300, "Native receiver HTTP failure " + str(res.status)
            return json.loads(body)
        finally:
            conn.close()
            raw.close()


def read_additional(ctx, endpoint, label):
    """Actual relocated HTTPS/HTTP/security rows; remote-only on TV."""
    browser, port, pin, _ = endpoint
    ctx["activate"](MORE)
    v, _ = ctx["wait"]("Подключиться по адресу")
    if ctx["tv"]:
        # Anchor the actual focus graph at its top visible action. Never
        # activate it or inject focus; subsequent D-pad Down traverses rows.
        ctx["remote"]("Подключиться по адресу")
        v = ctx["ui"]()
    words = []
    previous = None
    # The complete full pin is needed for the signed native phone test.
    # Other roles still verify both addresses and real safety/forget actions.
    need_pin = ctx["a"].role == "phone"
    for attempt in range(13 if ctx["tv"] else 7):
        words.extend(z for n in v.iter("node") for z in ctx["words"](n) if ctx["visible"](n))
        urls = [u for z in words for u in re.findall(r"https?://[^\s;,]+", z)]
        has_browser = browser.geturl().rstrip("/") in [u.rstrip("/") for u in urls]
        parsed = [urlparse(u) for u in urls]
        has_native = any(o.scheme == "https" and o.port == port and o.hostname == browser.hostname for o in parsed)
        has_pin = pin in re.sub(r"[:\s]", "", " ".join(words)).lower()
        has_security = any("Отпечаток сертификата" in z and "без шифрования" in z for z in words)
        has_forget = "Забыть устройства" in words
        state = (has_browser, has_native, has_pin, has_security, has_forget)
        if state != previous:
            ctx["snap"](label + "-" + str(attempt), v)
            previous = state
        if has_browser and has_native and has_security and has_forget and (has_pin or not need_pin):
            break
        if ctx["tv"]:
            ctx["key"](20)  # D-pad only, not a touch swipe.
        else:
            areas = [n for n in v.iter("node") if n.get("scrollable") == "true" and ctx["visible"](n)]
            assert areas, "Native endpoint/fingerprint unreachable in Additional"
            x1,y1,x2,y2 = ctx["bounds"](max(areas,key=lambda n: ctx["bounds"](n)[3]-ctx["bounds"](n)[1]))
            x = (x1+x2)//2
            dy = y2-y1
            ctx["shell"]("input","swipe",x,int(y1+dy*.79),x,int(y1+dy*.28),320)
        v = ctx["ui"]()
    assert has_browser and has_native and has_security and has_forget and (has_pin or not need_pin), \
        "Decoded QR or security/forget controls not verified in actual Additional: " + str(state)
    ctx["activate"]("Закрыть")
    ctx["wait"](QR)


def native_known_receiver(ctx, endpoint, filename):
    # Receiver-side evidence, not a claim about a second Android UI or mDNS.
    browser, port, pin, name = endpoint
    identity = secrets.token_hex(32)  # disposable client key, NEVER written to artifacts
    device = "Nexus QA native peer"
    client, old_fwd = None, ctx["shell_forward"](port)
    try:
        client = PinnedNative(browser.hostname, port, old_fwd, pin)
        client.request("GET", "/files", expect_failure=True)
        pair = client.request("POST", "/pair", {"name": device, "deviceKey": identity,
                                                  "automatic": False})["id"]
        assert client.request("GET", "/pair/" + pair).get("token") is None
        v, _ = ctx["wait"]("Разрешить", attempts=10)
        values = " ".join(z for n in v.iter("node") for z in ctx["words"](n))
        assert device in values and pair[:6].upper() in values and "запомнить устройство" in values
        # Actual approval UI with the same code and generated disposable peer,
        # record only public display; no device key/session credential output.
        ctx["snap"]("transfer-native-approval", v)
        ctx["activate"]("Разрешить")
        result = approved_pair(client, pair)
        assert result["trusted"] is True and result["token"]
        client.credential = result["token"]
        previous_credential = client.credential
        assert client.request("GET", "/space")["free"] > 0
    finally:
        remove_forward(ctx, old_fwd)

    ctx["activate"](STOP)
    ctx["wait"](INACTIVE)
    ctx["snap"]("transfer-native-stopped")
    # Explicit restart: re-scan the new REAL QR rather than assuming old port.
    ctx["activate"](START)
    v, _ = ctx["wait"](QR, attempts=14)
    assert ctx["matches"](v, ACTIVE)
    browser2, port2, pin2, name2 = capture_receiver(ctx, "transfer-native-reopened", v)
    assert pin2 == pin and name2 == name, "Receiver identity changed after reopening"
    new_fwd = ctx["shell_forward"](port2)
    try:
        client = PinnedNative(browser2.hostname, port2, new_fwd, pin2)
        client.credential = previous_credential
        client.request("GET", "/files", expect_failure=True)
        client.credential = None
        # Only same identity can auto-reconnect; unexpected approval is a fail,
        # never clicked when testing automatic pairing.
        pair = client.request("POST", "/pair", {"name": device, "deviceKey": identity,
                                                "automatic": True})["id"]
        result = approved_pair(client, pair)
        assert result["trusted"] is True and result["token"], "Known peer did not reconnect automatically"
        assert not ctx["matches"](ctx["ui"](), "Разрешить"), "Automatic re-pair displayed an approval"
        client.credential = result["token"]
        payload = bytes((i * 13 + 19) % 251 for i in range(65437))
        proof = upload_two_chunks(ctx, client, filename, payload, native=True)
        proof.update(realUiPairing=True, samePinnedIdentity=True, oldSessionRejected=True,
                     automaticRePairNoApproval=True, endpointReReadFromRealQr=True,
                     firstNativePort=port, nextNativePort=port2, publicCertificateSha256=pin2,
                     scope="signed receiver with real pinned native protocol client; not two Android UIs or mDNS")
        (ctx["out"] / "transfer-native-known-proof.json").write_text(json.dumps(proof, indent=2))
        ctx["events"].append({"check": "receiver-known-native-reconnect", "status": "pass",
                              "bytes": proof["bytes"], "sha256": proof["sha256"]})
        return proof
    finally:
        remove_forward(ctx, new_fwd)


def phone_primary_send_visible(ctx):
    """Primary file action remains fully visible in Send mode without scrolling."""
    v = ctx["snap"]("transfer-send-initial")
    assert len(ctx["matches"](v, "Выбрать файлы")) == 1
    n = ctx["target_for"](v, ctx["matches"](v, "Выбрать файлы")[0])
    l,t,r,b = ctx["bounds"](n)
    assert n.get("clickable") == "true"
    tabs = [m for tag in ("STORAGE","TRANSFER","LINKS","SETTINGS")
            for m in ctx["matches"](v, "@hub-tab-" + tag)]
    assert len(tabs) == 4
    bar_top = min(ctx["bounds"](n)[1] for n in tabs)
    density = int(re.findall(r"(?m)^(?:Override|Physical) density:\s*(\d+)",
                            ctx["shell"]("wm","density"))[-1])
    frame = ctx["images"][-1]
    h_dp = (b-t)*160/density
    assert 0<=l<r<=frame["width"] and 0<=t<b<=bar_top<=frame["height"], "Send action overlaps nav"
    assert h_dp >= 46.5, "Send action touch target clipped"
    ctx["events"].append({"check":"phone-primary-send-visible","status":"pass",
                          "bounds":[l,t,r,b],"heightDp":h_dp,"navTop":bar_top})


def history_contains(ctx, filename):
    ctx["nav"]("Настройки")
    # Existing real Settings category (not a duplicated button).
    ctx["select_category"]("Хранилище")
    ctx["activate"]("История передач")
    v, _ = ctx["wait"]("~Записей:")
    assert ctx["matches"](v, "История передач")
    for _ in range(4):
        if any(s.endswith("/" + filename) for n in v.iter("node") for s in ctx["words"](n)):
            break
        v = ctx["ui"]()
    assert any(s.endswith("/" + filename) for n in v.iter("node") for s in ctx["words"](n)), \
        "Received fixture absent from actual history"
    ctx["snap"]("transfer-history")
    ctx["key"](4)
    v = ctx["wait_destination"](("Анализ памяти",),root_settings=True)
    assert not ctx["matches"](v, "~Записей:"), "Back did not close history"
    if ctx["tv"]:
        f = ctx["focus"](v)
        candidates = ctx["matches"](v, "История передач")
        assert candidates and f is not None and ctx["hit"](f, ctx["target_for"](v, candidates[0])), \
            "Back lost focus of actual transfer history action"
    ctx["nav"]("Передача")
    if not ctx["matches"](ctx["ui"](), QR):
        choose_mode(ctx, RECEIVE)
    ctx["wait"](QR)


def verify_transfer(ctx):
    role = ctx["a"].role
    ctx["launch"]()
    ctx["nav"]("Передача")
    v = ctx["snap"]("transfer-initial")
    assert ctx["matches"](v, "@transfer.mode.receive") and ctx["matches"](v, "@transfer.mode.send"), "Both primary transfer modes must exist"
    # Preserve the old initial viewport CTA geometry, now on explicit Send mode.
    if role == "phone":
        choose_mode(ctx, SEND)
        phone_primary_send_visible(ctx)
    _, v = receiver_ready(ctx, navigate=False)
    endpoint = capture_receiver(ctx, "transfer-enabled", v)
    browser = endpoint[0]
    filename = "nexus-fixture-" + role + ".bin"
    payload = bytes(i % 251 for i in range(32017))
    ctx["check_adb_binary_transport"](payload)
    proof = browser_receive(ctx, browser, filename, payload, "Nexus QA disposable browser")
    (ctx["out"] / "transfer-real-browser-proof.json").write_text(json.dumps(proof, indent=2))
    ctx["events"].append({"check":"receiver-approved-exact-bytes","status":"pass",
                          "bytes":proof["bytes"],"sha256":proof["sha256"],
                          "offsets":proof["offsets"]})
    # One physical emulator only. Real signed app receiver with independent native
    # TLS protocol client and known-device identity, not claimed as app-to-app UI.
    if role == "phone":
        browser_dom_if_available(ctx, endpoint, role)
        native_known_receiver(ctx, endpoint, "nexus-known-peer-" + role + ".bin")
        if shutil.which("node"):
            ctx["cmd"](["node", "--check", "app/src/main/assets/transfer/app.js"])
        else:
            ctx["issues"].append("Node runtime absent; browser JS syntax check unavailable")
    history_contains(ctx, filename)
    ctx["activate"]("Полученные файлы")
    ctx["wait"](filename)
    ctx["snap"]("transfer-received")
    ctx["key"](4)
    if ctx["tv"]:
        # Security details and both URLs were checked in read_additional above.
        # Receive folder settings are still functional (new compact shortcut).
        ctx["activate"]("Папка приёма")
        ctx["wait"]("Папка приёма")
        ctx["snap"]("transfer-folder-dialog")
        ctx["activate"]("Отмена")
        choose_mode(ctx, SEND)
        ctx["activate"]("Выбрать файлы")
        ctx["wait"]("Файлы для отправки")
        ctx["snap"]("transfer-file-picker")
        ctx["activate"]("Встроенная память")
        relative = Path(proof["path"]).relative_to("/sdcard")
        for part in relative.parts[:-1]:
            ctx["activate"]("Папка · " + part)
        ctx["activate"](filename)
        ctx["wait"]("✓ " + filename)
        ctx["snap"]("transfer-file-selected")
        ctx["activate"]("Выбрать (1)")
        ctx["wait"]("Выбрано: 1")
        ctx["snap"]("transfer-ready-to-send")
        ctx["activate"]("Очистить")
        ctx["activate"](MORE)
        ctx["wait"]("Подключиться по адресу")
        ctx["activate"]("Подключиться по адресу")
        ctx["wait_visible_after_ime"](lambda v:ctx["matches"](v,"Адрес приложения HTTPS"), "manual peer address")
        ctx["snap"]("transfer-manual-address")
        ctx["activate"]("Скрыть ввод адреса")
        ctx["activate"]("Закрыть")
        choose_mode(ctx, RECEIVE)
    ctx["activate"](STOP)
    ctx["wait"](INACTIVE)
    ctx["snap"]("transfer-disabled")
