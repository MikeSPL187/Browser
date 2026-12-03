# Состояние проекта Vola

Только **текущее**: что открыто, что действует, что дальше. Держать коротким (до ~150 строк):
слитое и устаревшее — одной строкой в `history/` или удалить. Где что лежит:

- кто что делает прямо сейчас — доска в описании [#80](https://github.com/MikeSPL187/Browser/issues/80);
- все решения владельца — [`decisions.md`](decisions.md); приёмы и ограничения среды — [`environment-notes.md`](environment-notes.md);
- история до 2026-10-06 (все PR #1–#120) — [`history/status-to-2026-10-06.md`](history/status-to-2026-10-06.md); 2026-10-07 — 2026-10-16 (v5 V0–V22 по шагам, обход экранов, ночной smoke) — [`history/status-2026-10-07-to-16.md`](history/status-2026-10-07-to-16.md);
- очередь работ — [`ROADMAP.md`](ROADMAP.md) (раздел 2), исследование v2 — [`research-2026-10.md`](research-2026-10.md) и PR #118;
- инструменты Claude в репозитории (навыки, предохранители, правила по разделам) — [`claude-tooling.md`](claude-tooling.md);
- **план v5 (AAA): решения владельца 2026-10-10, бюджеты, функции, дорожная карта V0–V29 — [`plan-v5.md`](plan-v5.md).**

_Обновлено: 2026-12-03 15:52 МСК (Волны 0–4 + GeckoView 161.0 и полный A-to-Z аудит репозитория завершены: `#631`, `#639–#666`, `#668–#672`; Vola готова к релизу **1.0** строго по отдельному слову владельца)._

## Сейчас на `main`

- **Vola 0.5.0** (#620, `gradle.properties`: `0.5.0`) — последний опубликованный тег; на `main` полностью влиты **Волны 0–4** AAA-рефакторинга, **GeckoView 161.0** и **полный A-to-Z аудит репозитория** (`#631`, `#639–#666`, `#668–#672`, **34+ последовательных зелёных PR**):
  - **Волна 0 (`#639–#644`) и `#631`:** GeckoView 161.0 (`161.0.20261118180411`), автоматизация `verification-metadata.yml`, разделение сборки APK в `instrumented.yml`, dynamic toolbar, удаление мёртвого JS/WebPush-рантайма, харденинг жизненного цикла, пересоздания приватных вкладок и офлайн «Читать позже».
  - **Волна 1 (`#645–#649`, производительность):** уменьшение APK/R8 и `isMinifyEnabled = true` для `benchmark`, ленивый `GeckoRuntime` и фоновый старт, лимиты резидентности вкладок и `RGB_565` LRU превью, оптимизация JS-блокировщика, устранение перекомпозиций при прокрутке.
  - **Волна 2 (`#650–#654`, движок, загрузки и безопасность):** нативный Gecko ETP + Strict + PrivacyXRay, `DownloadForegroundService` (`dataSync`) с паузой/докачкой (`Range`/`ETag`), восстановление Gecko при LMK `onKill` и разрешения Web Platform / `optgroup` / mTLS, ограниченный Safe Browsing / основа Ed25519 OTA / `CryptoObject` для хранилища паролей, изоляция мостов и приватного режима WebView.
  - **Волна 3 (`#655–#659`, архитектура и синхронизация):** удалено ~24 тыс. строк мёртвого кода v4, `SiteCapsules` и `CandyTrail` (`#658`), `BrowserController` разбит на 5 координаторов с `BrowserDispatchers` (`#659`), `BrowserSessionStore` переведён на singleton с debounce I/O и чисткой границ engine-порта (`#657`), усилена WebDAV v2 E2EE-синхронизация и удалён legacy CandySync (`#656`), защищён Go sync-сервер (`#655`).
  - **Волна 4 (`#660–#664`, финальная AAA-полировка Safari/Zen и Vola 1.0):**
    - `#662` (`PR-W4.1`): корневая `VolaV5Theme` (`V5ActivityRoot`) во всех 6 Activity, реактивный `V5Motion`, полная очистка legacy-поверхностей (`SnoozeTabDialog`, `BrowserViewport`, `ReaderStudioScreen`, удаление `BlankTabModeMorph`), паритет доступности (`largeTitle` 1.5× cap, узкие сетки при `≥ 180%`, `v5IconSize`).
    - `#660` (`PR-W4.2`): zero-alloc `V5Shapes`, draw-phase `V5BarColorState` / `LoadingLine` / `OverviewHero`, 1:1 свайп в обзор и `PredictiveBackHandler` (`TabOverview`, `AddressEditor`, `ReaderStudio`), OKLab-синхронизация `theme-color`, edge-to-edge `mandatorySystemGestures` + `systemGestureExclusion`.
    - `#661` (`PR-W4.3`): `V5WindowSizeClass` без новых зависимостей, выбор верхней/нижней адресной строки, планшетный интерфейс (`V5TabletChrome`: верхняя панель, полоса вкладок, боковая панель, Split View).
    - `#664` (`PR-W4.4`): управление папками избранного, двухдвижковый Readability + TTS `AudioFocus`/`MediaSession`, приватный офлайн-голос в адресной строке, «Недавно закрытые вкладки», контекстное меню карточки, кросс-профильный поиск, подсказки и фавиконки омнибокса, настройки автообновлений и локальный просмотр `CrashJournal`.
    - `#663` (`PR-W4.5`): системный Android `AutofillService` (`SEC-08`, без Google Play Services, fail-closed на смешанных/non-HTTPS узлах), релизный CI (`lintFullRelease`, R8 `mapping.txt` в артефактах, динамический запуск Python-тестов, расширение `SOURCE_ROOTS` на `full`/`systemwebview`/`:shared`), удаление мёртвого `TabOverview.kt` и синхронизация `STATUS.md`.
  - **Полный A-to-Z аудит (`#665`, `#666`, `#668–#672`, 7 влитых PR):** 100% покрытие **2,296/2,296 файлов** (49 батчей `code-reviewer`) + 4 специализированных прохода (`security-auditor`, `perf-ux-a11y-auditor`, `architect`, `nightly_ci_rootcause`); **416 дедуплицированных находок** закрыты:
    - `#665` (`9cbff43d`, `a2z_5_sync`): безопасная компакция v2-дельт, HTTPS за доверенным прокси и защита от TOCTOU при отзыве устройств/токенов в Go sync-сервере, восстановление outbox/`LOCK`/инкогнито в TS WebExtension.
    - `#666` (`15a8e2db`, `a2z_1_security`): верификация SHA-256 подписи браузера и Guava PSL (`InternetDomainName`) в `AutofillService`, автоблокировка `Vault` (`ProcessLifecycleOwner`) + `allowsStrongBiometricAuth`, изоляция `WebRtcBlockerScript` во фреймах/`window.open` и `SsrfSafeOkHttp` в `ChangePasswordPage`.
    - `#668` (`d6cec0b2`, `a2z_2_engine`): фикс P0 `StackOverflowError` в `GeckoViewPrivacyHostRuntime`/`failPrivacyGate`, единый `ContentEvictionRecovery` для GeckoView и `SystemWebView`, токен-авторизация веб-уведомлений и загрузок.
    - `#669` (`358d7a27`, `a2z_6_ci`): распознавание `:sandboxed_tab...` в `release_smoke.py` (**Nightly smoke зелёный — SUCCESS**, run `47046538752`: `0` вылетов, `12/13` сайтов `✅ жив`), проверка `boot_completed`/`service check activity` в `ensure_device()` (`run_instrumented_shard.py`), изоляция auth в workflows, фильтры/иконки/манифест.
    - `#670` (`9272b393`, `a2z_3_core`): `AppDataTransferHandoverState` для `:dataTransfer`, защита Vault/истории при системных пикерах, `ScopedExecutor`, `epoch` в `TabWebViewStateRepository`, потокобезопасность `SnoozeScheduler` и `AndroidSyncSecretProtector`.
    - `#671` (`ab9dc9aa`, `a2z_7_tests`): устранение флаки и тавтологических проверок unit/androidTest, перенос Gecko-тестов в `androidTestFull`, усиление `ScreenAuditor`.
    - `#672` (`b31bf2d6`, `a2z_4_ui`): 120 Гц жесты и `V5Motion`, запрет ложного планшетного режима в альбомной ориентации телефона (`V5WindowSizeClass`), A11y/контраст, `PlatformLock`, `WebDavRemoteSync`, `SyncProtocolCodec` и фильтрация URL в `:shared`.
- **Порог размеров (`scripts/ci/size-baseline.json`):** `MainActivity.kt` — `1806` строк (снижено с `1810`), `BrowserController.kt` — `9676` строк (снижено с `13 566`), `BrowserScreen.kt` — `1592` строки (снижено с `1824`); мёртвый `TabOverview.kt` удалён.
- **Проверенные метрики (`#670`, `Performance budget` `47067463557` / `Build` `47067463451`):** `coldStartWithProfileIfBundled` = `2154.0 ms`, `scrollLongPage P90` = `135.4 ms`, 1-page PSS = `555.2 MB`; APK (`arm64`): `gecko-arm64-v8a` = `104.22 MB`, `systemwebview` = `13.46 MB`; **Nightly smoke** = **SUCCESS** (`47046538752`, `0` вылетов, `12/13` сайтов `✅ жив`).
- **Гейты качества в CI ([`.github/workflows/build.yml`](../../.github/workflows/build.yml)):** `quality_gates.py` (покрывает `main`, `full`, `systemwebview`, `:shared`), динамический запуск скрипт-тестов, `verifyNoPlayServicesDependencies`, `verifySystemWebViewReleaseDependencies`, unit-тесты (`full`, `systemwebview`, `:shared`), `lintFullDebug`/`lintSystemwebviewDebug`, релизный `lintFullRelease` и приватные артефакты R8 `mapping.txt`, бюджет размера APK (`±200 КБ`), холодный старт, кадры, память (калибровка), видео UI-сценариев и обход экранов.
- **Движок по сборкам (#500 п. 4, #504–#510):** GeckoView — только в `src/full` (`browser/gecko`, `testFull`/`androidTestFull`); System WebView компилируется и проходит CI без GeckoView и Google Play Services.
- **`androidTest` ([`.github/workflows/instrumented.yml`](../../.github/workflows/instrumented.yml)):** матрица шардов `0..7` + `video` на API 35, ночной полный прогон Gecko и обход WebView; храповик [`scripts/ci/instrumented-baseline.txt`](../../scripts/ci/instrumented-baseline.txt).
- **Проверка sha256 зависимостей (`gradle/verification-metadata.xml`):** все внешние зависимости закреплены суммами (`environment-notes.md`).

## Действующие решения (полный журнал — [`decisions.md`](decisions.md))

- **Принципы Apple — строго (2026-10-14):** семь принципов в [`CLAUDE.md`](../../CLAUDE.md).
- **Сливать PR и публиковать релизы:** только по слову владельца (исключения из [`decisions.md`](decisions.md) — в [`CLAUDE.md`](../../CLAUDE.md)).
- **Дизайн v5 (единый UI с `v0.5.0`):** ориентиры Safari > Zen > Brave > Chrome; тёмная тема тёмно-серая, Inter, панель в цвете сайта, профили вместо пространств; WebView — режим поддержки; бюджеты качества и видео в UI-PR.
- Safe Browsing и локальный список опасных сайтов — всегда включены, без переключателя.
- Без Google Play Services, телеметрии и сторонних закрытых SDK.

## Следующие шаги

1. По подтверждению владельца подготовить и опубликовать релиз **Vola 1.0** (`gradle.properties`, `release-notes/1.0.0.md`, проверка подписанных APK и R8 `mapping.txt` артефактов, 7 зелёных ночных прогонов `instrumented.yml`).
2. Перевести гейт памяти `memory_budget.py compare` в `--enforce` в [`.github/workflows/performance.yml`](../../.github/workflows/performance.yml) после калибровки на R8.
3. Ручные проверки на устройстве (по желанию владельца): системный `AutofillService` в стороннем приложении и браузере, верхняя/нижняя панель и планшетная раскладка, WebDAV с Nextcloud (#411), TalkBack в полях v5.
4. **PiP с YouTube на Android 17:** 6 из 10 тестов на API 37 падают из-за декодера эмулятора (разбор в #80).

## Подпись, дизайн и среда

- Ключи Preview и релиза у владельца, в git их нет; секреты настроены в Actions ([`signing.md`](signing.md)).
- Холст v5 — [`design/canvas-v5/index.html`](design/canvas-v5/index.html).
- Локально на Android/Termux нет Android SDK и эмулятора — перед пушем запускать `bash scripts/ci/preflight.sh --fast`, сборку/тесты/lint проверяет GitHub Actions ([`environment-notes.md`](environment-notes.md)).
