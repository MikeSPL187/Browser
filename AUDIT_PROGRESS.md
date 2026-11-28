# AUDIT PROGRESS — Vola Browser (R1–R4)

- **Репозиторий:** `/home/deck/Projects/Vola`
- **Ветка:** `fix/audit-r1-r4`
- **Исходная ревизия:** `b69c0bccbfce62579735b70c434fd331e9efbeff`
- **План:** [`AUDIT_R1_R4.md`](AUDIT_R1_R4.md)

## Исходный baseline (до правки production-кода)

| Check / Gate | Статус | Примечание |
| :--- | :--- | :--- |
| Python script tests (`scripts/test_*.py`, `scripts/ci/test_*.py`) | PASS | Все наборы + `generate_gecko_default_extensions.py verify` прошли |
| Node script tests (`node --test scripts/*.test.mjs`) | PASS | 379/379 тестов прошли (baseline) |
| Quality gates (`size`, `engine`, `brand`, `semantics`, `motion`, `secrets`, `prerelease`) | PASS | 0 findings по всем 7 гейтам |
| Go sync server (`cd sync/server && go test ./...`) | PASS (`-race` blocked) | `go test ./...` PASS (`api`, `auth`, `config`, `sqlite`); `go test -race` требует `gcc` (не установлен в SteamOS) |
| Extension sync tests (`cd sync/extension && npm test`) | BLOCKED (baseline) | Требуется `node_modules` (`esbuild` отсутствует локально) |
| Gradle (`verifyNoPlayServicesDependencies`, `:shared:testDebugUnitTest`, `testFullDebugUnitTest`, `testSystemwebviewDebugUnitTest`, `lintFullDebug`, `assembleFullDebug`, `assembleSystemwebviewDebug`) | PASS | BUILD SUCCESSFUL (12m 31s) |

## Реестр дефектов (60 записей: 57 VOLA + 3 M-01–M-03)

### Волна 0 — PR-01: Сетевой перехват `candy_privacy`

| ID | Приоритет | Область | Статус | Первопричина / Изменения / Тесты / Проверки / Риски |
| :--- | :--- | :--- | :--- | :--- |
| VOLA-043 | Critical | `full` (`candy_privacy`) | VERIFIED | **Причина:** `onBeforeRequest` обрывал (`{ cancel: true }`) запросы без `policy` (включая `tabId < 0` и extension popup), а `main_frame` мутировал `policy.pageHost` и очищал `inlineVideosByTab` до commit/response. **Изменения:** [`manifest.json`](app/src/gecko/assets/candy_privacy/manifest.json) (+`webNavigation`), [`background.js`](app/src/gecko/assets/candy_privacy/background.js) (разрешены `tabId < 0`, `moz-extension://` popup/options/ancestors и extension `originUrl`, fail-closed сохранён только для unbound web-вкладок `tabId >= 0`; `policy.pageHost` и `inlineVideosByTab` перенесены на `webNavigation.onCommitted` (`frameId === 0`) и смену `navigationGeneration` в `publishPolicy`; subresource-запросы используют `topFrameHostFromDetails(details) \|\| policy.pageHost` без мутации). **Тесты:** [`candy_privacy_rules.test.mjs`](scripts/candy_privacy_rules.test.mjs) (380/380 Node-тестов PASS). **Проверки:** Python checks + 7 quality gates PASS; `./gradlew testFullDebugUnitTest lintFullDebug assembleFullDebug` BUILD SUCCESSFUL. **Риски:** требуется ручной/инструментальный прогон на живом GeckoView с Bitwarden/uBlock и `Content-Disposition: attachment` (нет эмулятора в сессии). |

### Волна 0 — PR-02: Архивы данных (v2), замок переноса и WebPush

