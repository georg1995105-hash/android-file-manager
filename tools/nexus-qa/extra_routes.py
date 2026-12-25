"""Supplementary signed-APK UI smoke using the existing Nexus QA harness.

All fixtures are generated locally for its disposable emulator. This is a visual/
navigation smoke, not a substitute for the existing DeviceSmokeTest, TvMediaTest,
or file-operation regression tests. No cloud login, APK install, settings edits,
or destructive confirmation is performed.
"""
import hashlib
import json
import time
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
    ready, has_video, has_apk = False, False, False

    def extra_fixture_install():
        nonlocal ready, has_video, has_apk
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
        key(66)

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
                key(66)  # exactly one ordinary physical Enter on proved overflow control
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

    def extra_file_actions():
        ensure_folder()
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
            tv_enter_exact("Переименовать")
            def rename_ready(v):
                fields = [n for n in v.iter("node") if n.get("class") == "android.widget.EditText"
                          and n.get("package") == "io.personal.filemanager" and ctx["visible"](n)]
                return fields if matches(v, "Переименовать") and matches(v, "Отмена") and fields else None
            ctx["wait_visible_after_ime"](rename_ready, "actual rename dialog with editable filename and cancel")
        else:
            activate("Переименовать")
            wait("Переименовать", attempts=6)
            wait("Отмена", attempts=6)
        # Only enter and cancel the real rename dialog. No filename or persistent setting is modified.
        snap("extra-file-rename-dialog")
        if tv:
            tv_enter_exact("Отмена")
        else:
            activate("Отмена")
        v, _ = wait(dirname, attempts=8)
        assert folder_reached(v), "Rename cancel did not return to exact fixture folder"

    def tv_current_search_input():
        # Only send text to a real, reachable SearchScreen field or the native IME
        # with its exact current app Search EditorInfo. Do not dismiss that keyboard
        # with Back before typing: the actual TV9 diagnostic returned to the dashboard.
        for _ in range(8):
            v = None
            try:
                v = ui()
            except (AssertionError, RuntimeError, subprocess.SubprocessError, ET.ParseError):
                pass
            native = ctx["native_ime_state"]()
            if native["confirmed"]:
                proof = _current_search_editor(shell("dumpsys", "input_method"))
                if proof:
                    return ("native", v, proof)
            # A focused native keyboard with an unproved editor must not receive
            # text or navigation merely because the background EditText is visible.
            if not native["focused"] and v is not None and matches(v, "Поиск"):
                fields = [n for n in v.iter("node") if n.get("class") == "android.widget.EditText"
                          and n.get("package") == "io.personal.filemanager" and ctx["visible"](n)]
                if fields:
                    return ("app", v, fields[0])
            time.sleep(.35)
        raise AssertionError("Neither actual SearchScreen field nor confirmed current app SEARCH EditorInfo was reachable; no text sent")

    def search_result(v):
        return bool(matches(v, "Поиск") and matches(v, files["text"])
                    and matches(v, "@local-file-row-" + files["text"]) and matches(v, "~Найдено:"))

    def tv_wait_search_result():
        submitted = False
        for attempt in range(14):
            try:
                v = ui()
                if search_result(v):
                    return v
            except (AssertionError, RuntimeError, subprocess.SubprocessError, ET.ParseError):
                pass
            # A native fullscreen input may hide the app's live results. Submit the
            # actual SEARCH editor once with physical Enter, never a blind Back.
            if attempt >= 2 and not submitted and ctx["native_ime_state"]()["confirmed"]:
                proof = _current_search_editor(shell("dumpsys", "input_method"))
                if proof:
                    (ctx["out"] / "extra-tv-search-editor-before-submit.json").write_text(
                        json.dumps(proof, indent=2), encoding="utf-8")
                    key(66)
                    submitted = True
            time.sleep(.35)
        raise AssertionError("Actual indexed SearchScreen result and count did not appear after verified input")

    def extra_search():
        launch()
        nav("Хранилище")
        if tv:
            focus_tv_exact("@nexus-storage-search")
            snap("extra-tv-home-search-focused")
            key(66)  # exactly one ordinary physical Enter on proved search icon
            kind, v, target = tv_current_search_input()
            if kind == "app":
                if target.get("focused") != "true":
                    assert matches(v, "Имя файла"), "Search field not focused and exact placeholder inaccessible"
                    focused = ctx["remote"]("Имя файла", target_box=ctx["bounds"](target))
                    assert ctx["bounds"](focused) == ctx["bounds"](target)
                # If no native IME is active, ordinary Enter on actual visible field
                # is the user gesture to open it. No double action on a current IME.
                if not ctx["native_ime_state"]()["confirmed"]:
                    current = ui()
                    assert any(n.get("class") == "android.widget.EditText" and n.get("package") == "io.personal.filemanager"
                               and n.get("focused") == "true" for n in current.iter("node"))
                    key(66)
                    kind, v, target = tv_current_search_input()
            if kind == "native":
                (ctx["out"] / "extra-tv-search-editor-before-input.json").write_text(
                    json.dumps(target, indent=2), encoding="utf-8")
            else:
                assert v is not None and target.get("focused") == "true", "No actual focused search field"
            shell("input", "text", prefix + "text")
            result = tv_wait_search_result()
            assert search_result(result)
            snap("extra-search-found")
            # Real Back after the result, not before entering text. A second Back is
            # allowed only while the same actual result remains on SearchScreen.
            key(4)
            for _ in range(5):
                v = ui()
                if matches(v, "@nexus-storage-search"):
                    return
                if search_result(v) and not ctx["native_ime_state"]()["confirmed"]:
                    key(4)
                    wait("@nexus-storage-search", attempts=8)
                    return
                time.sleep(.35)
            raise AssertionError("TV Search Back did not return to home after verified result")
        else:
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

    def show_viewer(kind, anchor, screenshot_name):
        ensure_folder()
        activate(files[kind])
        opened, _ = wait(anchor, attempts=12)
        # No redundant uiautomator dump: the phone viewer hides its controls after 3s.
        assert not matches(opened, dirname), "Still showing the file browser"
        try:
            captured = snap(screenshot_name)
        except AssertionError as error:
            if tv or kind not in ("image", "video") or not str(error).startswith("Expected app in foreground: "):
                raise
            # An exact first-use Android education may own the window before capture.
            # Otherwise retain the existing strict resumed-app / actual-media proof.
            if dismiss_fullscreen_education():
                captured = snap(screenshot_name)
                assert matches(captured, files[kind]) and not matches(captured, dirname)
                back_to_folder(kind)
                return
            # A hidden-controls immersive view can temporarily have no app node in
            # uiautomator. Never accept another app, a permission dialog or a resolver.
            resumed = shell("dumpsys", "activity", "activities")
            lines = [line for line in resumed.splitlines() if
                     re.search(r"(?:mResumedActivity|topResumedActivity|ResumedActivity)\s*[:=]", line)]
            assert any(re.search(r"\bio\.personal\.filemanager/[^\s}]+", line) for line in lines), "Viewer app not resumed"
            rects = [ctx["bounds"](n) for n in opened.iter("node")
                     if n.get("package") == "io.personal.filemanager" and ctx["visible"](n)]
            assert rects, "No prior viewer window geometry"
            # Ordinary tap on the middle of the opened media shows its own controls.
            w, h = max(b[2] for b in rects), max(b[3] for b in rects)
            assert w > 0 and h > 0
            shell("input", "tap", w // 2, h // 2)
            captured = snap(screenshot_name)
        assert not matches(captured, dirname), "Screenshot returned to the file browser"
        if kind in ("image", "video"):
            assert matches(captured, files[kind]), "Actual captured viewer lost the fixture filename"
        else:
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
        show_viewer("image", "@tv-media-surface" if tv else "~Изменён:", "extra-photo-viewer")

    def extra_video_viewer():
        show_viewer("video", "@tv-media-surface" if tv else "~Изменён:", "extra-video-viewer")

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
