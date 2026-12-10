# Передача — личный Android-файловый менеджер

Личное приложение для одного владельца (vivo X300 Pro, Android 16), не для Google Play.

- Требования: `PROJECT_SPEC.md` · статус и следующий шаг: `PROJECT_STATUS.md` · история: `CHANGELOG.md`
- Утверждённый макет: `design/reference.png`
- Подпись и обновления: `docs/SIGNING.md`

## Возможности

- Главная по макету: память устройства, настраиваемые плитки разделов (включая **Аудио**) и нижняя панель (до 5 вкладок).
- Файлы: обзор папок, «Новые», категории, поиск, копирование/перемещение/переименование, корзина с восстановлением.
- Просмотр: фото (масштаб, перелистывание), видео (Media3, ±10 с двойным касанием), **аудио** (встроенный Media3-плеер: пауза, перемотка, ±10 с, соседние треки, скорость 0,75–2×, поделиться), текст, PDF.
- Архивы: ZIP/ZIPX, 7z, RAR (до v4, только чтение), TAR и TAR.GZ/XZ/ZST/BZ2, GZ/XZ/ZST/BZ2; создание ZIP и 7z.
- Приложения: список, запуск, экспорт APK и split-наборов (.apks), установка через системный установщик.
- Заметки, ссылки, избранное; резервные копии (ручные и автоматические, по желанию с паролем).

Сеть используется для значков сайтов в «Ссылках» (выключаются в меню) и явно включаемой
локальной передачи HTTPS. Передача не использует облако, регистрацию или внешний сервер.
Описание протокола, состояния проверки и ограничений: [docs/TRANSFER.md](docs/TRANSFER.md).

## Стабильный канал и источники

- Пакет: `io.personal.filemanager`. Текущая ветка выпуска личного приложения: [feature/compact-create-files-20261110](https://github.com/georg1995105-hash/android-file-manager/tree/feature/compact-create-files-20261110) ([PR #18](https://github.com/georg1995105-hash/android-file-manager/pull/18)). `main` ещё содержит старую версию; не использовать её для личного релиза до отдельной проверенной интеграции.
- [Постоянный канал метаданных OTA](https://raw.githubusercontent.com/georg1995105-hash/android-file-manager/apk-downloads/RELEASE_IDENTITY.json) определяет имя и versionCode опубликованного APK; [SHA-256](https://raw.githubusercontent.com/georg1995105-hash/android-file-manager/apk-downloads/SHA256SUMS.txt). В [apk-downloads](https://github.com/georg1995105-hash/android-file-manager/tree/apk-downloads) находятся уже опубликованные APK. Ссылка на APK пока версионная, а GitHub Releases/latest не является актуальным каналом. После следующего успешно опубликованного OTA с обновлённым workflow фиксированная ссылка `https://raw.githubusercontent.com/georg1995105-hash/android-file-manager/apk-downloads/file-manager-stable.apk` будет указывать на тот же Git blob, что и новый версионный APK. До подтверждённой публикации не выдавать эту ссылку за рабочую.
- На 10.12.2026: [Передача 0.13.15, vc63, universal](https://raw.githubusercontent.com/georg1995105-hash/android-file-manager/apk-downloads/personal-file-manager-0.13.15-release-vc63-universal.apk). [Приёмка #48264877059](https://github.com/georg1995105-hash/android-file-manager/actions/runs/48264877059) подтвердила подпись и SHA-256 точного APK, установку поверх предыдущей версии Android 17 и сохранение тестовой заметки. Это не подтверждает работу всех функций на физических устройствах.
- Ветка `release/file-pro-rustore` (File Pro, 0.13.14/vc62 на дату аудита) — отдельная конфигурация подготовки к магазину с тем же package ID, не новая независимая программа. Не смешивать выпуски и не объявлять её актуальной личной версией. Публикация в магазине — отдельный процесс.

## Сборка и выпуск

Сборка и тесты выполняются в GitHub Actions (`.github/workflows/android.yml`):

- `./gradlew testDebugUnitTest assembleDebug` — модульные тесты и debug APK; для владельца используется только постоянный подписанный RELEASE universal.
- `python3 -m unittest discover -s tools -p 'test_*.py'` — регрессионные проверки подписи и сценариев подготовки обновления, с тестовыми ключами.
- Эмуляторные проверки `device-tests` запускаются по ручному запросу, публикация личного APK использует конкретную ветку выпуска, фиксированную подпись и проверку in-place upgrade. Не запускать повторную публикацию той же версии.
- `ota-resume.yml` — специальный однократный сценарий приёмки точного v63; не использовать как общий релизный процесс. Для каждого следующего релиза нужен больший versionCode, предыдущий подписанный APK и новая проверка без удаления данных.
- [Политика подписи](docs/SIGNING.md) · [процедура резервного восстановления ключа](docs/RELEASE_BACKUP.md). Не менять подпись и не заменять байты уже опубликованной версии.

Локально: Android SDK, JDK 21, `./gradlew assembleDebug`.
