"""Supplementary signed-APK UI smoke using the existing Nexus QA harness.

All fixtures are generated locally for its disposable emulator. This is a visual/
navigation smoke, not a substitute for the existing DeviceSmokeTest, TvMediaTest,
or file-operation regression tests. No cloud login, APK install, settings edits,
or destructive confirmation is performed.
"""
import hashlib
import json
import time
import threading
import re
import shutil
import struct
import subprocess
import tempfile
import wave
import xml.etree.ElementTree as ET
import zipfile
import zlib
from pathlib import Path


def _png(path):
    def chunk(tag, data):
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data))
    width, height = 128, 80
    rows = bytearray()
    for y in range(height):
        rows.append(0)
        for x in range(width):
            rows.extend((176, 213, 237) if (x // 32 + y // 20) % 2 else (44, 68, 87))
    path.write_bytes(b"\x89PNG\r\n\x1a\n"
                     + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0))
                     + chunk(b"IDAT", zlib.compress(bytes(rows)))
                     + chunk(b"IEND", b""))


def _pdf(path):
    content = b"BT /F1 14 Tf 50 138 Td (Nexus QA disposable PDF) Tj ET"
    objects = (
        b"<< /Type /Catalog /Pages 2 0 R >>",
        b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
        b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 280 200] /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>",
        b"<< /Length " + str(len(content)).encode() + b" >>\nstream\n" + content + b"\nendstream",
        b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
    )
    out = bytearray(b"%PDF-1.4\n")
    offsets = []
    for i, body in enumerate(objects, 1):
        offsets.append(len(out))
        out.extend(f"{i} 0 obj\n".encode() + body + b"\nendobj\n")
    xref = len(out)
    out.extend(f"xref\n0 {len(objects)+1}\n0000000000 65535 f \n".encode())
    for offset in offsets:
        out.extend(f"{offset:010d} 00000 n \n".encode())
    out.extend(f"trailer\n<< /Size {len(objects)+1} /Root 1 0 R >>\nstartxref\n{xref}\n%%EOF\n".encode())
    path.write_bytes(out)


