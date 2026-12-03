#!/usr/bin/env python3

import os
import re
import subprocess
import unittest
from pathlib import Path


PROJECT_ROOT = Path(__file__).resolve().parent.parent


def _env(primary: str, legacy: str, default: str) -> str:
    return os.environ.get(primary) or os.environ.get(legacy) or default


REQUIRE_APK = os.environ.get("VOLA_REQUIRE_APK") == "1"
REQUIRE_USER_CA_APK = os.environ.get("VOLA_REQUIRE_USER_CA_APK") == "1"

STANDARD_APK = Path(
    _env(
        "VOLA_STANDARD_APK",
        "CANDY_STANDARD_APK",
        str(PROJECT_ROOT / "app/build/outputs/apk/full/debug/app-full-debug.apk"),
    ),
)
SYSTEM_WEBVIEW_APK = Path(
    _env(
        "VOLA_SYSTEM_WEBVIEW_APK",
        "CANDY_SYSTEM_WEBVIEW_APK",
        str(PROJECT_ROOT / "app/build/outputs/apk/systemwebview/debug/app-systemwebview-debug.apk"),
    ),
)
USER_CA_APK = Path(
    _env(
        "VOLA_USER_CA_APK",
        "CANDY_USER_CA_APK",
        str(PROJECT_ROOT / "app/build/outputs/apk/full/userCaDebug/app-full-userCaDebug.apk"),
    ),
)
STANDARD_APPLICATION_ID = _env(
    "VOLA_STANDARD_APPLICATION_ID",
    "CANDY_STANDARD_APPLICATION_ID",
    "io.github.mikespl187.vola.debug",
)
SYSTEM_WEBVIEW_APPLICATION_ID = _env(
    "VOLA_SYSTEM_WEBVIEW_APPLICATION_ID",
    "CANDY_SYSTEM_WEBVIEW_APPLICATION_ID",
    "io.github.mikespl187.vola.systemwebview.debug",
)
USER_CA_APPLICATION_ID = _env(
    "VOLA_USER_CA_APPLICATION_ID",
    "CANDY_USER_CA_APPLICATION_ID",
    "io.github.mikespl187.vola.ca.debug",
)
STANDARD_APP_LABEL = _env("VOLA_STANDARD_APP_LABEL", "CANDY_STANDARD_APP_LABEL", "Vola Debug")
SYSTEM_WEBVIEW_APP_LABEL = _env(
    "VOLA_SYSTEM_WEBVIEW_APP_LABEL",
    "CANDY_SYSTEM_WEBVIEW_APP_LABEL",
    "Vola Debug",
)
USER_CA_APP_LABEL = _env("VOLA_USER_CA_APP_LABEL", "CANDY_USER_CA_APP_LABEL", "Vola CA Debug")
STANDARD_LAUNCHER_FOREGROUND = _env(
    "VOLA_STANDARD_LAUNCHER_FOREGROUND",
    "CANDY_STANDARD_LAUNCHER_FOREGROUND",
    "drawable/ic_launcher_foreground_debug",
)
SYSTEM_WEBVIEW_LAUNCHER_FOREGROUND = _env(
    "VOLA_SYSTEM_WEBVIEW_LAUNCHER_FOREGROUND",
    "CANDY_SYSTEM_WEBVIEW_LAUNCHER_FOREGROUND",
    "drawable/ic_launcher_foreground_debug",
)
USER_CA_LAUNCHER_FOREGROUND = _env(
    "VOLA_USER_CA_LAUNCHER_FOREGROUND",
    "CANDY_USER_CA_LAUNCHER_FOREGROUND",
    "drawable/ic_launcher_foreground_ca",
)
STANDARD_LAUNCHER_MONOCHROME = _env(
    "VOLA_STANDARD_LAUNCHER_MONOCHROME",
    "CANDY_STANDARD_LAUNCHER_MONOCHROME",
    "drawable/ic_launcher_monochrome_debug",
)
SYSTEM_WEBVIEW_LAUNCHER_MONOCHROME = _env(
    "VOLA_SYSTEM_WEBVIEW_LAUNCHER_MONOCHROME",
    "CANDY_SYSTEM_WEBVIEW_LAUNCHER_MONOCHROME",
    "drawable/ic_launcher_monochrome_debug",
)
USER_CA_LAUNCHER_MONOCHROME = _env(
    "VOLA_USER_CA_LAUNCHER_MONOCHROME",
    "CANDY_USER_CA_LAUNCHER_MONOCHROME",
    "drawable/ic_launcher_monochrome_ca",
)


