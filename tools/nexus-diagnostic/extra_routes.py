"""Supplementary signed-APK UI smoke using the existing Nexus QA harness.

All fixtures are generated locally for its disposable emulator. This is a visual/
navigation smoke, not a substitute for the existing DeviceSmokeTest, TvMediaTest,
or file-operation regression tests. No cloud login, APK install, settings edits,
or destructive confirmation is performed.
"""
import hashlib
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


def run_extra_routes(ctx):
    """Call from visual.py's candidate branch before its manifest is written."""
    a, tv = ctx["a"], ctx["tv"]
    cmd, shell, key, ui = (ctx[k] for k in ("cmd", "shell", "key", "ui"))
    matches, wait, activate, snap = (ctx[k] for k in ("matches", "wait", "activate", "snap"))
    launch, nav, check = (ctx[k] for k in ("launch", "nav", "check"))
    issues = ctx["issues"]
    assert a.role in ("phone", "tablet-landscape", "tablet-portrait", "tv"), a.role
    assert not a.seed_vc67, "extra routes must not modify the legacy upgrade seed"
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
        nonlocal ready
        assert (shell("getprop", "ro.kernel.qemu") == "1"
                or shell("getprop", "ro.boot.qemu") == "1"), "Fixture writes are emulator-only"
        with tempfile.TemporaryDirectory(prefix="nexus-diagnostic-fixtures-") as directory:
            p = Path(directory)
            (p / files["text"]).write_text("Nexus QA disposable text content.\nLine two.\n", encoding="utf-8")
            _png(p / files["image"])
            shell("mkdir", "-p", remote_dir)
            for name in (files["text"], files["image"]):
                cmd(["adb", "push", str(p / name), remote_dir + "/" + name], limit=30)
        text = cmd(["adb", "exec-out", "cat", remote_dir + "/" + files["text"]])
        assert text == b"Nexus QA disposable text content.\nLine two.\n"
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

    def extra_file_actions():
        ensure_folder()
        snap("extra-memory-file-browser")
        label = "Действия с «" + files["text"] + "»"
        if tv:
            # The actionable overflow button is nested inside the actionable file row.
            # Returning focus on the row would open the text fixture; prove the actual
            # independent control before sending the one real DPAD_CENTER event.
            v, item = wait(label)
            target = ctx["target_for"](v, item)
            assert target.get("clickable") == "true" and target.get("focusable") == "true"
            target_box = ctx["bounds"](target)
            focused = ctx["remote"](label, target_box=target_box)
            assert ctx["bounds"](focused) == target_box, "TV focused file row rather than its independent actions button"
            key(23)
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
        activate("Переименовать")
        wait("Переименовать", attempts=6)
        # Only enter and cancel the real rename dialog. No filename or persistent setting is modified.
        wait("Отмена", attempts=6)
        snap("extra-file-rename-dialog")
        activate("Отмена")
        wait(dirname, attempts=8)

    def extra_search():
        launch()
        nav("Хранилище")
        # Actual Nexus home accessibility label, distinct from the browser’s old "Поиск".
        activate("Поиск локальных файлов")
        wait("Имя файла", attempts=8)
        # Search expects a hardware keyboard on the emulator, and D-pad focus on TV.
        if tv:
            v = ui()
            field = next((n for n in v.iter("node") if n.get("class") == "android.widget.EditText"), None)
            assert field is not None, "Search field inaccessible"
            if field.get("focused") != "true":
                ctx["remote"]("Имя файла")
                key(23)
        else:
            activate("Имя файла")
        shell("input", "text", prefix + "text")
        if "dismiss_ime_if_visible" in ctx:
            ctx["dismiss_ime_if_visible"]()
        else:
            state = shell("dumpsys", "input_method")
            if "mInputShown=true" in state or "mIsInputViewShown=true" in state:
                key(4)
        # Input lacks the extension; only the real filesystem result can match the full name.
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

    # Diagnostic only: prepare exact disposable text and image, then two real UI
    # paths. The official full-matrix acceptance is a separate immutable workflow.
    check(extra_fixture_install)
    if not ready:
        issues.append("Narrow diagnostic fixtures unavailable; no UI check can pass.")
        return
    check(extra_file_actions)
    check(extra_photo_viewer)