| ID | Приоритет | Область | Статус | Первопричина / Изменения / Тесты / Проверки / Риски |
| :--- | :--- | :--- | :--- | :--- |
| VOLA-054 | Critical | `full`, `systemwebview` | VERIFIED | **Причина:** `preVisitDirectory` в `AppDataArchiveCodec` проверял только верхний уровень, заходя в `files/mozilla`, `app_webview`, `no_backup/gecko_session_states`, ломаясь на симлинках и пакуя состояние движка в архив v2. **Изменения:** [`AppDataArchiveRules.kt`](app/src/main/java/dev/sk2andy/materialbrowser/data/AppDataArchiveRules.kt) (`shouldExportRelativePath` включает `shouldExportTopLevel`), [`AppDataArchiveCodec.kt`](app/src/main/java/dev/sk2andy/materialbrowser/data/AppDataArchiveCodec.kt) (нормализация разделителя и проверка `shouldExportRelativePath` в `preVisitDirectory` до `rejectSymbolicLink` и в `visitFile`). **Тесты:** [`AppDataArchiveCodecTest.kt`](app/src/test/java/dev/sk2andy/materialbrowser/data/AppDataArchiveCodecTest.kt), [`AppDataArchiveRulesTest.kt`](app/src/test/java/dev/sk2andy/materialbrowser/data/AppDataArchiveRulesTest.kt). **Проверки:** `testFullDebugUnitTest`, `testSystemwebviewDebugUnitTest`, `lintFullDebug`, `assembleFullDebug`, `assembleSystemwebviewDebug` PASS. **Риски:** низкие. |
| VOLA-064 | Medium | `full`, `systemwebview` | VERIFIED | **Причина:** при пересоздании `AppDataTransferActivity` системой в процессе `:dataTransfer` `claim()` видел живой PID самого `:dataTransfer`, не равный `mainProcessId`, и возвращал `false`. **Изменения:** [`AppDataTransferLock.kt`](app/src/main/java/dev/sk2andy/materialbrowser/data/AppDataTransferLock.kt) (реентерабельность `owner.processId == processId && owner.isAlive(...)` + тестируемый `AppDataTransferProcessInspector`). **Тесты:** [`AppDataTransferLockTest.kt`](app/src/test/java/dev/sk2andy/materialbrowser/data/AppDataTransferLockTest.kt). **Проверки:** `testFullDebugUnitTest`, `testSystemwebviewDebugUnitTest` PASS. **Риски:** низкие. |
| VOLA-062 | Medium | `full` | VERIFIED | **Причина:** `GeckoWebPushCoordinator.reconnectOnce` и `FossWebPushReconnectWorker` запускали `GeckoRuntime` и открывали `BrowserSessionStore` без проверки активного `AppDataTransferLock` или прерванного восстановления `AppDataArchiveRestore`. **Изменения:** [`AppDataTransferActivity.kt`](app/src/main/java/dev/sk2andy/materialbrowser/AppDataTransferActivity.kt) (`AppDataTransferContract.restoreRecoveryMarker`), [`GeckoWebPushCoordinator.kt`](app/src/full/java/dev/sk2andy/materialbrowser/browser/gecko/webpush/GeckoWebPushCoordinator.kt), [`FossWebPushReconnectWorker.kt`](app/src/full/java/dev/sk2andy/materialbrowser/browser/gecko/webpush/FossWebPushReconnectWorker.kt), [`SnoozeScheduler.kt`](app/src/main/java/dev/sk2andy/materialbrowser/data/SnoozeScheduler.kt) (также проверяет `hasInterruptedRestore`). **Тесты:** [`GeckoWebPushCoordinatorTest.kt`](app/src/testFull/java/dev/sk2andy/materialbrowser/browser/gecko/webpush/GeckoWebPushCoordinatorTest.kt). **Проверки:** `testFullDebugUnitTest`, `lintFullDebug`, `assembleFullDebug` PASS. **Риски:** поведение реального `WorkManager` на устройстве не запускалось (нет эмулятора). |
| M-03 | Low | `full`, `systemwebview` | VERIFIED | **Причина:** `prepareForAppDataTransfer` не ждал завершения записи `protectionReport` и `favoriteFaviconRepository` (и `essentials`) перед передачей данных. **Изменения:** [`ProtectionReportController.kt`](app/src/main/java/dev/sk2andy/materialbrowser/browser/ProtectionReportController.kt) (`flushAndAwait`), [`ProtectionReportAndroid.kt`](app/src/main/java/dev/sk2andy/materialbrowser/browser/ProtectionReportAndroid.kt) (`storeThread.awaitIdle()`), [`BrowserController.kt`](app/src/main/java/dev/sk2andy/materialbrowser/browser/BrowserController.kt) (`protectionReport.flushAndAwait()`, `favoriteFaviconRepository.flush()`, `FavoriteFaviconRepository.essentials(activity).flush()` в `persistentWritersReady`). **Тесты:** [`ProtectionReportControllerTest.kt`](app/src/test/java/dev/sk2andy/materialbrowser/browser/ProtectionReportControllerTest.kt). **Проверки:** `testFullDebugUnitTest`, `testSystemwebviewDebugUnitTest`, `quality_gates.py size` PASS. **Риски:** низкие. |

