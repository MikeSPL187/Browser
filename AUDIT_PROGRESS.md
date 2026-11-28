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
| VOLA-055 | High | `full`, `systemwebview` | PENDING | — |
| VOLA-078 | High | `full`, `systemwebview` | PENDING | — |
| VOLA-077 | High | `full`, `systemwebview` | PENDING | — |
| VOLA-067 | High | `shared` | PENDING | — |
| VOLA-068 | Medium | `full`, `systemwebview` | PENDING | — |
| VOLA-030 | Medium | `full`, `systemwebview` | PENDING | — |
| VOLA-090 | Medium | `full`, `systemwebview` | PENDING | — |

### Волна 1 — PR-04: Блокировка профилей, приватных вкладок и `DEVICE_CREDENTIAL`

| ID | Приоритет | Область | Статус | Первопричина / Изменения / Тесты / Проверки / Риски |
| :--- | :--- | :--- | :--- | :--- |
| VOLA-057 | High | `full`, `systemwebview` | PENDING | — |
| VOLA-080 | High | `full`, `systemwebview` | PENDING | — |
| VOLA-081 | High | `full`, `systemwebview` | PENDING | — |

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