def build_tools_version(path: Path) -> tuple[int, ...]:
    return tuple(int(part) for part in re.findall(r"\d+", path.parent.name))


def find_aapt2() -> Path:
    sdk_root = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if not sdk_root:
        raise RuntimeError("ANDROID_HOME or ANDROID_SDK_ROOT must point to an Android SDK.")
    candidates = [
        path
        for path in (Path(sdk_root) / "build-tools").glob("*/aapt2")
        if path.is_file()
    ]
    if not candidates:
        raise RuntimeError(f"No aapt2 found below {sdk_root}/build-tools.")
    return max(candidates, key=build_tools_version)


def aapt2_dump(aapt2: Path, apk: Path, subcommand: str, resource: str | None = None) -> str:
    if not apk.is_file():
        raise RuntimeError(f"APK does not exist: {apk}")
    command = [str(aapt2), "dump", subcommand]
    if resource is not None:
        command.extend(("--file", resource))
    command.append(str(apk))
    try:
        return subprocess.run(
            command,
            check=True,
            capture_output=True,
            text=True,
        ).stdout
    except subprocess.CalledProcessError as error:
        detail = error.stderr.strip() or error.stdout.strip()
        raise RuntimeError(f"aapt2 failed for {apk}: {detail}") from error


def xml_resources(output: str) -> dict[str, tuple[str, str]]:
    return {
        resource_id.lower(): (name, file_path)
        for resource_id, name, file_path in re.findall(
            r"resource (0x[0-9a-fA-F]+) xml/([A-Za-z0-9_]+)\s+"
            r"\(\) \(file\) ([^ ]+) type=XML",
            output,
        )
    }


def resource_names(output: str) -> dict[str, str]:
    return {
        resource_id.lower(): name
        for resource_id, name in re.findall(
            r"resource (0x[0-9a-fA-F]+) ([A-Za-z0-9_]+/[A-Za-z0-9_]+)",
            output,
        )
    }


def resource_files(output: str) -> dict[str, str]:
    return {
        name: file_path
        for name, file_path in re.findall(
            r"resource 0x[0-9a-fA-F]+ ([A-Za-z0-9_]+/[A-Za-z0-9_]+)\s+"
            r"\([^)]*\) \(file\) ([^ ]+) type=[A-Z]+",
            output,
        )
    }


def resource_string_values(output: str) -> dict[str, str]:
    return {
        resource_id.lower(): value
        for resource_id, value in re.findall(
            r"resource (0x[0-9a-fA-F]+) string/[A-Za-z0-9_]+\s+\(\) \"([^\"]*)\"",
            output,
        )
    }


def manifest_package(output: str) -> str:
    match = re.search(r'^\s*A: package="([^"]+)"', output, re.MULTILINE)
    if match is None:
        raise AssertionError("Manifest package missing from aapt2 output.")
    return match.group(1)


def application_attributes(output: str) -> str:
    """Returns only the direct attribute lines of the <application> element from aapt2 xmltree output."""
    lines = output.splitlines()
    start_idx = None
    app_indent = 0
    for idx, line in enumerate(lines):
        match = re.match(r"^(\s*)E: application\b", line)
        if match is not None:
            start_idx = idx + 1
            app_indent = len(match.group(1))
            break
    if start_idx is None:
        raise AssertionError("Application element missing from aapt2 output.")

    attrs: list[str] = []
    for line in lines[start_idx:]:
        stripped = line.lstrip()
        if not stripped:
            continue
        indent = len(line) - len(stripped)
        if indent <= app_indent:
            break
        if stripped.startswith("E:"):
            break
        if stripped.startswith("A:"):
            attrs.append(line)
    return "\n".join(attrs)


