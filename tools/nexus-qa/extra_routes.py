"""Supplementary signed-APK UI smoke using the existing Nexus QA harness.

All fixtures are generated locally for its disposable emulator. This is a visual/
navigation smoke, not a substitute for the existing DeviceSmokeTest, TvMediaTest,
or file-operation regression tests. No cloud login, APK install, settings edits,
or destructive confirmation is performed.
"""
import re
import shutil
import struct
import subprocess
import tempfile
import wave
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

            ffmpeg = shutil.which("ffmpeg")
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

    def ensure_folder():
        # TV evidence shows BrowserScreen restores its last nested directory. Re-read state
        # after each actual navigation so a restored nonfocusable title never becomes a
        # D-pad activation target. The parent-directory link is an actual tagged FileRow.
        if folder_reached(ui()):
            return
        launch()
        nav("Хранилище")
        activate("Внутренняя память")
        v = ui()
        if folder_reached(v):
            return
        row_tag = "@local-file-row-" + dirname
        if not matches(v, row_tag):
            activate(("Download", "Загрузки"))
            v = ui()
            if folder_reached(v):
                return
        activate(row_tag)
        v, _ = wait(dirname, attempts=8)
        assert folder_reached(v), "Failed to enter fixture folder"

    def back_to_folder():
        key(4)
        v, _ = wait(dirname, attempts=8)
        assert folder_reached(v), "Back did not restore fixture browser"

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
        snap("extra-file-actions")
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
        back_to_folder()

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
