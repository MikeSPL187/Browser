#!/bin/bash
# Records the sha256 of every artifact Gradle resolves in gradle/verification-metadata.xml (N-05), so a
# build fails on a dependency whose checksum differs from the one recorded. Run it on a branch that
# changes a dependency (Dependabot, the GeckoView update) and commit the file with that change.
#
# Usage: scripts/ci/refresh_verification_metadata.sh [--quick] [--clean]
#   --quick resolves the dependency graphs only: enough when a library's version changes (GeckoView);
#   without it the build, tests, lint, release and benchmarks run too, which also fetch their tools.
#   --clean clears <components> in gradle/verification-metadata.xml first (preserving <configuration>)
#   so stale component versions are pruned and every sha256 is recalculated from scratch.
#
# With a warm Gradle cache, parent POMs and Gradle module files of cached dependencies are not fetched
# again and so not recorded, while CI starts empty and needs them (#498). Run it in CI, or locally
# with an empty GRADLE_USER_HOME.
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"

quick=false
clean=false
for arg in "$@"; do
  case "$arg" in
    --quick) quick=true ;;
    --clean) clean=true ;;
    *)
      echo "Unknown option: $arg" >&2
      echo "Usage: scripts/ci/refresh_verification_metadata.sh [--quick] [--clean]" >&2
      exit 2
      ;;
  esac
done

if [ "$clean" = true ]; then
  cat > gradle/verification-metadata.xml <<'EOF'
<?xml version="1.0" encoding="UTF-8"?>
<verification-metadata xmlns="https://schema.gradle.org/dependency-verification" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xsi:schemaLocation="https://schema.gradle.org/dependency-verification https://schema.gradle.org/dependency-verification/dependency-verification-1.4.xsd">
   <configuration>
      <verify-metadata>true</verify-metadata>
      <verify-signatures>false</verify-signatures>
   </configuration>
   <components/>
</verification-metadata>
EOF
fi

tasks=(resolveAllConfigurations)
if [ "$quick" = false ]; then
  tasks+=(
    lintFullDebug lintSystemwebviewDebug testFullDebugUnitTest :shared:testDebugUnitTest
    assembleFullDebugAndroidTest assembleSystemwebviewDebug
    assembleFullLocalRelease assembleSystemwebviewLocalRelease :baselineprofile:assemble
  )
fi

./gradlew --console=plain --no-configuration-cache \
  -I gradle/resolve-all.init.gradle \
  --write-verification-metadata sha256 \
  "${tasks[@]}"
git --no-pager diff --stat -- gradle/verification-metadata.xml