def manifest_label(output: str, string_values: dict[str, str]) -> str:
    app_block = application_attributes(output)
    match = re.search(r':label\([^)]*\)="([^"]+)"', app_block)
    if match is not None:
        return match.group(1)
    reference = re.search(r":label\([^)]*\)=@(0x[0-9a-fA-F]+)", app_block)
    if reference is None:
        raise AssertionError("Application label missing from aapt2 output.")
    resource_id = reference.group(1).lower()
    if resource_id not in string_values:
        raise AssertionError(f"Application label value missing for resource: {resource_id}")
    return string_values[resource_id]


def referenced_resource(output: str, attribute: str, resources: dict[str, str]) -> str:
    app_block = application_attributes(output)
    match = re.search(
        rf":{re.escape(attribute)}\([^)]*\)=@(0x[0-9a-fA-F]+)",
        app_block,
    )
    if match is None:
        raise AssertionError(f"Resource attribute missing: {attribute}")
    resource_id = match.group(1).lower()
    if resource_id not in resources:
        raise AssertionError(f"Unknown resource ID for {attribute}: {resource_id}")
    return resources[resource_id]


def adaptive_icon_layer(output: str, layer: str, resources: dict[str, str]) -> str:
    match = re.search(
        rf"E: {re.escape(layer)}[^\n]*\n\s+A: .*:drawable\([^)]*\)="
        r"@(0x[0-9a-fA-F]+)",
        output,
    )
    if match is None:
        raise AssertionError(f"Adaptive icon layer missing: {layer}")
    resource_id = match.group(1).lower()
    if resource_id not in resources:
        raise AssertionError(f"Unknown resource ID for {layer}: {resource_id}")
    return resources[resource_id]


def manifest_network_config(
    output: str,
    resources: dict[str, tuple[str, str]],
) -> str:
    app_block = application_attributes(output)
    match = re.search(r":networkSecurityConfig\([^)]*\)=@(0x[0-9a-fA-F]+)", app_block)
    if match is None:
        raise AssertionError("Manifest networkSecurityConfig missing from aapt2 output.")
    resource_id = match.group(1).lower()
    if resource_id not in resources:
        raise AssertionError(f"Unknown network security resource ID: {resource_id}")
    return resources[resource_id][0]


def should_skip_apk_tests(require_apk: bool, require_user_ca_apk: bool, missing_apks: list[Path]) -> bool:
    return not (require_apk or require_user_ca_apk) and bool(missing_apks)


def xml_resource_file(resources: dict[str, tuple[str, str]], name: str) -> str:
    matches = [
        file_path
        for resource_name, file_path in resources.values()
        if resource_name == name
    ]
    if len(matches) != 1:
        raise AssertionError(f"Expected one xml/{name} resource, found {len(matches)}.")
    return matches[0]


def certificate_sources(output: str) -> list[str]:
    return re.findall(r'^\s*A: src="([^"]+)"', output, re.MULTILINE)


REQUIRED_APKS = [STANDARD_APK, SYSTEM_WEBVIEW_APK] + ([USER_CA_APK] if REQUIRE_USER_CA_APK else [])
MISSING_APKS = [path for path in REQUIRED_APKS if not path.is_file()]


