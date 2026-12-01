# Vola agent guide (inherited from Candy Browser)

> Project rules for Vola live in `CLAUDE.md` and take precedence over this file. In Vola, CI
> (`.github/workflows/build.yml`) is the source of truth; local environments may have no Android SDK or emulator.

## Start here

| Work | Read first |
| --- | --- |
| Any code change | [`docs/README.md`](docs/README.md), then the matching feature `README.md` |
| Kotlin, Compose, tests, scripts | [`.agents/skills/coding-style/SKILL.md`](.agents/skills/coding-style/SKILL.md) and only the relevant references |
| Filter assets or site defaults | [`docs/privacy-protection/README.md`](docs/privacy-protection/README.md) and the matching generator script |
| Release or signing | [`docs/vola/signing.md`](docs/vola/signing.md) and [`.github/workflows/build.yml`](.github/workflows/build.yml) (`release` job) |

## Project map

| Area | Responsibility |
| --- | --- |
| `MainActivity.kt` | Android lifecycle, activity-result contracts, intents, root composition |
| `browser/BrowserController.kt` | Browser/WebView orchestration and observable app state |
| `ui/` | Compose screens, motion, layout, presentation rules |
| `browser/` | Browser models, WebView policies, commands, permissions, integrations |
| `data/` | Stores, repositories, persistence and deterministic data rules |
| `blocking/` | Network/cosmetic filtering, Candy Rules, Privacy X-Ray |
| `capsule/` | Site Capsule model, navigation, shortcuts and editor contracts |
| `reader/` | Reader extraction, library, session and speech |

## Working rules

- Keep `MainActivity`, `BrowserController`, and `BrowserScreen` focused on wiring and orchestration. Put new deterministic decisions in focused models or `*Rules` objects.
- Keep Android/WebView effects at package edges; unit-test policy without Android when possible.
- Preserve private-mode boundaries: no private tabs, trails, rules, permissions, or reader state may enter persistent storage. Never issue remote search-suggestion requests for private input.
- Reuse `BrowserUriPolicy`, permission origin rules, and existing filter validators for untrusted input.
- Compare neighboring production code and mirrored tests before editing. Follow `$coding-style`.
- Update feature docs when behavior, invariants, storage, or ownership changes. Keep feature `README.md` files as lookup tables.

## Verification

- CI ([`.github/workflows/build.yml`](.github/workflows/build.yml) and [`.github/workflows/instrumented.yml`](.github/workflows/instrumented.yml)) is the source of truth for builds and Android tests. Local environments (such as Termux or cloud sessions without an Android SDK/emulator) run `bash scripts/ci/preflight.sh --fast` and rely on CI for Gradle/Android checks.
- If an optional local emulator or physical device is available, keep sessions isolated: dedicate one device per agent session, set `ANDROID_SERIAL` for Gradle device tests, and pass the same explicit serial with `adb -s` for every ADB command.

| Change | Minimum check |
| --- | --- |
| Pure Kotlin rules/models | `./gradlew testFullDebugUnitTest testSystemwebviewDebugUnitTest :shared:testDebugUnitTest` |
| Android resources, manifest, build config | `./gradlew lintFullDebug lintSystemwebviewDebug assembleFullDebug assembleSystemwebviewDebug` |
| Compose, WebView, storage, Android contracts | Unit tests above plus CI instrumented suite (`.github/workflows/instrumented.yml`, or relevant `src/androidTest` on API 35+ if an emulator is available) |
| Filter compiler or generated assets | `bash scripts/ci/preflight.sh --fast` (matching script tests plus clean generated-asset diff) |
| Release path | Follow `.github/workflows/build.yml` (`release` job) and [`docs/vola/signing.md`](docs/vola/signing.md); never expose or commit signing material |
