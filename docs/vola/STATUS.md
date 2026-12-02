# Состояние проекта Vola

Только **текущее**: что открыто, что действует, что дальше. Держать коротким (до ~150 строк):
слитое и устаревшее — одной строкой в `history/` или удалить. Где что лежит:

- кто что делает прямо сейчас — доска в описании [#80](https://github.com/MikeSPL187/Browser/issues/80);
- все решения владельца — [`decisions.md`](decisions.md); приёмы и ограничения среды — [`environment-notes.md`](environment-notes.md);
- история до 2026-10-06 (все PR #1–#120) — [`history/status-to-2026-10-06.md`](history/status-to-2026-10-06.md); 2026-10-07 — 2026-10-16 (v5 V0–V22 по шагам, обход экранов, ночной smoke) — [`history/status-2026-10-07-to-16.md`](history/status-2026-10-07-to-16.md);
- очередь работ — [`ROADMAP.md`](ROADMAP.md) (раздел 2), исследование v2 — [`research-2026-10.md`](research-2026-10.md) и PR #118;
- инструменты Claude в репозитории (навыки, предохранители, правила по разделам) — [`claude-tooling.md`](claude-tooling.md);
- **план v5 (AAA): решения владельца 2026-10-10, бюджеты, функции, дорожная карта V0–V29 — [`plan-v5.md`](plan-v5.md).**

_Обновлено: 2026-12-02 19:45 МСК (Волны 0–3 AAA-аудита и GeckoView 161.0 влиты в `main` (`#631`, `#639–#659`); Волна 4 `PR-W4.1..PR-W4.5` готовится к последовательному слиянию к Vola 1.0 AAA)._

## Сейчас на `main`

- **Vola 0.5.0** (#620, `gradle.properties`: `0.5.0`) — последний опубликованный выпуск; на `main` влиты **Волны 0–3** AAA-рефакторинга и **GeckoView 161.0** (`#631`, `#639–#659`):
  - **Волна 0 (`#639–#644`) и `#631`:** GeckoView 161.0 (`161.0.20261118180411`), автоматизация `verification-metadata.yml`, разделение сборки APK в `instrumented.yml`, правки v5 UI/UX, удаление мёртвого JS/WebPush-рантайма, харденинг жизненного цикла, пересоздания приватных вкладок и офлайн «Читать позже».
  - **Волна 1 (`#645–#649`, производительность):** уменьшение APK/R8 и `isMinifyEnabled = true` для `benchmark`, ленивый `GeckoRuntime` и фоновый старт, лимиты резидентности вкладок и `RGB_565` LRU превью, оптимизация JS-блокировщика, устранение перекомпозиций при прокрутке.
  - **Волна 2 (`#650–#654`, движок, загрузки и безопасность):** нативный Gecko ETP + Strict + PrivacyXRay, `DownloadForegroundService` (`dataSync`) с паузой/докачкой (`Range`/`ETag`), восстановление Gecko при LMK `onKill` и разрешения Web Platform / `optgroup` / mTLS, ограниченный Safe Browsing / основа Ed25519 OTA / `CryptoObject` для хранилища паролей, изоляция мостов и приватного режима WebView.
  - **Волна 3 (`#655–#659`, архитектура и синхронизация):** удалено ~24 тыс. строк мёртвого кода v4, `SiteCapsules` и `CandyTrail` (`#658`), `BrowserController` разбит на 5 координаторов с `BrowserDispatchers` (`#659`), `BrowserSessionStore` переведён на singleton с debounce I/O и чисткой границ engine-порта (`#657`), усилена WebDAV v2 E2EE-синхронизация и удалён legacy CandySync (`#656`), защищён Go sync-сервер (`#655`).
- **Порог размеров (`scripts/ci/size-baseline.json`):** `MainActivity.kt` — `1810` строк, `BrowserController.kt` — `9676` строк (снижено с `13 566`), `BrowserScreen.kt` — `1642` строки; мёртвый `TabOverview.kt` удаляется в `PR-W4.5`.
- **Гейты качества в CI ([`.github/workflows/build.yml`](../../.github/workflows/build.yml)):** `quality_gates.py` (с расширением `SOURCE_ROOTS` на `full`, `systemwebview` и `:shared` в `PR-W4.5`), динамический запуск скрипт-тестов, `verifyNoPlayServicesDependencies`, `verifySystemWebViewReleaseDependencies`, unit-тесты (`full`, `systemwebview`, `:shared`), `lintFullDebug`/`lintSystemwebviewDebug`, релизный `lintFullRelease` и артефакты R8 `mapping.txt`, бюджет размера APK (`±200 КБ`), холодный старт, кадры, память (калибровка), видео UI-сценариев и обход экранов.
- **Движок по сборкам (#500 п. 4, #504–#510):** GeckoView — только в `src/full` (`browser/gecko`, `testFull`/`androidTestFull`); System WebView компилируется и проходит CI без GeckoView и Google Play Services.
- **`androidTest` ([`.github/workflows/instrumented.yml`](../../.github/workflows/instrumented.yml)):** матрица шардов `0..7` + `video` на API 35, ночной полный прогон Gecko и обход WebView; храповик [`scripts/ci/instrumented-baseline.txt`](../../scripts/ci/instrumented-baseline.txt).
- **Проверка sha256 зависимостей (`gradle/verification-metadata.xml`):** все внешние зависимости закреплены суммами (`environment-notes.md`).

## Волна 4 (финальная волна к Vola 1.0 AAA)

Пять параллельных PR поверх `main` (`30f828f2`), рекомендуемый порядок слияния `PR-W4.1 → PR-W4.2 → PR-W4.3 → PR-W4.4 → PR-W4.5`:

- **PR-W4.1 (`feat/w4-1-v5-theme-a11y`):** корневая `VolaV5Theme` во всех Activity, реактивный `V5Motion`, чистка legacy-токенов, доступность (`largeTitle` 1.5x cap, узкие сетки при крупном шрифте, масштабирование иконок).
- **PR-W4.2 (`feat/w4-2-120hz-motion-insets`):** zero-alloc `V5Shapes`, draw-phase `LoadingLine`/`OverviewHero`, 1:1 свайп в обзор и Predictive Back, OKLab-интерполяция `theme-color`, edge-to-edge `mandatorySystemGestures`.
- **PR-W4.3 (`feat/w4-3-window-size-tablet`):** `V5WindowSizeClass` без новых зависимостей, верхняя/нижняя адресная строка, планшетный хром (верхняя панель, полоса вкладок, боковая панель).
- **PR-W4.4 (`feat/w4-4-core-product-craft`):** папки избранного, двухдвижковый Readability + TTS `MediaSession`/AudioFocus, офлайн-голос в адресной строке, недавно закрытые вкладки и меню карточки, подсказки омнибокса, настройки автообновлений и локальных отчётов о сбоях.
- **PR-W4.5 (`feat/w4-5-autofill-ci-docs`):** системный Android `AutofillService` (`SEC-08`, без Play Services), релизный CI (`lintFullRelease`, R8 `mapping.txt` в артефактах, динамическое обнаружение Python-тестов, расширение `SOURCE_ROOTS`), удаление `TabOverview.kt` и синхронизация `STATUS.md`.

## Действующие решения (полный журнал — [`decisions.md`](decisions.md))

- **Принципы Apple — строго (2026-10-14):** семь принципов в [`CLAUDE.md`](../../CLAUDE.md).
- **Сливать PR и публиковать релизы:** только по слову владельца (исключения из [`decisions.md`](decisions.md) — в [`CLAUDE.md`](../../CLAUDE.md)).
- **Дизайн v5 (единый UI с `v0.5.0`):** ориентиры Safari > Zen > Brave > Chrome; тёмная тема тёмно-серая, Inter, панель в цвете сайта, профили вместо пространств; WebView — режим поддержки; бюджеты качества и видео в UI-PR.
- Safe Browsing и локальный список опасных сайтов — всегда включены, без переключателя.
- Без Google Play Services, телеметрии и сторонних закрытых SDK.

## Следующие шаги

1. Дождаться зелёного CI по всем PR Волны 4 (`PR-W4.1..PR-W4.5`) и по слову владельца слить их последовательно (`W4.1 → W4.5`).
2. Подготовить и выпустить релиз **Vola 1.0** (`gradle.properties`, `release-notes/1.0.0.md`, проверка подписанных APK и R8 `mapping.txt` артефактов) по подтверждению владельца.
3. Перевести гейт памяти `memory_budget.py compare` в `--enforce` в [`.github/workflows/performance.yml`](../../.github/workflows/performance.yml) после калибровки.
4. Ручные проверки на устройстве (по желанию владельца): системный `AutofillService` в стороннем приложении и браузере, WebDAV с Nextcloud (#411), TalkBack в полях v5.
5. **PiP с YouTube на Android 17:** 6 из 10 тестов на API 37 падают из-за декодера эмулятора (разбор в #80).

## Подпись, дизайн и среда

- Ключи Preview и релиза у владельца, в git их нет; секреты настроены в Actions ([`signing.md`](signing.md)).
- Холст v5 — [`design/canvas-v5/index.html`](design/canvas-v5/index.html).
- Локально на Android/Termux нет Android SDK и эмулятора — перед пушем запускать `bash scripts/ci/preflight.sh --fast`, сборку/тесты/lint проверяет GitHub Actions ([`environment-notes.md`](environment-notes.md)).