@unittest.skipIf(
    should_skip_apk_tests(REQUIRE_APK, REQUIRE_USER_CA_APK, MISSING_APKS),
    f"build the APKs first (missing: {', '.join(map(str, MISSING_APKS))})",
)
class NetworkSecurityApkTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.aapt2 = find_aapt2()
        cls.standard_manifest = aapt2_dump(
            cls.aapt2,
            STANDARD_APK,
            "xmltree",
            "AndroidManifest.xml",
        )
        cls.system_webview_manifest = aapt2_dump(
            cls.aapt2,
            SYSTEM_WEBVIEW_APK,
            "xmltree",
            "AndroidManifest.xml",
        )
        cls.standard_resource_dump = aapt2_dump(cls.aapt2, STANDARD_APK, "resources")
        cls.system_webview_resource_dump = aapt2_dump(cls.aapt2, SYSTEM_WEBVIEW_APK, "resources")
        cls.standard_resources = xml_resources(cls.standard_resource_dump)
        cls.system_webview_resources = xml_resources(cls.system_webview_resource_dump)
        cls.standard_resource_names = resource_names(cls.standard_resource_dump)
        cls.system_webview_resource_names = resource_names(cls.system_webview_resource_dump)
        cls.standard_resource_files = resource_files(cls.standard_resource_dump)
        cls.system_webview_resource_files = resource_files(cls.system_webview_resource_dump)
        cls.standard_string_values = resource_string_values(cls.standard_resource_dump)
        cls.system_webview_string_values = resource_string_values(cls.system_webview_resource_dump)
        cls.has_user_ca = USER_CA_APK.is_file() or REQUIRE_USER_CA_APK
        if cls.has_user_ca:
            cls.user_ca_manifest = aapt2_dump(
                cls.aapt2,
                USER_CA_APK,
                "xmltree",
                "AndroidManifest.xml",
            )
            cls.user_ca_resource_dump = aapt2_dump(cls.aapt2, USER_CA_APK, "resources")
            cls.user_ca_resources = xml_resources(cls.user_ca_resource_dump)
            cls.user_ca_resource_names = resource_names(cls.user_ca_resource_dump)
            cls.user_ca_resource_files = resource_files(cls.user_ca_resource_dump)
            cls.user_ca_string_values = resource_string_values(cls.user_ca_resource_dump)

    def test_standard_apk_trusts_only_system_certificates(self):
        self.assertEqual(
            "network_security_config",
            manifest_network_config(self.standard_manifest, self.standard_resources),
        )
        self.assertNotIn(
            "network_security_config_user_ca",
            [name for name, _ in self.standard_resources.values()],
        )
        config = aapt2_dump(
            self.aapt2,
            STANDARD_APK,
            "xmltree",
            xml_resource_file(self.standard_resources, "network_security_config"),
        )
        self.assertIn("cleartextTrafficPermitted=true", config)
        self.assertEqual(["system"], certificate_sources(config))

    def test_user_ca_apk_trusts_system_and_user_certificates(self):
        if not self.has_user_ca:
            self.skipTest(f"userCa APK not built ({USER_CA_APK})")
        self.assertEqual(
            "network_security_config_user_ca",
            manifest_network_config(self.user_ca_manifest, self.user_ca_resources),
        )
        config = aapt2_dump(
            self.aapt2,
            USER_CA_APK,
            "xmltree",
            xml_resource_file(self.user_ca_resources, "network_security_config_user_ca"),
        )
        self.assertIn("cleartextTrafficPermitted=true", config)
        self.assertEqual(["system", "user"], certificate_sources(config))

    def test_system_webview_apk_trusts_only_system_certificates(self):
        self.assertEqual(
            "network_security_config",
            manifest_network_config(self.system_webview_manifest, self.system_webview_resources),
        )
        self.assertNotIn(
            "network_security_config_user_ca",
            [name for name, _ in self.system_webview_resources.values()],
        )
        config = aapt2_dump(
            self.aapt2,
            SYSTEM_WEBVIEW_APK,
            "xmltree",
            xml_resource_file(self.system_webview_resources, "network_security_config"),
        )
        self.assertIn("cleartextTrafficPermitted=true", config)
        self.assertEqual(["system"], certificate_sources(config))

    def test_channels_use_isolated_package_identities_and_explicit_labels(self):
        self.assertEqual(STANDARD_APPLICATION_ID, manifest_package(self.standard_manifest))
        self.assertEqual(
            SYSTEM_WEBVIEW_APPLICATION_ID,
            manifest_package(self.system_webview_manifest),
        )
        self.assertEqual(
            STANDARD_APP_LABEL,
            manifest_label(self.standard_manifest, self.standard_string_values),
        )
        self.assertEqual(
            SYSTEM_WEBVIEW_APP_LABEL,
            manifest_label(self.system_webview_manifest, self.system_webview_string_values),
        )
        if self.has_user_ca:
            self.assertEqual(USER_CA_APPLICATION_ID, manifest_package(self.user_ca_manifest))
            self.assertEqual(
                USER_CA_APP_LABEL,
                manifest_label(self.user_ca_manifest, self.user_ca_string_values),
            )

    def test_channels_use_distinct_launcher_identity_resources(self):
        manifests_and_resources = [
            (
                STANDARD_APK,
                self.standard_manifest,
                self.standard_resource_names,
                self.standard_resource_files,
                STANDARD_LAUNCHER_FOREGROUND,
                STANDARD_LAUNCHER_MONOCHROME,
            ),
            (
                SYSTEM_WEBVIEW_APK,
                self.system_webview_manifest,
                self.system_webview_resource_names,
                self.system_webview_resource_files,
                SYSTEM_WEBVIEW_LAUNCHER_FOREGROUND,
                SYSTEM_WEBVIEW_LAUNCHER_MONOCHROME,
            ),
        ]
        if self.has_user_ca:
            manifests_and_resources.append(
                (
                    USER_CA_APK,
                    self.user_ca_manifest,
                    self.user_ca_resource_names,
                    self.user_ca_resource_files,
                    USER_CA_LAUNCHER_FOREGROUND,
                    USER_CA_LAUNCHER_MONOCHROME,
                ),
            )
        for apk, manifest, resources, files, expected_foreground, expected_monochrome in (
            manifests_and_resources
        ):
            for manifest_attribute in ("icon", "roundIcon"):
                launcher_name = referenced_resource(manifest, manifest_attribute, resources)
                if launcher_name not in files:
                    raise AssertionError(f"Launcher resource file missing: {launcher_name}")
                launcher = aapt2_dump(
                    self.aapt2,
                    apk,
                    "xmltree",
                    files[launcher_name],
                )
                self.assertEqual(
                    expected_foreground,
                    adaptive_icon_layer(launcher, "foreground", resources),
                )
                self.assertEqual(
                    expected_monochrome,
                    adaptive_icon_layer(launcher, "monochrome", resources),
                )


