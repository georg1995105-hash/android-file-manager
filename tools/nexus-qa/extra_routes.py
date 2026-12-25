"""Supplementary signed-APK UI smoke using the existing Nexus QA harness.

All fixtures are generated locally for its disposable emulator. This is a visual/
navigation smoke, not a substitute for the existing DeviceSmokeTest, TvMediaTest,
or file-operation regression tests. No cloud login, APK install, settings edits,
or destructive confirmation is performed.
"""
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
                    has_video = r.returncode == 0 and (p / files["video"]).is_file() and (p / files["video"]).stat().st_size > 0
                except (OSError, subprocess.SubprocessError):
                    has_video = False
            if not has_video:
                issues.append("extra video visual fixture unavailable (local ffmpeg/encoder absent); existing media instrumentation is separate")
            shell("mkdir", "-p", remote_dir)
            for path in sorted(p.iterdir()):
                if path.name == files["video"] and not has_video:
                    continue
                cmd(["adb", "push", str(path), remote_dir + "/" + path.name], limit=45)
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

    def ensure_folder():
        v = ui()
        # The toolbar identifies our unique folder, independent of a child row being offscreen.
        if not (matches(v, dirname) and any(matches(v, name) for name in files.values())):
            launch()
            activate("Внутренняя память")
            activate(("Download", "Загрузки"))
            activate(dirname)
        wait(dirname, attempts=8)
        v = ui()
        assert any(matches(v, name) for name in files.values()), "Fixture folder entry absent"

    def back_to_folder():
        key(4)
        wait(dirname, attempts=8)
        v = ui()
        assert any(matches(v, name) for name in files.values()), "Back did not restore fixture browser"

    def extra_file_actions():
        ensure_folder()
        snap("extra-memory-file-browser")
        activate("Действия с «" + files["text"] + "»")
        wait("Переименовать", attempts=6)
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
        activate("Поиск")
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
        wait(anchor, attempts=12)
        # The old list must have gone away; do not capture its row as proof of the viewer.
        assert not matches(ui(), dirname), "Still showing the file browser"
        snap(screenshot_name)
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
