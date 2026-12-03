#!/bin/bash
# Prepares a Claude Code cloud session for Vola (docs/vola/claude-tooling.md): the repository's git
# hooks, then the Android SDK in the background, so Gradle can compile and run unit tests.
set -euo pipefail

[ "${CLAUDE_CODE_REMOTE:-}" = "true" ] || exit 0
cd "${CLAUDE_PROJECT_DIR:-$(pwd)}"

# .githooks/pre-push runs scripts/ci/preflight.sh before every push.
git config core.hooksPath .githooks

# Maven Central answers 429 to bursts from the cloud's shared address: Gradle retries longer.
mkdir -p "$HOME/.gradle"
if ! grep -q "repository.max.retries" "$HOME/.gradle/gradle.properties" 2>/dev/null; then
  if [ -s "$HOME/.gradle/gradle.properties" ] && [ -n "$(tail -c 1 "$HOME/.gradle/gradle.properties")" ]; then
    printf '\n' >>"$HOME/.gradle/gradle.properties"
  fi
  cat >>"$HOME/.gradle/gradle.properties" <<'PROPS'
systemProp.org.gradle.internal.repository.max.retries=12
systemProp.org.gradle.internal.repository.initial.backoff=3000
PROPS
fi

SDK="${ANDROID_HOME:-$HOME/android-sdk}"
PLATFORM="platforms;android-37.2" # build.yml: ANDROID_PLATFORM
READY="$SDK/.vola-sdk-ready"
if [ -n "${CLAUDE_ENV_FILE:-}" ]; then
  {
    echo "export ANDROID_HOME=\"$SDK\""
    echo "export ANDROID_SDK_ROOT=\"$SDK\""
  } >> "$CLAUDE_ENV_FILE"
fi
[ -f "$READY" ] && exit 0

# The rest takes a few minutes; the session starts meanwhile. preflight.sh waits for $READY.
echo '{"async": true, "asyncTimeout": 1200000}'
LOG="$SDK/.vola-sdk-install.log"
mkdir -p "$SDK"
exec >"$LOG" 2>&1

if [ ! -x "$SDK/cmdline-tools/latest/bin/sdkmanager" ]; then
  tmp="$(mktemp -d)"
  trap 'rm -rf "$tmp"' EXIT
  curl -fsSL https://dl.google.com/android/repository/repository2-3.xml -o "$tmp/repository2-3.xml"
  zip_name="$(grep -o 'commandlinetools-linux-[0-9]*_latest\.zip' "$tmp/repository2-3.xml" | sort -V | tail -n 1)"
  expected_sha1="$(python3 -c '
import sys, xml.etree.ElementTree as ET
tree = ET.parse(sys.argv[1])
target = sys.argv[2]
for archive in tree.findall(".//{*}archive"):
    complete = archive.find("{*}complete")
    if complete is None:
        continue
    url = complete.findtext("{*}url")
    checksum = complete.findtext("{*}checksum")
    if url == target and checksum:
        print(checksum.strip())
        break
' "$tmp/repository2-3.xml" "$zip_name")"
  [ -n "$expected_sha1" ]
  curl -fsSL "https://dl.google.com/android/repository/$zip_name" -o "$tmp/tools.zip"
  echo "$expected_sha1  $tmp/tools.zip" | sha1sum -c - >/dev/null
  unzip -q "$tmp/tools.zip" -d "$tmp"
  mkdir -p "$SDK/cmdline-tools"
  rm -rf "$SDK/cmdline-tools/latest"
  mv "$tmp/cmdline-tools" "$SDK/cmdline-tools/latest"
  rm -rf "$tmp"
  trap - EXIT
fi
sdkmanager="$SDK/cmdline-tools/latest/bin/sdkmanager"
# Licences accepted here let Gradle fetch the build tools the Android plugin asks for.
yes | "$sdkmanager" --sdk_root="$SDK" --licenses >/dev/null || true
"$sdkmanager" --sdk_root="$SDK" "platform-tools" "$PLATFORM"
touch "$READY"
echo "Android SDK ready in $SDK"