class ManifestParsingUnitTest(unittest.TestCase):
    SAMPLE_XMLTREE = """\
N: android=http://schemas.android.com/apk/res/android (line=1)
  E: manifest (line=1)
    A: package="io.github.mikespl187.vola" (Raw: "io.github.mikespl187.vola")
    E: application (line=10)
      A: http://schemas.android.com/apk/res/android:label(0x01010001)=@0x7f110001
      A: http://schemas.android.com/apk/res/android:icon(0x01010002)=@0x7f0e0001
      A: http://schemas.android.com/apk/res/android:networkSecurityConfig(0x01010527)=@0x7f140001
      E: activity (line=20)
        A: http://schemas.android.com/apk/res/android:label(0x01010001)="Activity Literal Label" (Raw: "Activity Literal Label")
        A: http://schemas.android.com/apk/res/android:icon(0x01010002)=@0x7f0e9999
"""

    def test_manifest_label_scopes_to_application_element(self):
        self.assertEqual(
            "Vola",
            manifest_label(self.SAMPLE_XMLTREE, {"0x7f110001": "Vola"}),
        )

    def test_referenced_resource_and_network_config_scope_to_application_element(self):
        self.assertEqual(
            "mipmap/ic_launcher",
            referenced_resource(
                self.SAMPLE_XMLTREE,
                "icon",
                {"0x7f0e0001": "mipmap/ic_launcher", "0x7f0e9999": "mipmap/other"},
            ),
        )
        self.assertEqual(
            "network_security_config",
            manifest_network_config(
                self.SAMPLE_XMLTREE,
                {"0x7f140001": ("network_security_config", "res/xml/network_security_config.xml")},
            ),
        )

    def test_skip_guard_does_not_fail_open_when_only_user_ca_is_required(self):
        missing = [Path("missing.apk")]
        self.assertTrue(should_skip_apk_tests(False, False, missing))
        self.assertFalse(should_skip_apk_tests(True, False, missing))
        self.assertFalse(should_skip_apk_tests(False, True, missing))
        self.assertFalse(should_skip_apk_tests(False, False, []))


if __name__ == "__main__":
    unittest.main()