### Волна 1 — PR-03: Единый безопасный парсер HTTP/IDN URL

| ID | Приоритет | Область | Статус | Первопричина / Изменения / Тесты / Проверки / Риски |
| :--- | :--- | :--- | :--- | :--- |
| VOLA-055 | High | `full`, `systemwebview` | VERIFIED | **Причина:** `SiteCertificate.certificateFor`, `DangerousSiteGuard` и `LookalikeSiteRules` использовали `java.net.URI(url).host`, возвращающий `null` или падающий на IDN/пробелах/кастомных сегментах и скрывающий предупреждения безопасности. **Изменения:** [`BrowserUriPolicy.kt`](app/src/main/java/dev/sk2andy/materialbrowser/browser/integration/BrowserUriPolicy.kt) (общий `parseHttpParts`), [`SiteCertificate.kt`](app/src/main/java/dev/sk2andy/materialbrowser/browser/SiteCertificate.kt), [`DangerousSiteGuard.kt`](app/src/main/java/dev/sk2andy/materialbrowser/browser/safety/DangerousSiteGuard.kt), [`LookalikeSiteRules.kt`](app/src/main/java/dev/sk2andy/materialbrowser/browser/safety/LookalikeSiteRules.kt). **Тесты:** [`SiteCertificateRulesTest.kt`](app/src/test/java/dev/sk2andy/materialbrowser/browser/SiteCertificateRulesTest.kt), [`DangerousSiteGuardTest.kt`](app/src/test/java/dev/sk2andy/materialbrowser/browser/safety/DangerousSiteGuardTest.kt), [`LookalikeSiteRulesTest.kt`](app/src/test/java/dev/sk2andy/materialbrowser/browser/safety/LookalikeSiteRulesTest.kt). **Проверки:** `:shared:testDebugUnitTest`, `testFullDebugUnitTest`, `testSystemwebviewDebugUnitTest`, `lintFullDebug`, `assembleFullDebug`, `assembleSystemwebviewDebug`, 7 `quality_gates.py` PASS. **Риски:** низкие. |
| VOLA-078 | High | `full`, `systemwebview` | VERIFIED | **Причина:** `BrowserUriPolicy.normalizeHttpUrl`, `displayHttpHost`, `AddressResolver`, `GooglePlayAppLinkRules` и `ApkDownloadNavigationRules` опирались на `java.net.URI` (сбои на IDN/userinfo/обратных слэшах). **Изменения:** [`BrowserUriPolicy.kt`](app/src/main/java/dev/sk2andy/materialbrowser/browser/integration/BrowserUriPolicy.kt) (`parseHttpParts` без `URI(...)`, стоп authority на `/`, `?`, `#`, `\`, отказ от `@` userinfo, IPv6/порт, `IDN.ALLOW_UNASSIGNED`), [`AddressResolver.kt`](app/src/main/java/dev/sk2andy/materialbrowser/browser/AddressResolver.kt). **Тесты:** [`BrowserUriPolicyTest.kt`](app/src/test/java/dev/sk2andy/materialbrowser/browser/integration/BrowserUriPolicyTest.kt), [`AddressResolverTest.kt`](app/src/test/java/dev/sk2andy/materialbrowser/browser/AddressResolverTest.kt). **Проверки:** полный Gradle-прогон + 7 `quality_gates.py` PASS. **Риски:** низкие. |
| VOLA-077 | High | `full`, `systemwebview` | VERIFIED | **Причина:** `normalizeExternalUri` принимал `localhost:8080`, `domain.tld:8080`, `site:example.com`, `foo.bar:123` за внешние URI-схемы; при `AskEveryTime` и пустой вкладке (`source == null`) внешний URI молча отбрасывался в `BrowserController.submitAddress`. **Изменения:** [`BrowserUriPolicy.kt`](app/src/main/java/dev/sk2andy/materialbrowser/browser/integration/BrowserUriPolicy.kt), [`BrowserEngineHostTypes.kt`](app/src/main/java/dev/sk2andy/materialbrowser/browser/BrowserEngineHostTypes.kt) (`ExternalAppHandoffSource.Tab.session` nullable), [`BrowserController.kt`](app/src/main/java/dev/sk2andy/materialbrowser/browser/BrowserController.kt) (удалён ранний `return` при `AskEveryTime && source == null`). **Тесты:** [`BrowserUriPolicyTest.kt`](app/src/test/java/dev/sk2andy/materialbrowser/browser/integration/BrowserUriPolicyTest.kt), [`AddressResolverTest.kt`](app/src/test/java/dev/sk2andy/materialbrowser/browser/AddressResolverTest.kt). **Проверки:** unit-тесты, lint, сборки PASS. **Риски:** UI-диалог `AskEveryTime` на пустой вкладке проверен по коду (`BrowserController`), без интерактивного прогона на эмуляторе. |
| VOLA-067 | High | `shared` | VERIFIED | **Причина:** `BrowserUrlRules.resolve` проверял `looksLikeExplicitScheme` раньше `looksLikeHostInput`, и `looksLikeExplicitScheme` допускал пробелы и поисковые операторы (`site:example.com`). **Изменения:** [`BrowserUrl.kt`](shared/src/commonMain/kotlin/dev/sk2andy/materialbrowser/shared/browser/BrowserUrl.kt) (`parseHttpUrl` → `looksLikeHostInput` → `looksLikeExplicitScheme` → `Search`, фильтр пробелов и `SEARCH_OPERATORS`). **Тесты:** [`BrowserUrlRulesTest.kt`](shared/src/commonTest/kotlin/dev/sk2andy/materialbrowser/shared/browser/BrowserUrlRulesTest.kt). **Проверки:** `:shared:testDebugUnitTest`, `lintFullDebug` PASS. **Риски:** низкие. |
| VOLA-068 | Medium | `full`, `systemwebview` | VERIFIED | **Причина:** `V5LinkGlanceRules` использовал `URI(url).host` / `scheme`, ломаясь на IDN и неканонических URL в Link Glance. **Изменения:** [`V5LinkGlanceRules.kt`](app/src/main/java/dev/sk2andy/materialbrowser/ui/v5/V5LinkGlanceRules.kt) (переход на `BrowserUriPolicy.parseHttpParts` / `displayHttpHost`). **Тесты:** [`V5LinkGlanceRulesTest.kt`](app/src/test/java/dev/sk2andy/materialbrowser/ui/v5/V5LinkGlanceRulesTest.kt). **Проверки:** `testFullDebugUnitTest`, `testSystemwebviewDebugUnitTest`, lint PASS. **Риски:** низкие. |
| VOLA-030 | Medium | `full`, `systemwebview` | VERIFIED | **Причина:** `HttpAuthPrompt` парсил `requestUrl` и `host` через `URI` и `IDN.toASCII` без `ALLOW_UNASSIGNED`, искажая или скрывая прокси/HTTP-auth хосты с Unicode (включая `ӏ` U+04CF). **Изменения:** [`HttpAuthPrompt.kt`](app/src/main/java/dev/sk2andy/materialbrowser/browser/credentials/HttpAuthPrompt.kt) (`BrowserUriPolicy.parseHttpParts` + `IdnDisplayRules.displayHost` + `IDN.ALLOW_UNASSIGNED`). **Тесты:** [`HttpAuthPromptRulesTest.kt`](app/src/test/java/dev/sk2andy/materialbrowser/browser/credentials/HttpAuthPromptRulesTest.kt). **Проверки:** `testFullDebugUnitTest`, `testSystemwebviewDebugUnitTest`, lint PASS. **Риски:** низкие. |
| VOLA-090 | Medium | `full`, `systemwebview` | VERIFIED | **Причина:** `DownloadSafetyCheck` и `DownloadSafetyGate` использовали `URI` для проверки хостов загрузок и не нормализовали MIME с параметрами (`; charset=...`). **Изменения:** [`DownloadSafetyCheck.kt`](app/src/main/java/dev/sk2andy/materialbrowser/browser/downloads/DownloadSafetyCheck.kt), [`DownloadSafetyGate.kt`](app/src/main/java/dev/sk2andy/materialbrowser/browser/downloads/DownloadSafetyGate.kt). **Тесты:** [`DownloadSafetyCheckTest.kt`](app/src/test/java/dev/sk2andy/materialbrowser/browser/downloads/DownloadSafetyCheckTest.kt), [`DownloadSafetyGateTest.kt`](app/src/test/java/dev/sk2andy/materialbrowser/browser/downloads/DownloadSafetyGateTest.kt). **Проверки:** `testFullDebugUnitTest`, `testSystemwebviewDebugUnitTest`, lint PASS. **Риски:** низкие. |

### Волна 1 — PR-04: Блокировка профилей, приватных вкладок и `DEVICE_CREDENTIAL`

| ID | Приоритет | Область | Статус | Первопричина / Изменения / Тесты / Проверки / Риски |
| :--- | :--- | :--- | :--- | :--- |
| VOLA-057 | High | `full`, `systemwebview` | VERIFIED | **Причина:** `ProcessLifecycleOwner.onStop` вызывал `profileLock.onAppBackgrounded()` (`generation++`) и `privateTabsLock.onAppBackgrounded()` во время системного экрана `DEVICE_CREDENTIAL`, что сбрасывало активную попытку входа и преждевременно блокировало приватные вкладки; `ProfileBiometricAuthenticator` также не закрывал `pendingResult` в `onDestroy`. **Изменения:** [`ProfileLock.kt`](app/src/main/java/dev/sk2andy/materialbrowser/browser/ProfileLock.kt), [`PrivateTabsLock.kt`](app/src/main/java/dev/sk2andy/materialbrowser/browser/PrivateTabsLock.kt), [`BrowserController.kt`](app/src/main/java/dev/sk2andy/materialbrowser/browser/BrowserController.kt) (`privateTabsLock.onAppForegrounded()`), [`ProfileBiometricAuthenticator.kt`](app/src/main/java/dev/sk2andy/materialbrowser/browser/ProfileBiometricAuthenticator.kt) (lifecycle `onDestroy` + `isDestroyed`/`isFinishing`). **Тесты:** [`ProfileLockTest.kt`](app/src/test/java/dev/sk2andy/materialbrowser/browser/ProfileLockTest.kt), [`PrivateTabsLockTest.kt`](app/src/test/java/dev/sk2andy/materialbrowser/browser/PrivateTabsLockTest.kt) (старый тест `onlyOnePromptRunsAndAnAnswerAfterLeavingTheAppIsRefused`, проверявший ошибочный отказ после `onAppBackgrounded`, заменён на сценарии `DEVICE_CREDENTIAL` и отмены в фоне). **Проверки:** `:shared:testDebugUnitTest`, `testFullDebugUnitTest`, `testSystemwebviewDebugUnitTest`, `lintFullDebug`, `assembleFullDebug`, `assembleSystemwebviewDebug`, 7 `quality_gates.py` PASS. **Риски:** требуется ручная проверка реального `ConfirmDeviceCredentialActivity` на устройстве/эмуляторе (в сессии нет эмулятора). |
| VOLA-080 | High | `full`, `systemwebview` | VERIFIED | **Причина:** `MainActivity.isBrowserHardwareInputAvailable` не проверял `!browserController.isSelectedContentLocked`, позволяя горячие клавиши и управление мышью поверх блокировки; ярлык `LauncherShortcutTarget.NewTab` не требовал разблокировки при заблокированном `activeProfileId`. **Изменения:** [`BrowserHardwareInputRules.kt`](app/src/main/java/dev/sk2andy/materialbrowser/browser/BrowserHardwareInputRules.kt) (`contentLocked`), [`MainActivity.kt`](app/src/main/java/dev/sk2andy/materialbrowser/MainActivity.kt), [`LauncherShortcut.kt`](app/src/main/java/dev/sk2andy/materialbrowser/browser/integration/LauncherShortcut.kt) (`requiresProfileUnlock`), [`LauncherShortcutIntentHandler.kt`](app/src/main/java/dev/sk2andy/materialbrowser/LauncherShortcutIntentHandler.kt). **Тесты:** [`BrowserHardwareInputRulesTest.kt`](app/src/test/java/dev/sk2andy/materialbrowser/browser/BrowserHardwareInputRulesTest.kt), [`LauncherShortcutRulesTest.kt`](app/src/test/java/dev/sk2andy/materialbrowser/browser/integration/LauncherShortcutRulesTest.kt). **Проверки:** unit-тесты, lint, сборки PASS. **Риски:** dispatch клавиш `MainActivity` и `LauncherShortcutIntentHandler` с биометрией не прогонялись на устройстве (нет эмулятора). |
| VOLA-081 | High | `full`, `systemwebview` | VERIFIED | **Причина:** `FavoritesActivity` не проверяла `ProfileProtectionSession.isUnlocked(profileId)` в `onCreate()`/`onResume()` и не отключала превью в Recents (`setRecentsPreviewEnabled`/`FLAG_SECURE`). **Изменения:** [`BrowserProfileRules.kt`](shared/src/commonMain/kotlin/dev/sk2andy/materialbrowser/browser/BrowserProfileRules.kt) (`ProfileProtectionRules.favoritesAccess`), [`FavoritesActivity.kt`](app/src/main/java/dev/sk2andy/materialbrowser/FavoritesActivity.kt). **Тесты:** [`BrowserProfileRulesTest.kt`](shared/src/commonTest/kotlin/dev/sk2andy/materialbrowser/browser/BrowserProfileRulesTest.kt). **Проверки:** `:shared:testDebugUnitTest`, `testFullDebugUnitTest`, `testSystemwebviewDebugUnitTest`, `lintFullDebug`, сборки PASS. **Риски:** жизненный цикл `FavoritesActivity` с реальным `Window` не запускался на эмуляторе. |

### Волна 1 — PR-05: Изоляция правил, Userscripts/Toppings, `Hide Distractions` и `PAGE_WORLD`

| ID | Приоритет | Область | Статус | Первопричина / Изменения / Тесты / Проверки / Риски |
| :--- | :--- | :--- | :--- | :--- |
| VOLA-079 | High | `full` | PENDING | — |
| VOLA-044 | High | `full` | PENDING | — |
| VOLA-045 | High | `systemwebview`, `full` | PENDING | — |
| VOLA-046 | High | `full`, `systemwebview` | PENDING | — |
| VOLA-050 | Medium | `full` | PENDING | — |
| VOLA-052 | Medium | `full` | PENDING | — |
| VOLA-053 | Medium | `full`, `systemwebview` | PENDING | — |

### Волна 2 — PR-06: Расширения GeckoView и жизненный цикл хостов/разрешений

| ID | Приоритет | Область | Статус | Первопричина / Изменения / Тесты / Проверки / Риски |
| :--- | :--- | :--- | :--- | :--- |
| VOLA-022 | High | `full` | PENDING | — |
| VOLA-012 | Medium | `full` | PENDING | — |
| VOLA-024 | Medium | `full` | PENDING | — |
| VOLA-048 | Medium | `full` | PENDING | — |
| VOLA-049 | Medium | `full`, `systemwebview` | PENDING | — |
| VOLA-086 | Medium | `full` | PENDING | — |

### Волна 2 — PR-07: Блокировщик SystemWebView, защита от ReDoS и Popunder

| ID | Приоритет | Область | Статус | Первопричина / Изменения / Тесты / Проверки / Риски |
| :--- | :--- | :--- | :--- | :--- |
| VOLA-033 | High | `systemwebview`, `full` | PENDING | — |
| VOLA-047 | Medium | `systemwebview`, `full` | PENDING | — |
| VOLA-035 | Medium | `systemwebview`, `full` | PENDING | — |
| VOLA-051 | Medium | `full` | PENDING | — |
| VOLA-083 | Medium | `full` | PENDING | — |

### Волна 2 — PR-08: Хранилище паролей (`VaultCredentialPromptHost` и `PasswordsActivity`)

| ID | Приоритет | Область | Статус | Первопричина / Изменения / Тесты / Проверки / Риски |
| :--- | :--- | :--- | :--- | :--- |
| VOLA-023 | High | `full`, `systemwebview` | PENDING | — |
| VOLA-088 | Medium | `full`, `systemwebview` | PENDING | — |

### Волна 3 — PR-09: WebDAV Remote Sync

| ID | Приоритет | Область | Статус | Первопричина / Изменения / Тесты / Проверки / Риски |
| :--- | :--- | :--- | :--- | :--- |
| VOLA-059 | High | `full`, `shared` | PENDING | — |
| VOLA-082 | High | `full`, `systemwebview` | PENDING | — |
| VOLA-071 | Medium | `full` | PENDING | — |

### Волна 3 — PR-10: Candy Sync (Android/Shared, Extension, Go-сервер)

| ID | Приоритет | Область | Статус | Первопричина / Изменения / Тесты / Проверки / Риски |
| :--- | :--- | :--- | :--- | :--- |
| VOLA-060 | High | `full`, `systemwebview`, `shared` | PENDING | — |
| VOLA-058 | High | `sync/extension` | PENDING | — |
| VOLA-061 | Medium | `sync/server` | PENDING | — |
| VOLA-063 | Medium | `shared`, `sync/extension` | PENDING | — |
| VOLA-073 | Medium | `shared` | PENDING | — |
| VOLA-084 | Medium | `full`, `systemwebview` | PENDING | — |

### Волна 3 — PR-11: Локальный QR-перенос через Wi-Fi при активном VPN

| ID | Приоритет | Область | Статус | Первопричина / Изменения / Тесты / Проверки / Риски |
| :--- | :--- | :--- | :--- | :--- |
| VOLA-056 | High | `full`, `systemwebview` | PENDING | — |
| VOLA-065 | Low | `full`, `systemwebview` | PENDING | — |

### Волна 4 — PR-12: UI v5, Viewport, Tab Overview, Split View, Cast, Safe Browsing

| ID | Приоритет | Область | Статус | Первопричина / Изменения / Тесты / Проверки / Риски |
| :--- | :--- | :--- | :--- | :--- |
| VOLA-066 | High | `ui/v5` | PENDING | — |
| VOLA-074 | High | `ui`, `BrowserController` | PENDING | — |
| VOLA-069 | Medium | `ui`, `BrowserController` | PENDING | — |
| VOLA-070 | Medium | `ui` | PENDING | — |
| VOLA-072 | Medium | `ui` | PENDING | — |
| VOLA-075 | Medium | `ui`, `BrowserController` | PENDING | — |
| VOLA-076 | Medium | `ui` | PENDING | — |
| VOLA-085 | Medium | `browser` | PENDING | — |
| VOLA-087 | Medium | `browser` | PENDING | — |
| VOLA-089 | Medium | `browser` | PENDING | — |
| VOLA-091 | Medium | `browser` | PENDING | — |
| VOLA-017 | Low | `full` | PENDING | — |
| M-01 | Low | `browser`, `ui/v5` | PENDING | — |
| M-02 | Low | `browser` | PENDING | — |