def _media_png_evidence(png, title_box, pinned_video=False, control_box=None):
    """Check that the actual captured PNG still contains the visible white title.

    MediaViewer titles are white; the two synthetic fixtures contain no white
    regions. A hidden-control frame cannot borrow a previous hierarchy's title.
    For the bundled uniform video also inspect actual central decoded-frame pixels,
    tolerating Android's observed video color-range conversion.
    """
    assert png[:8] == b"\x89PNG\r\n\x1a\n"
    w, h, depth, typ, _, _, interlace = struct.unpack(">IIBBBBB", png[16:29])
    assert depth == 8 and typ in (2, 6) and interlace == 0, "Unsupported actual screenshot format"
    bpp = 3 if typ == 2 else 4
    x1, y1, x2, y2 = title_box
    assert 0 <= x1 < x2 <= w and 0 <= y1 < y2 <= h
    if control_box is not None:
        cx1, cy1, cx2, cy2 = control_box
        assert 0 <= cx1 < cx2 <= w and 0 <= cy1 < cy2 <= h
    points = {(w // 4, h // 2), (w // 2, h // 2), (3 * w // 4, h // 2)} if pinned_video else set()
    chunks, i = [], 8
    while i < len(png):
        size = struct.unpack(">I", png[i:i+4])[0]
        if png[i+4:i+8] == b"IDAT":
            chunks.append(png[i+8:i+8+size])
        i += size + 12
    raw = zlib.decompress(b"".join(chunks))
    stride = w * bpp
    assert len(raw) == h * (stride + 1), "Actual screenshot pixel buffer invalid"
    def paeth(a, b, c):
        p = a + b - c
        da, db, dc = abs(p-a), abs(p-b), abs(p-c)
        return a if da <= db and da <= dc else b if db <= dc else c
    prev = bytearray(stride)
    white, control_white, samples = 0, 0, {}
    limit = max([y2] + [yy+1 for _, yy in points] + ([cy2] if control_box is not None else []))
    for y in range(limit):
        f = raw[y*(stride+1)]
        row = bytearray(raw[y*(stride+1)+1:(y+1)*(stride+1)])
        assert f <= 4
        if f:
            for j in range(stride):
                left = row[j-bpp] if j >= bpp else 0
                up = prev[j]
                ul = prev[j-bpp] if j >= bpp else 0
                add = left if f == 1 else up if f == 2 else (left+up)//2 if f == 3 else paeth(left,up,ul)
                row[j] = (row[j] + add) & 255
        if y1 <= y < y2:
            for x in range(x1, x2):
                r,g,b = row[x*bpp:x*bpp+3]
                if min(r,g,b) >= 215 and max(r,g,b)-min(r,g,b) <= 35:
                    white += 1
        if control_box is not None and cy1 <= y < cy2:
            for x in range(cx1, cx2):
                r,g,b = row[x*bpp:x*bpp+3]
                if min(r,g,b) >= 215 and max(r,g,b)-min(r,g,b) <= 35:
                    control_white += 1
        for x, yy in points:
            if yy == y:
                samples[(x, y)] = tuple(row[x*bpp:x*bpp+3])
        prev = row
    # ffmpeg decode of exact 1647-byte fixture gives (46,70,88). Android17 saved
    # frame gives (64,86,104). Match the dark blue field with color-range tolerance.
    center_matches = sum(max(abs(a-b) for a,b in zip(rgb,(46,70,88))) <= 32
                         for rgb in samples.values())
    proof = {"titleWhitePixels":white, "titleVisibleInPng":white >= 20,
             "centerSamples":[list(samples[k]) for k in sorted(samples)],
             "pinnedVideoFrameVisible":not pinned_video or center_matches >= 2}
    if control_box is not None:
        proof.update({"nativeControlWhitePixels": control_white, "nativeControlVisibleInPng": control_white >= 8})
    return proof


def _overlapping_video_frames(frames, observed_start, observed_end):
    """Only screenshots whose real capture interval overlaps the XML read."""
    return [f for f in frames if f[1] <= observed_end and f[2] >= observed_start]


def _paired_video_observation(read_ui, capture_png):
    """Sample actual frames around a single observed hierarchy, not a later stale one."""
    frames, errors = [], []
    stop = threading.Event()

    def capture_worker():
        for i in range(9):
            if stop.is_set():
                break
            before = time.monotonic_ns()
            try:
                png = capture_png()
                frames.append((i, before, time.monotonic_ns(), png))
            except Exception as exc:
                errors.append(f"{type(exc).__name__}: {exc}")
                break
            if stop.wait(.12):
                break

    worker = threading.Thread(target=capture_worker, daemon=True)
    observed_start = time.monotonic_ns()
    worker.start()
    try:
        observed = read_ui()
    finally:
        observed_end = time.monotonic_ns()
        stop.set()
        worker.join(timeout=35)
    if worker.is_alive():
        raise AssertionError("Bounded video screenshot worker did not finish")
    eligible = _overlapping_video_frames(frames, observed_start, observed_end)
    return observed, eligible, observed_start, observed_end, errors


def _silent_video(data):
    """Check a bounded MP4 for a video handler, no audio handler, payload and movie metadata."""
    handlers, top = set(), set()
    def boxes(start, end, depth=0):
        if depth > 8:
            raise ValueError("MP4 boxes nested too deeply")
        pos = start
        while pos < end:
            if end - pos < 8:
                raise ValueError("Incomplete MP4 box")
            size, kind = struct.unpack_from(">I4s", data, pos)
            header = 8
            if size == 1:
                if end - pos < 16:
                    raise ValueError("Incomplete extended MP4 box")
                size = struct.unpack_from(">Q", data, pos + 8)[0]
                header = 16
            elif size == 0:
                size = end - pos
            if size < header or pos + size > end:
                raise ValueError("Invalid MP4 box length")
            body = pos + header
            if depth == 0:
                top.add(kind)
            if kind in (b"moov", b"trak", b"mdia"):
                boxes(body, pos + size, depth + 1)
            elif kind == b"hdlr" and size >= header + 12:
                # Full box version/flags and pre-defined precede the handler_type.
                handlers.add(data[body + 8:body + 12])
            pos += size
    boxes(0, len(data))
    return {b"ftyp", b"moov", b"mdat"} <= top and b"vide" in handlers and b"soun" not in handlers


def _current_search_editor(service):
    """Recognize only current InputMethodManagerService EditorInfo for our Search field.

    Android9 dumps mCurAttribute, not every served editor/history record. IME_ACTION_SEARCH
    is 3, and TYPE_CLASS_TEXT is 1. A previously focused URI/link or any third-party
    editor is not enough to send text.
    """
    lines = service.splitlines()
    heads = [i for i, line in enumerate(lines)
             if re.match(r"^\s*mCurAttribute\s*[:=]", line)]
    if len(heads) != 1:
        return None
    i = heads[0]
    indent = len(lines[i]) - len(lines[i].lstrip())
    block = [lines[i]]
    for line in lines[i+1:i+21]:
        if line.strip() and len(line) - len(line.lstrip()) <= indent:
            break
        block.append(line)
    current = "\n".join(block)
    package = re.search(r"\bpackageName\s*[:=]\s*([A-Za-z0-9_.]+)", current)
    opt = re.search(r"\bimeOptions\s*[:=]\s*(0[xX][0-9A-Fa-f]+|[0-9]+)", current)
    inp = re.search(r"\binputType\s*[:=]\s*(0[xX][0-9A-Fa-f]+|[0-9]+)", current)
    if not package or package.group(1) != "io.personal.filemanager" or not opt or not inp:
        return None
    number = lambda s: int(s, 16) if s.lower().startswith("0x") else int(s, 10)
    if number(opt.group(1)) & 0xFF != 3 or number(inp.group(1)) & 0x0F != 1:
        return None
    return {"package": package.group(1), "imeOptions": opt.group(1),
            "inputType": inp.group(1), "action": "SEARCH"}


def run_extra_routes(ctx, diagnostic_tv=False):
    """Call from visual.py's candidate branch before its manifest is written."""
    a, tv = ctx["a"], ctx["tv"]
    cmd, shell, key, ui = (ctx[k] for k in ("cmd", "shell", "key", "ui"))
    matches, wait, activate, snap = (ctx[k] for k in ("matches", "wait", "activate", "snap"))
    launch, nav, check = (ctx[k] for k in ("launch", "nav", "check"))
    issues = ctx["issues"]
    assert a.role in ("phone", "tablet-landscape", "tablet-portrait", "tv"), a.role
    assert not a.seed_vc67, "extra routes must not modify the legacy upgrade seed"
    assert not diagnostic_tv or (tv and a.role == "tv"), "TV-only diagnostic mode"
    role = a.role
    dirname = "NexusExtra-" + role
    prefix = "nexus-extra-" + role + "-"
    remote_dir = "/sdcard/Download/" + dirname
    files = {kind: prefix + suffix for kind, suffix in {
        "text": "text.txt", "image": "image.png", "pdf": "pages.pdf",
        "archive": "archive.zip", "apk": "package.apk", "audio": "silent.wav",
        "video": "silent.mp4",
    }.items()}
    ready, has_video, has_apk, bundled_video = False, False, False, False

    def extra_fixture_install():
        nonlocal ready, has_video, has_apk, bundled_video
        assert (shell("getprop", "ro.kernel.qemu") == "1"
                or shell("getprop", "ro.boot.qemu") == "1"), "Fixture writes are emulator-only"
        with tempfile.TemporaryDirectory(prefix="nexus-ui-fixtures-") as directory:
            p = Path(directory)
            (p / files["text"]).write_text("Nexus QA disposable text content.\nLine two.\n", encoding="utf-8")
            _png(p / files["image"])
            _pdf(p / files["pdf"])
            with zipfile.ZipFile(p / files["archive"], "w", compression=zipfile.ZIP_DEFLATED) as z:
                z.writestr("nexus-readme.txt", "Nexus QA disposable archive content.\n")
            # Silent PCM, no private or copyrighted recording.
            with wave.open(str(p / files["audio"]), "wb") as w:
                w.setnchannels(1)
                w.setsampwidth(2)
                w.setframerate(16000)
                w.writeframes(b"\x00\x00" * 64000)
            # Capture a valid package-info screen using the installed candidate APK, never install it.
            apk_paths = [line[len("package:"):].strip() for line in shell("pm", "path", "io.personal.filemanager").splitlines()
                         if line.startswith("package:")]
            base = next((path for path in apk_paths if path.endswith("/base.apk")), None)
            try:
                if base and base.startswith("/data/app/"):
                    cmd(["adb", "pull", base, str(p / files["apk"])], limit=45)
                    has_apk = zipfile.is_zipfile(p / files["apk"])
            except (OSError, RuntimeError, subprocess.SubprocessError, AssertionError, ValueError):
                has_apk = False
            if not has_apk:
                issues.append("extra valid APK info unavailable (could not read candidate APK); testing corrupt-package rejection instead")
                (p / files["apk"]).write_bytes(b"Nexus QA deliberately invalid package; never install.")

            # A tiny repository-local synthetic clip avoids depending on a runner/AVD
            # encoder. Verify its exact identity and video-only MP4 structure before use.
            bundled = Path(__file__).resolve().parent / "fixtures" / "silent-h264.mp4"
            if bundled.is_file():
                fixture = bundled.read_bytes()
                assert 500 < len(fixture) <= 4096
                assert hashlib.sha256(fixture).hexdigest() == "852a3cb539be4a840e78dd0cd069958744464b16c294eb98d0ad317e8bd52345", "Silent test fixture identity changed"
                assert _silent_video(fixture), "Bundled test clip is not exclusively video"
                (p / files["video"]).write_bytes(fixture)
                has_video = True
                bundled_video = True
            ffmpeg = shutil.which("ffmpeg") if not has_video else None
            if ffmpeg:
                try:
                    r = subprocess.run([ffmpeg, "-nostdin", "-v", "error", "-f", "lavfi", "-i",
                                    "color=c=0x30485A:s=160x96:r=10", "-t", "8", "-an",
                                    "-c:v", "libx264", "-pix_fmt", "yuv420p", "-movflags", "+faststart",
                                    str(p / files["video"])], capture_output=True, timeout=30)
                    output = p / files["video"]
                    has_video = (r.returncode == 0 and output.is_file()
                                 and 0 < output.stat().st_size <= 2_000_000
                                 and _silent_video(output.read_bytes()))
                except (OSError, subprocess.SubprocessError, ValueError):
                    has_video = False
            shell("mkdir", "-p", remote_dir)
            for path in sorted(p.iterdir()):
                if path.name == files["video"] and not has_video:
                    continue
                cmd(["adb", "push", str(path), remote_dir + "/" + path.name], limit=45)
            if not has_video:
                # The stock Android emulator screenrecord command is silent by default.
                # Use it on the already-disposable Nexus dashboard; never record a
                # physical device, the user's app data, or any secret/auth flow.
                target = remote_dir + "/" + files["video"]
                try:
                    launch()
                    nav("Хранилище")
                    wait("Внутренняя память", attempts=8)
                    cmd(["adb", "shell", "screenrecord", "--size", "320x180",
                         "--time-limit", "3", "--bit-rate", "250000", target], limit=25)
                    local = p / "silent-native-check.mp4"
                    cmd(["adb", "pull", target, str(local)], limit=20)
                    assert local.stat().st_size <= 2_000_000, "Native clip unexpectedly large"
                    nbytes = local.read_bytes()
                    has_video = _silent_video(nbytes)
                    assert has_video, "Native clip is not a valid video-only MP4"
                except (OSError, RuntimeError, subprocess.SubprocessError, AssertionError, ValueError):
                    has_video = False
                    issues.append("extra silent video unavailable (existing runner encoder and stock AVD screenrecord failed); no external or audio fixture substituted")
        # Re-read the unique generated default fixture from the emulator, not the runner copy.
        text = cmd(["adb", "exec-out", "cat", remote_dir + "/" + files["text"]])
        assert text == b"Nexus QA disposable text content.\nLine two.\n"
        # Give Android's public media scanner a normal notification for this new fixture;
        # the app's search reads MediaStore. The positive UI assertion below remains mandatory.
        try:
            shell("am", "broadcast", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE",
                  "-d", "file://" + remote_dir + "/" + files["text"])
        except (OSError, RuntimeError, subprocess.SubprocessError, AssertionError, ValueError):
            issues.append("extra synthetic search fixture scan notification unavailable; search still verified in actual UI")
        ready = True

    def enter_setting(category, item, anchor):
        launch()
        nav("Настройки")
        if category != "Приложение":
            ctx["select_category"](category)
        activate(item)
        wait(anchor, attempts=8)

    def extra_update_screen():
        enter_setting("Приложение", "Версия и обновления", "Обновления")
        wait("~Передача ", attempts=8)
        snap("extra-update-screen")
        # Nothing clicked that can download/install a release.

    def extra_tile_settings():
        enter_setting("Внешний вид", "Главная и размер плиток", "Иконки разделов")
        snap("extra-tile-settings")
        activate("Меню")
        activate("Сбросить всё")
        wait("Сбросить разделы?")
        snap("extra-tile-reset-cancellable-dialog")
        activate("Отмена")
        wait("Иконки разделов")

    def extra_tab_settings():
        enter_setting("Внешний вид", "Навигация и разделы", "Настроить панель")
        snap("extra-tab-settings")

    def folder_header(v):
        # The real BrowserScreen has a noninteractive title plus the Downloads breadcrumb.
        # A same-named folder row in the parent directory is not this screen.
        return bool(matches(v, dirname) and matches(v, "Загрузки/" + dirname))

    def folder_reached(v):
        if not folder_header(v):
            return False
        # A previously restored folder can show its title before lazy rows load.
        shown, _ = wait(tuple(files.values()), attempts=8)
        assert folder_header(shown), "Fixture rows visible outside their browser folder"
        return True

    def other_tablet_fixture(v):
        # The two orientations deliberately share the same installed APK and app data.
        # The recorded portrait failure is a real restored landscape Downloads child,
        # not a missing portrait file. Never mistake the sibling for the requested folder.
        peer_role = {"tablet-portrait": "tablet-landscape",
                     "tablet-landscape": "tablet-portrait"}.get(role)
        if peer_role is None:
            return False
        peer = "NexusExtra-" + peer_role
        return bool(matches(v, peer) and matches(v, "Загрузки/" + peer))

    def enter_from_other_tablet_fixture(v):
        if not other_tablet_fixture(v):
            return False
        # BrowserScreen handles Back within its restored child by moving to its parent.
        # Use the normal Back interaction exactly once, with a real directory breadcrumb
        # as the guard, then activate the *current* orientation's tagged folder row.
        key(4)
        parent, _ = wait("Загрузки", attempts=8)
        assert not other_tablet_fixture(parent), "Back did not leave the previous orientation fixture"
        activate("@local-file-row-" + dirname)
        current, _ = wait(dirname, attempts=8)
        assert folder_reached(current), "Could not enter the current orientation fixture"
        return True

    def ensure_folder():
        # Re-read state after each actual navigation so a restored nonfocusable title
        # never becomes a target, including the other orientation's restored path.
        v = ui()
        if folder_reached(v) or enter_from_other_tablet_fixture(v):
            return
        launch()
        nav("Хранилище")
        activate("Внутренняя память")
        v = ui()
        if folder_reached(v) or enter_from_other_tablet_fixture(v):
            return
        row_tag = "@local-file-row-" + dirname
        if not matches(v, row_tag):
            activate(("Download", "Загрузки"))
            v = ui()
            if folder_reached(v) or enter_from_other_tablet_fixture(v):
                return
        activate(row_tag)
        v, _ = wait(dirname, attempts=8)
        assert folder_reached(v), "Failed to enter fixture folder"

    def active_immersive_education_window():
        # Window identity is specific to Android's fullscreen education, not generic
        # permissions/choosers. Only regard an actual surfaced/visible instance.
        raw = shell("dumpsys", "window", "windows")
        for block in re.split(r"(?m)^\s*Window #\d+ Window\{", raw):
            if ("ImmersiveModeConfirmation" in block.splitlines()[0:1][0]
                    if block.splitlines() else False):
                if ("mHasSurface=true" in block or "isVisible=true" in block
                        or "mViewVisibility=0x0" in block):
                    return True
        return False

    def dismiss_fullscreen_education(view=None):
        # The recorded phone screenshot shows Android's first-use "Viewing full screen"
        # education covering the synthetic photo. Match ONLY its actual title plus
        # actual confirmation text from the same trusted system package.
        if tv:
            return False
        assert shell("getprop", "ro.kernel.qemu") == "1" or shell("getprop", "ro.boot.qemu") == "1"
        known_window = active_immersive_education_window()
        for attempt in range(3 if known_window else 1):
            v = view if attempt == 0 and view is not None else ui()
            for owner in ("com.android.systemui", "android"):
                captions = [n for n in v.iter("node") if n.get("package") == owner
                            and (n.get("text") or n.get("content-desc") or "").strip().casefold() == "viewing full screen"]
                buttons = [n for n in v.iter("node") if n.get("package") == owner
                           and (n.get("text") or n.get("content-desc") or "").strip().casefold() == "got it"]
                if len(captions) != 1 or len(buttons) != 1:
                    continue
                target = ctx["target_for"](v, buttons[0])
                ids = {buttons[0].get("resource-id", ""), target.get("resource-id", "")}
                known_resource = bool(ids & {"android:id/ok", "com.android.systemui:id/ok",
                    "com.android.systemui:id/immersive_mode_confirm_button"})
                if not (known_window or known_resource):
                    continue
                assert target.get("package") == owner and target.get("clickable") == "true"
                shell("input", "tap", *ctx["center"](target))
                # Prove this exact education no longer owns visible UI. No generic approval.
                after = ui()
                if any((n.get("text") or "").strip().casefold() == "viewing full screen"
                       and n.get("package") == owner for n in after.iter("node")):
                    raise AssertionError("Android fullscreen education remained after exact Got it action")
                issues.append("Dismissed Android first-use fullscreen education via its exact system Got it control on disposable AVD")
                return True
        if known_window:
            # Do not guess its button coordinates from the old static screenshot.
            raise AssertionError("ImmersiveModeConfirmation is surfaced, but exact system Viewing full screen/Got it nodes were not accessible")
        return False

    def back_to_folder(kind=None):
        if not tv and kind in ("image", "video"):
            if dismiss_fullscreen_education():
                wait(files[kind], attempts=8)
                snap("extra-" + kind + "-viewer-after-system-education")
        key(4)
        try:
            v, _ = wait(dirname, attempts=8)
            assert folder_reached(v), "Back did not restore fixture browser"
            return
        except AssertionError as first:
            # Preserve the hardware Back check. The earlier phone run proved the
            # full-screen photo, but the strict screenshot guard discarded its
            # post-Back foreground state. Do not relaunch to turn a wrong route into a pass.
            if tv or kind != "image":
                raise
            resumed = shell("dumpsys", "activity", "activities")
            lines = [line for line in resumed.splitlines() if
                     re.search(r"(?:mResumedActivity|topResumedActivity|ResumedActivity)\s*[:=]", line)]
            activities = []
            for line in lines:
                activities.extend(re.findall(r"([A-Za-z0-9_.]+/[A-Za-z0-9_.$]+)", line))
            active_app = any(component.startswith("io.personal.filemanager/") for component in activities)
            # Diagnostic XML is not counted as a passing screenshot. This is a disposable
            # synthetic AVD; retain the actual hierarchy even if it is another app.
            v = None
            try:
                v = ui()
                ET.ElementTree(v).write(ctx["out"] / "diagnostic-photo-after-system-back.xml",
                                        encoding="utf-8", xml_declaration=True)
            except (OSError, ValueError, RuntimeError, subprocess.SubprocessError, AssertionError, ET.ParseError):
                pass
            (ctx["out"] / "diagnostic-photo-after-system-back.txt").write_text(
                "resumed=" + repr(activities) + "\napp=" + str(active_app) + "\n", encoding="utf-8")
            if dismiss_fullscreen_education(v):
                wait(files["image"], attempts=8)
                snap("extra-photo-after-system-education")
                key(4)
                restored, _ = wait(dirname, attempts=8)
                assert folder_reached(restored), "Back did not restore folder after exact Android education"
                return
            # Only if the exact same synthetic image remains in the confirmed app may
            # ordinary viewer navigation continue. A different route, launcher, chooser,
            # missing hierarchy or missing fixture stays a failure, not a fresh launch.
            if not active_app or v is None or folder_header(v) or not matches(v, files["image"]):
                raise AssertionError("Photo hardware Back did not return to fixture folder; actual resumed activities: " + repr(activities)) from first
            if not matches(v, "Назад"):
                image_node = next(n for n in matches(v, files["image"])
                                  if n.get("content-desc") == files["image"])
                x, y = ctx["center"](image_node)
                shell("input", "tap", x, y)
            controls, back_node = wait("Назад", attempts=6)
            assert not folder_header(controls) and matches(controls, files["image"]), "Back control is not on the same captured image"
            assert back_node.get("package") == "io.personal.filemanager"
            target = ctx["target_for"](controls, back_node)
            assert target.get("clickable") == "true"
            shell("input", "tap", *ctx["center"](target))
            v, _ = wait(dirname, attempts=8)
            assert folder_reached(v), "Visible photo Back did not return to exact fixture folder"
            issues.append("Photo fullscreen hardware Back left the same fixture in the confirmed app; the real visible Back control returned to its verified folder. Direct single-key return not proven; diagnostic-photo-after-system-back.* retained.")

    def focus_tv_exact(opts, attempts=8):
        v, label = wait(opts, attempts=attempts)
        target = ctx["target_for"](v, label)
        assert target.get("clickable") == "true" and target.get("focusable") == "true", "TV target must be an independent clickable focus control"
        box = ctx["bounds"](target)
        focused = ctx["remote"](opts, target_box=box)
        assert ctx["bounds"](focused) == box, "TV focus did not land on the exact requested independent control"
        return focused

    def tv_enter_exact(opts):
        # If a menu extends below the viewport, expose the real target with ordinary
        # directional navigation. Then prove actual focus before exactly one Enter.
        v = ui()
        for direction in (20, 19):
            if matches(v, opts):
                break
            for _ in range(5):
                key(direction)
                v = ui()
                if matches(v, opts):
                    break
        assert matches(v, opts), "TV target not reachable by ordinary directional scrolling: " + repr(opts)
        focus_tv_exact(opts)
        key(23)  # real remote OK

    def tv_file_row_actions(name):
        # Reproduce the actual user gesture rather than the old broad focus-graph search
        # for a nested icon. Start from the exact selected file row and prove its focus.
        row_tag = "@local-file-row-" + name
        delete = "Удалить «" + name + "»"
        actions = "Действия с «" + name + "»"
        focus_tv_exact(row_tag)
        snap("extra-tv-exact-file-row-focused")
        for step in (1, 2):
            key(22)  # physical RIGHT
            v = ui()
            current = ctx["focus"](v)
            action_nodes = matches(v, actions)
            delete_nodes = matches(v, delete)
            action_boxes = [ctx["bounds"](ctx["target_for"](v, n)) for n in action_nodes]
            delete_boxes = [ctx["bounds"](ctx["target_for"](v, n)) for n in delete_nodes]
            actual = ctx["bounds"](current) if current is not None else None
            if actual in action_boxes:
                snap("extra-tv-exact-actions-focused")
                key(23)  # ordinary D-pad Center on proved overflow control
                return
            if step == 1 and actual in delete_boxes:
                snap("extra-tv-file-delete-focus-right")
                continue
            # This is real D-pad behavior of this exact installed APK, not a harness
            # fallback. Preserve independent focus geometry and fail if RIGHT cannot
            # reach the icon along the row's visible order.
            snap("extra-tv-file-right-" + str(step) + "-unexpected-focus")
            raise AssertionError("TV RIGHT from exact file row/action path did not reach independent overflow; actual=" +
                                 repr(actual) + " delete=" + repr(delete_boxes) + " actions=" + repr(action_boxes))
        raise AssertionError("TV overflow did not receive focus after two ordinary RIGHT events")

    def tv_menu_action(opts):
        # The TV-only action panel is a genuine bounded dialog. Its first row
        # and all following actions are ordinary focusable list entries.
        focus_tv_exact("Открыть")
        cursor = []
        for step in range(16):
            v = ui()
            active = ctx["focus"](v)
            assert active is not None, "Actual TV actions dialog has no focused row"
            opts_nodes = matches(v, opts)
            targets = [ctx["target_for"](v, n) for n in opts_nodes]
            cursor.append({"bounds": ctx["bounds"](active),
                           "text": active.get("text", ""), "description": active.get("content-desc", "")})
            if any(ctx["bounds"](active) == ctx["bounds"](n) and n.get("clickable") == "true"
                   for n in targets):
                (ctx["out"] / "extra-tv-actions-focus-path.json").write_text(json.dumps(cursor, indent=2), encoding="utf-8")
                snap("extra-tv-action-rename-focused", observed=v)
                key(23)
                return
            key(20)
        (ctx["out"] / "extra-tv-actions-focus-path.json").write_text(json.dumps(cursor, indent=2), encoding="utf-8")
        raise AssertionError("TV actions list failed to reach exact rename row by ordinary DOWN navigation")

    def extra_file_actions():
        ensure_folder()
        if tv:
            fixture_path = "/sdcard/Download/" + dirname + "/" + files["text"]
            initial_hash = shell("sha256sum", fixture_path).split()[0]
            assert re.fullmatch(r"[a-f0-9]{64}", initial_hash)
        snap("extra-memory-file-browser")
        label = "Действия с «" + files["text"] + "»"
        if tv:
            tv_file_row_actions(files["text"])
        else:
            activate(label)
        # Phone evidence shows a real partially expanded bottom sheet: rename is below
        # the initial viewport, not absent. Capture the sheet, then scroll through it
        # using the normal shared activate() path.
        wait("Открыть", attempts=6)
        sheet = snap("extra-file-actions")
        if not tv and not matches(sheet, "Переименовать"):
            # Actual phone failure: partially expanded sheet with a Drag handle and no
            # scrollable UI node; the generic scroll helper cannot expand it.
            handles = matches(sheet, "Drag handle")
            close = matches(sheet, "Close sheet")
            if handles and close:
                assert len(handles) == 1 and len(close) == 1
                x, y = ctx["center"](handles[0])
                # The actual scrim above the sheet supplies a safe expansion destination.
                # This is the ordinary user swipe on its drag handle, never an action click.
                top = ctx["bounds"](close[0])
                destination = max(top[1] + 8, top[1] + (top[3] - top[1]) // 8)
                assert destination < y
                shell("input", "swipe", x, y, x, destination, 450)
                wait("Открыть", attempts=8)
                snap("extra-file-actions-expanded")
        if tv:
            tv_menu_action("Переименовать")
            def rename_ready(v):
                fields = [n for n in v.iter("node") if n.get("class") == "android.widget.EditText"
                          and n.get("package") == "io.personal.filemanager" and ctx["visible"](n)
                          and n.get("text") == files["text"]]
                return fields if matches(v, "Переименовать") and matches(v, "Отмена") and matches(v, "Готово") and fields else None
            observed, _ = ctx["wait_visible_after_ime"](rename_ready, "actual rename dialog with editable filename and cancel")
            snap("extra-file-rename-dialog", observed=observed)
            # On real API28 r2 Back was consumed without closing Rename.
            # Observe the actual next window: if the same original-name dialog
            # remains, cancel it using exact D-pad focus and a single Center.
            # Never mistake an IME dismissal for completed cancellation.
            key(4)
            for _ in range(8):
                current = ui()
                if folder_reached(current):
                    break
                if rename_ready(current):
                    snap("extra-tv-rename-after-first-back", observed=current)
                    tv_enter_exact("Отмена")
                    break
                time.sleep(.25)
            else:
                raise AssertionError("Original rename dialog or fixture folder not observed after real Back")
        else:
            activate("Переименовать")
            wait("Переименовать", attempts=6)
            wait("Отмена", attempts=6)
            snap("extra-file-rename-dialog")
            activate("Отмена")
        v, _ = wait(dirname, attempts=8)
        assert folder_reached(v), "Rename cancel did not return to exact fixture folder"
        if tv:
            assert matches(v, files["text"]) and shell("sha256sum", fixture_path).split()[0] == initial_hash, "Cancel must preserve original name and bytes"
            snap("extra-tv-cancel-preserved-original", observed=v)


    tv_native = None
    def tv_search_editor_evidence():
        # Reuse the native probe already validated by the TV9 link editor.
        # Android9 exposes the active connection as mCurrentTextBoxAttribute
        # or mInputEditorInfo on these builds; mCurAttribute alone is insufficient.
        nonlocal tv_native
        if tv_native is None:
            import runpy
            tv_native = runpy.run_path(str(Path(__file__).with_name("tv_links_probe.py")))
            tv_native["configure"](ctx)
        state = tv_native["native_state"]()
        editor = state["editor"] or {}
        ime = str(editor.get("imeOptions") or "0")
        typ = str(editor.get("inputType") or "0")
        owned = editor.get("owner") == ctx["pkg"] and (state["currentAppWindow"] or state["imeFocusedWindow"])
        search = owned and (int(ime, 0) & 255) == 3 and (int(typ, 0) & 15) == 1
        return {"currentSearchEditor": editor if search else None,
                "currentEditorPresent": bool(editor), "window": state["focusLine"],
                "currentEditorAttributes": editor,
                "native":{"shown":state["imeVisible"], "focused":state["imeFocusedWindow"] and state["imeVisible"],
                          "confirmed":state["imeVisible"]},
                "shownFlags":["mInputShown="+str(state["imeShownField"]).lower()], "windowVisibilityBit":state["imeVisibleBit"]}

    def tv_current_search_input(before):
        # The preceding screenshot/hierarchy proves the actual app search field
        # and physical Center. The old TV9 evidence had the actual IME in the PNG,
        # but uiautomator returned the previous Home hierarchy and window flags
        # were not sufficient to classify that keyboard as confirmed.
        # Require the *current* app Search EditorInfo plus active shown status, not
        # old editor history, stale Home nodes, or any unrelated IME package.
        evidence = []
        for _ in range(10):
            e = tv_search_editor_evidence()
            evidence.append(e)
            proof = e["currentSearchEditor"]
            # A preceding editor may leave shown flags behind. The field was
            # proved in the app before the gesture and the EditorInfo must now
            # be current, match the app and SEARCH action.
            if proof and e["native"]["shown"]:
                (ctx["out"] / "extra-tv-search-editor-before-input.json").write_text(
                    json.dumps({"before": before, "after": e}, indent=2), encoding="utf-8")
                return proof
            time.sleep(.35)
        (ctx["out"] / "extra-tv-search-editor-unavailable.json").write_text(
            json.dumps({"before": before, "attempts": evidence}, indent=2), encoding="utf-8")
        raise AssertionError("Exact TV Search field was activated, but no current app SEARCH editor with a shown native input was proved; no text sent")

    def tv_primary_path(path):
        # Android9 shell readlink -f can fail after ADB already proved the
        # exact file bytes. The device is a single-user disposable emulator.
        # Compare absolute names in the same known emulated-primary mount,
        # not arbitrary suffix matches or guessed provider locations.
        if not path.startswith("/") or any(p in (".", "..") for p in path.split("/")):
            return None
        for alias in ("/storage/emulated/0", "/storage/self/primary", "/sdcard", "/mnt/sdcard", "/storage/emulated/legacy"):
            if path.startswith(alias + "/"):
                suffix = path[len(alias):]
                if "//" not in suffix and not suffix.endswith("/"):
                    return "/storage/emulated/0" + suffix
        return None

    def tv_media_row_fields(line):
        # Android content tool can print columns in a different order and
        # prefix the first field with Row: N. The query itself is name-scoped.
        body = re.sub(r"^\s*Row:\s*\d+\s*", "", line)
        return dict((key, value.strip()) for key, value in re.findall(
            r"(?:^|,\s*)(_data|_display_name|mime_type)\s*=\s*(.*?)(?=,\s*(?:_data|_display_name|mime_type)\s*=|$)", body))

    def tv_search_index_evidence(filename, path, payload, phase, attempts=16):
        # Read-only provider evidence is diagnostic, not a substitute for the
        # APK's own actual Search result. Never manufacture a MediaStore row.
        assert tv and shell("getprop", "ro.build.version.sdk") == "28"
        assert shell("getprop", "ro.kernel.qemu") == "1" or shell("getprop", "ro.boot.qemu") == "1"
        from shlex import quote
        assert re.fullmatch(r"[A-Za-z0-9._-]+", filename), "Unexpected fixture name"
        actual = ctx["read_device_binary"](path, payload)
        assert actual == payload, "Search fixture bytes differ: " + filename
        canonical = tv_primary_path(path)
        assert canonical and canonical.endswith("/" + filename), "Unexpected primary-storage fixture path"
        assert ctx["read_device_binary"](canonical, payload) == payload, "Canonical primary path bytes differ"
        permissions = shell("dumpsys", "package", "io.personal.filemanager")
        grants = {k: bool(re.search(r"(?m)^\s*android\.permission\." + k + r": granted=true(?:,|$)", permissions))
                  for k in ("READ_EXTERNAL_STORAGE", "WRITE_EXTERNAL_STORAGE")}
        assert all(grants.values()), "Android9 search/transfer runtime grants not present"
        proof_file = ctx["out"] / "extra-tv-search-index-evidence.json"
        previous = json.loads(proof_file.read_text()) if proof_file.exists() else []
        proof = {"phase": phase, "file": filename, "physicalPath": path,
                 "canonicalPath": canonical, "bytes": len(actual),
                 "sha256": hashlib.sha256(actual).hexdigest(), "runtimeGrants": grants,
                 "mediaStoreRows": [], "indexed": False, "providerObservations": []}
        query = ["adb", "shell", "content", "query", "--uri", "content://media/external/file",
                 "--projection", "_data:_display_name:mime_type", "--where",
                 quote("_display_name='" + filename + "'")]
        try:
            for attempt in range(attempts):
                try:
                    result = subprocess.run(query, capture_output=True, timeout=8)
                except subprocess.TimeoutExpired:
                    proof["providerObservations"].append({"attempt": attempt+1, "error":"content query timed out"})
                    break
                raw = result.stdout.decode(errors="replace").strip()
                err = result.stderr.decode(errors="replace").strip()
                # Only keep our own exact fixture and provider diagnostic text.
                # If an Android build ignores WHERE, don't persist unrelated rows.
                pairs = [(line.strip(), tv_media_row_fields(line)) for line in raw.splitlines()]
                rows = [(line, fields) for line, fields in pairs if fields.get("_display_name") == filename]
                other = sum(bool(fields) for _, fields in pairs) - len(rows)
                diagnostic = "\n".join(line for line, fields in pairs if not fields and not re.match(r"^\s*Row:",line))[:500]
                proof["mediaStoreRows"] = [line for line, _ in rows]
                observation = {"attempt": attempt+1, "returncode":result.returncode,
                               "scopedRows":proof["mediaStoreRows"],"otherRowsOmitted":other,
                               "stdoutDiagnostic":diagnostic,"stderrDiagnostic":err[:500]}
                if not proof["providerObservations"] or (
                    {k:v for k,v in proof["providerObservations"][-1].items() if k != "attempt"} !=
                    {k:v for k,v in observation.items() if k != "attempt"}):
                    proof["providerObservations"].append(observation)
                proof["attempts"] = attempt+1
                if result.returncode or re.search(r"(?i)(error while accessing provider|securityexception|permission denial|illegalargumentexception|no content provider)", diagnostic+"\n"+err):
                    proof["providerQueryError"] = (diagnostic+"\n"+err)[:500]
                    break
                for _, fields in rows:
                    row_path = fields.get("_data","")
                    mime = fields.get("mime_type","").strip()
                    if tv_primary_path(row_path) == canonical and mime.lower() not in ("", "null", "none"):
                        assert ctx["read_device_binary"](row_path, payload) == payload, "MediaStore row does not refer to exact fixture bytes"
                        proof["indexed"] = True
                        proof["mime"] = mime
                        return True
                time.sleep(.65)
            return False
        finally:
            proof_file.write_text(json.dumps(previous + [proof], ensure_ascii=False, indent=2), encoding="utf-8")

    def tv_receive_search_fixture():
        # Current real signed UI and same QR/browser protocol as transfer_view;
        # use its real receiver file for the existing indexed-search assertion.
        from transfer_probe import receiver_ready, capture_receiver, browser_receive, stop_receiver
        filename = prefix + "received-search.txt"
        payload = b"Nexus QA real browser transfer for indexed filename search.\n"
        started, v = receiver_ready(ctx)
        endpoint = None
        try:
            endpoint = capture_receiver(ctx, "extra-tv-search-receiver", v)
            browser = endpoint[0]
            proof = browser_receive(ctx, browser, filename, payload,
                                    "Nexus QA disposable search browser")
            (ctx["out"] / "extra-tv-received-search-proof.json").write_text(
                json.dumps(proof, ensure_ascii=False, indent=2), encoding="utf-8")
        finally:
            if started:
                stop_receiver(ctx, endpoint)
        return filename, proof["path"], payload

    def search_result(v, wanted, query):
        count = any(re.search(r"^Найдено: [1-9]\d* файл", w)
                    for n in v.iter("node") for w in ctx["words"](n))
        entered = any(n.get("class") == "android.widget.EditText" and n.get("visible-to-user", "true") == "true"
                      and n.get("text") == query for n in v.iter("node"))
        return bool(matches(v, "Поиск") and entered and count and matches(v, wanted)
                    and matches(v, "@local-file-row-" + wanted))

    def tv_wait_search_result(wanted, query, suffix=""):
        submitted = False
        for attempt in range(14):
            v = None
            try:
                v = ui()
            except (AssertionError, RuntimeError, subprocess.SubprocessError, ET.ParseError):
                pass
            e = tv_search_editor_evidence()
            # Submit once through the real keyboard's SEARCH editor after typing.
            # No extra IME action if the native surface already closed.
            if not submitted and e["currentSearchEditor"] and e["native"]["shown"]:
                (ctx["out"] / ("extra-tv-search-editor-before-submit" + suffix + ".json")).write_text(
                    json.dumps(e, indent=2), encoding="utf-8")
                key(66)
                submitted = True
                time.sleep(.35)
                continue
            # Android9 may leave mInputShown and surface flags stale. A verified
            # actual result hierarchy with a non-focused native keyboard wins.
            if v is not None and search_result(v, wanted, query) and not e["native"]["focused"]:
                return v
            time.sleep(.35)
        raise AssertionError("Actual indexed SearchScreen result and count did not appear after verified input for " + wanted)

    def tv_search_file(wanted, query, suffix="", received_path=None, received_payload=None):
        launch()
        nav("Хранилище")
        focus_tv_exact("@nexus-storage-search")
        snap("extra-tv-home-search-focused" + suffix)
        key(23)  # ordinary remote OK on the actual home search button
        v, tagged = wait("@nexus-search-field", attempts=10)
        assert matches(v, "Поиск") and matches(v, "Имя файла") and not matches(v, "@nexus-storage-search"), "TV Search must render its own field before IME"
        field = ctx["target_for"](v, tagged)
        assert field.get("focusable") == "true", "TV Search field is not focusable"
        focused = ctx["remote"]("@nexus-search-field", target_box=ctx["bounds"](field))
        assert ctx["bounds"](focused) == ctx["bounds"](field), "TV input did not get exact focus"
        before = tv_search_editor_evidence()
        assert not before["native"]["focused"], "TV Search opened a focused keyboard before the user's OK"
        snap("extra-tv-search-before-edit" + suffix)
        key(23)  # activate the real editable field, not a second home action
        tv_current_search_input(before)
        # Keep each real editor state even when both indexed fixtures are tested.
        if suffix:
            proof = ctx["out"] / "extra-tv-search-editor-before-input.json"
            if proof.exists(): proof.rename(ctx["out"] / ("extra-tv-search-editor-before-input" + suffix + ".json"))
        shell("input", "text", query)
        result = tv_wait_search_result(wanted, query, suffix)
        assert search_result(result, wanted, query)
        snap("extra-search-found" + suffix, observed=result)
        if received_path is not None:
            # Positive evidence for the actual committed TXT, not merely a
            # matching label. Open the exact Search row using D-pad OK.
            assert received_payload is not None and received_path.endswith("/" + wanted)
            row_tag = "@local-file-row-" + wanted
            focus_tv_exact(row_tag)
            snap("extra-tv-search-result-focused" + suffix)
            key(23)
            lines = received_payload.decode("utf-8").splitlines()
            assert lines
            viewer, _ = wait(lines[0], attempts=12)
            assert matches(viewer, wanted) and matches(viewer, "~UTF-8") and not matches(viewer, "@nexus-search-field")
            assert all(matches(viewer, line) for line in lines if line), "Actual Search-opened TXT content differs from receipt"
            snap("extra-tv-search-result-opened" + suffix, observed=viewer)
            actual = ctx["read_device_binary"](received_path, received_payload)
            assert actual == received_payload, "Opened receipt bytes differ"
            (ctx["out"] / "extra-tv-search-open-proof.json").write_text(json.dumps({
                "file":wanted,"query":query,"path":received_path,"bytes":len(actual),
                "sha256":hashlib.sha256(actual).hexdigest(),"actualSearchResult":True,
                "realDpadOpen":True,"viewerExactContent":True}, ensure_ascii=False, indent=2), encoding="utf-8")
            key(4)
            for _ in range(10):
                result = ui()
                if search_result(result, wanted, query):
                    break
                time.sleep(.35)
            assert search_result(result, wanted, query), "Back from opened receipt lost actual Search result"
            snap("extra-tv-search-result-returned" + suffix, observed=result)
        # Real Back after the result, not before entering text. A second Back is
        # allowed only while the same actual result remains on SearchScreen.
        key(4)
        for _ in range(5):
            v = ui()
            if matches(v, "@nexus-storage-search"):
                return
            if search_result(v, wanted, query) and not ctx["native_ime_state"]()["focused"]:
                key(4)
                wait("@nexus-storage-search", attempts=8)
                return
            time.sleep(.35)
        raise AssertionError("TV Search Back did not return to home after verified result")

    def extra_search():
        if tv:
            # The prior adb-created fixture physically exists but its old broadcast
            # never proved it was indexed. Query first, then retry the documented
            # scan at its real canonical file URI only if the row is absent.
            name = files["text"]
            path = remote_dir + "/" + name
            payload = b"Nexus QA disposable text content.\nLine two.\n"
            indexed = tv_search_index_evidence(name, path, payload, "adb-created-before-rescan", attempts=2)
            if not indexed:
                from shlex import quote
                canonical = tv_primary_path(path)
                assert canonical, "Exact primary-storage scan URI unavailable"
                shell("am", "broadcast", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE",
                      "-d", quote("file://" + canonical))
                indexed = tv_search_index_evidence(name, path, payload, "adb-created-after-canonical-rescan", attempts=12)

            # A real committed ordinary transfer is mandatory regardless of the
            # adb-created fixture's scanner behavior. This uses the application's
            # normal receiver-side MediaScannerConnection, not a harness insertion.
            received, received_path, received_payload = tv_receive_search_fixture()
            received_indexed = tv_search_index_evidence(received, received_path, received_payload,
                                                        "normal-transfer-receipt", attempts=22)
            # Mandatory actual user scenario first. The exact named receipt
            # exists and bytes match; Search must render its real result.
            # A shell provider observation may be unavailable on Android9.
            # Do NOT skip this check or substitute a different media fixture.
            tv_search_file(received, prefix + "received-search",
                           received_path=received_path, received_payload=received_payload)
            if not received_indexed:
                issues.append("Shell MediaStore row/MIME not visible on API28 for the exact real receipt; actual app Search result (name/query/count/row) passed. Scoped raw provider evidence retained.")
            if indexed:
                tv_search_file(name, prefix + "text", "-adb")
            else:
                issues.append("ADB-created text file remains unindexed/invisible to shell on API28; no positive search claim for that fixture. Actual real received TXT Search is mandatory and passed.")
        else:
            launch()
            nav("Хранилище")
            activate("Поиск локальных файлов")
            wait("Имя файла", attempts=8)
            activate("Имя файла")
            shell("input", "text", prefix + "text")
            if "dismiss_ime_if_visible" in ctx:
                ctx["dismiss_ime_if_visible"]()
            else:
                state = shell("dumpsys", "input_method")
                if "mInputShown=true" in state or "mIsInputViewShown=true" in state:
                    key(4)
            wait(files["text"], attempts=15)
            assert matches(ui(), "~Найдено:"), "Search results did not render count"
            snap("extra-search-found")

    def _media_title(v, kind):
        if folder_header(v) or not matches(v, "Назад") or not matches(v, "~Изменён:"):
            return None
        titles = [n for n in v.iter("node") if n.get("package") == "io.personal.filemanager"
                  and n.get("text") == files[kind] and ctx["visible"](n)]
        if len(titles) != 1:
            return None
        if kind == "video":
            # These real player controls exist only for videoActive && error==null.
            times = [n.get("text") for n in v.iter("node")
                     if n.get("package") == "io.personal.filemanager" and ctx["visible"](n)
                     and re.fullmatch(r"[0-9]+:[0-9]{2}(?::[0-9]{2})?", n.get("text") or "")]
            positive = any(any(int(p) > 0 for p in word.split(":")) for word in times)
            if (not matches(v, ("Пауза", "Воспроизвести")) or len(times) < 2 or not positive
                    or (bundled_video and "0:02" not in times) or matches(v, "Загрузка…")):
                return None
        return titles[0]

    def _actual_media_surface(v, kind):
        if folder_header(v) or matches(v, ("@hub-tab-STORAGE", "@hub-tab-TRANSFER",
                                          "@hub-tab-LINKS", "@hub-tab-SETTINGS", "Имя файла", "~Найдено:")):
            return False
        if matches(v, files[kind]) or matches(v, "@tv-media-surface"):
            return True
        nodes = [n for n in v.iter("node") if n.get("package") == "io.personal.filemanager" and ctx["visible"](n)]
        if not nodes:
            return False
        # The real hidden-controls media state is the full-window horizontal pager.
        # Both captured phone viewers expose this scrollable root, even if video
        # intentionally has no content description when controls are hidden.
        w = max(ctx["bounds"](n)[2] for n in nodes)
        h = max(ctx["bounds"](n)[3] for n in nodes)
        return any(n.get("scrollable") == "true" and ctx["bounds"](n)[2]-ctx["bounds"](n)[0] >= .9*w
                   and ctx["bounds"](n)[3]-ctx["bounds"](n)[1] >= .9*h for n in nodes)

    def _viewer_center(v):
        resumed = shell("dumpsys", "activity", "activities")
        lines = [line for line in resumed.splitlines() if
                 re.search(r"(?:mResumedActivity|topResumedActivity|ResumedActivity)\s*[:=]", line)]
        assert any(re.search(r"\bio\.personal\.filemanager/[^\s}]+", line) for line in lines), "Viewer app not resumed"
        rects = [ctx["bounds"](n) for n in v.iter("node")
                 if n.get("package") == "io.personal.filemanager" and ctx["visible"](n)]
        assert rects
        w, h = max(b[2] for b in rects), max(b[3] for b in rects)
        assert w > 0 and h > 0
        return w // 2, h // 2

    def _show_paired_mobile_video(screenshot_name):
        # The player's ordinary controls auto-hide even while paused. Pause/Play
        # refreshes the normal interaction timer, but screenshot sampling still has
        # to overlap the real hierarchy read to avoid a hidden-controls race.
        ensure_folder()
        activate(files["video"])
        best = None
        last = None
        pause_attempted = False
        resume_attempted = False

        def finalize(candidate):
            v, png, proof = candidate
            proof.update({"pauseAttempted": pause_attempted, "resumeAttempted": resume_attempted})
            (ctx["out"] / (screenshot_name+"-actual-state.json")).write_text(
                json.dumps(proof, indent=2), encoding="utf-8")
            snap(screenshot_name, observed=v, png=png)
            back_to_folder("video")

        for attempt in range(7):
            v, frames, start, end, capture_errors = _paired_video_observation(ui, ctx["capture_png"])
            title = _media_title(v, "video")
            controls = [n for n in matches(v, ("Пауза", "Воспроизвести"))
                        if n.get("package") == "io.personal.filemanager" and ctx["visible"](n)]
            if title is not None and len(controls) == 1:
                control = controls[0]
                label = next((x for x in (control.get("text"), control.get("content-desc"))
                              if x in ("Пауза", "Воспроизвести")), None)
                assert label is not None
                title_box = ctx["bounds"](title)
                control_box = ctx["bounds"](control)
                times = [n.get("text") for n in v.iter("node") if
                         n.get("package") == "io.personal.filemanager" and ctx["visible"](n)
                         and re.fullmatch(r"[0-9]+:[0-9]{2}(?::[0-9]{2})?", n.get("text") or "")]
                duration = max(int(t.split(":")[-1]) + 60*int(t.split(":")[-2]) for t in times)
                positions = [t for t in times if int(t.split(":")[-1]) + 60*int(t.split(":")[-2]) < duration]
                action = None
                if label == "Пауза" and not pause_attempted:
                    action = "pause"
                    pause_attempted = True
                elif label == "Воспроизвести" and not pause_attempted and not resume_attempted:
                    action = "resume"
                    resume_attempted = True
                if action:
                    # Only the ordinary, actually observed native control. If it
                    # has hidden since the XML read this is merely a normal tap;
                    # any resulting state still has to be independently proved.
                    l,t,r,b = control_box
                    assert r > l and b > t
                    shell("input", "tap", (l+r)//2, (t+b)//2)
                for seq, frame_start, frame_end, png in frames:
                    proof = _media_png_evidence(png, title_box, bundled_video, control_box)
                    proof.update({"fixture": files["video"], "observedTitleBounds": title_box,
                                  "timeline": times, "nativePlayerControl": label,
                                  "observedControlBounds": control_box,
                                  "pauseActionConfirmed": bool(pause_attempted and label=="Воспроизвести"
                                                               and positions),
                                  "pairTimingMs": {
                                      "xmlStart": 0, "xmlEnd": (end-start)//1_000_000,
                                      "pngStart": (frame_start-start)//1_000_000,
                                      "pngEnd": (frame_end-start)//1_000_000,
                                      "sequence": seq, "overlap": True}})
                    last = proof
                    if (proof["titleVisibleInPng"] and proof["nativeControlVisibleInPng"]
                            and proof["pinnedVideoFrameVisible"]):
                        best = (v, png, proof)
                        break
                if best is not None and best[0] is v:
                    if action:
                        # Keep the already genuine frame, and make one fresh
                        # observation of the requested normal Play/Pause action.
                        continue
                    finalize(best)
                    return
                if frames:
                    # Failed genuine pair; keep its actual XML and final sampled PNG.
                    stem = ctx["out"] / (f"diagnostic-{screenshot_name}-paired-{attempt}")
                    stem.with_suffix(".png").write_bytes(frames[-1][3])
                    ET.ElementTree(v).write(stem.with_suffix(".xml"), encoding="utf-8", xml_declaration=True)
                    stem.with_suffix(".json").write_text(json.dumps(last or {"captureErrors":capture_errors},
                                                                    indent=2), encoding="utf-8")
                continue
            if dismiss_fullscreen_education(v):
                continue
            if _actual_media_surface(v, "video") and not matches(v, "Назад"):
                shell("input", "tap", *_viewer_center(v))
                continue
            time.sleep(.15)
        if best is not None:
            # Even if the attempted state transition could not be separately
            # proven, an earlier temporally paired visible native control and
            # decoded video frame are actual evidence. Never claim pause success.
            finalize(best)
            issues.append("Mobile video: native Play/Pause action state transition not separately proven; "
                          "actual control/title/frame and exact Back verified")
            return
        raise AssertionError("Unable to capture actual temporally paired named video controls and decoded frame: " + repr(last))


    def show_media_viewer(kind, screenshot_name):
        if kind == "video" and not tv:
            _show_paired_mobile_video(screenshot_name)
            return
        ensure_folder()
        activate(files[kind])
        # Every candidate screenshot has its own real observed hierarchy and exactly
        # one immediate screencap. No second UI dump ages the 3s control interval.
        # If controls actually autohide, show them through the ordinary media tap.
        # The PNG's visible title pixels and (for pinned video) decoded center color
        # independently reject a stale hierarchy or black/empty frame.
        last = None
        for attempt in range(6):
            try:
                v = ui()
            except (AssertionError,RuntimeError) as err:
                if not (tv and kind=="video" and ctx.get("vc78",lambda:False)() and "No live interactive application window" in str(err)):
                    raise
                # A stale/empty window never counts as success. Reacquire from the
                # real launcher after foreground transitions; do not make a fake tree.
                time.sleep(.28)
                continue
            title = _media_title(v, kind)
            if title is not None:
                png = ctx["capture_png"]()
                proof = _media_png_evidence(png, ctx["bounds"](title), kind == "video" and bundled_video)
                proof.update({"fixture": files[kind], "observedTitleBounds": ctx["bounds"](title),
                              "timeline": [n.get("text") for n in v.iter("node") if
                                           re.fullmatch(r"[0-9]+:[0-9]{2}(?::[0-9]{2})?", n.get("text") or "")]})
                last = proof
                if proof["titleVisibleInPng"] and proof["pinnedVideoFrameVisible"]:
                    (ctx["out"] / (screenshot_name+"-actual-state.json")).write_text(
                        json.dumps(proof, indent=2), encoding="utf-8")
                    snap(screenshot_name, observed=v, png=png)
                    back_to_folder(kind)
                    return
                # Preserve actual failed capture as diagnostics, never as success.
                stem = ctx["out"] / ("diagnostic-"+screenshot_name+"-"+str(attempt))
                stem.with_suffix(".png").write_bytes(png)
                ET.ElementTree(v).write(stem.with_suffix(".xml"), encoding="utf-8", xml_declaration=True)
                stem.with_suffix(".json").write_text(json.dumps(proof, indent=2), encoding="utf-8")
                # Re-read real state before any tap. A failed pixel observation may
                # mean auto-hide happened during capture, not that playback failed.
                continue
            if tv and kind=="video" and ctx.get("vc78",lambda:False)() and matches(v,"@tv-media-surface") and not matches(v,"Назад"):
                # Ordinary D-pad Down reveals controls and places focus without pausing.
                key(20)
                continue
            if not tv:
                # The exact Android first-use education is handled only through its
                # actual system UI. No generic approval or hiding the timer.
                if dismiss_fullscreen_education(v):
                    continue
                if _actual_media_surface(v, kind) and not matches(v, "Назад"):
                    shell("input", "tap", *_viewer_center(v))
                    continue
            # A named viewer whose player is still loading needs real playback metadata,
            # not a tap that would hide visible controls. TV never receives touch.
            time.sleep(.25)
        raise AssertionError("Unable to capture actual named media controls and loaded frame: " + repr(last))

    def show_viewer(kind, anchor, screenshot_name):
        ensure_folder()
        activate(files[kind])
        opened, _ = wait(anchor, attempts=12)
        assert not matches(opened, dirname), "Still showing the file browser"
        captured = snap(screenshot_name)
        assert not matches(captured, dirname), "Screenshot returned to the file browser"
        assert matches(captured, anchor), "Actual captured viewer controls not visible"
        back_to_folder(kind)

    def extra_text_viewer():
        show_viewer("text", ("Редактировать", "~UTF-8"), "extra-text-viewer")

    def extra_pdf_viewer():
        show_viewer("pdf", "~Страница 1 из 1", "extra-pdf-viewer")

    def extra_archive_viewer():
        show_viewer("archive", "nexus-readme.txt", "extra-archive-viewer")

    def extra_apk_viewer():
        anchor = "io.personal.filemanager" if has_apk else "~Android не смог прочитать этот APK"
        show_viewer("apk", anchor, "extra-apk-info-only" if has_apk else "extra-apk-invalid-rejected")

    def extra_audio_viewer():
        show_viewer("audio", "Аудиоплеер", "extra-audio-player")

    def extra_photo_viewer():
        show_media_viewer("image", "extra-photo-viewer")

    def extra_video_viewer():
        show_media_viewer("video", "extra-video-viewer")

    if tv and ctx.get("vc78",lambda:False)() and ctx["os"].environ.get("NEXUS_V78_SCOPED_QA")=="1":
        check(extra_fixture_install)
        assert ready and has_video and bundled_video, "Real pinned video fixture is required"
        check(extra_video_viewer)
        return
    if diagnostic_tv:
        # Exact two failing TV user paths only; all original synthetic fixture ordering
        # is retained, no app rebuild/update or extra screens.
        check(extra_fixture_install)
        if not ready:
            issues.append("TV diagnostic file actions/search not executed: exact fixtures unavailable")
            return
        check(extra_file_actions)
        check(extra_search)
        return
    # Independent scopes: fail visibly but continue capturing unaffected destinations.
    for fn in (extra_update_screen, extra_tile_settings, extra_tab_settings, extra_fixture_install):
        check(fn)
    if not ready:
        issues.append("extra search/browser/viewers not executed because disposable fixtures were not proven")
        return
    for fn in (extra_file_actions, extra_search, extra_text_viewer, extra_pdf_viewer, extra_archive_viewer,
               extra_apk_viewer, extra_audio_viewer, extra_photo_viewer):
        check(fn)
    if has_video:
        check(extra_video_viewer)
    # This intentionally does not open Drive OAuth, a system installer, share or destructive actions.
    # Vault protected views and transfer/history remain the primary visual harness's responsibility.
