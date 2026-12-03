#!/usr/bin/env python3
"""Nightly smoke test of the release build on an emulator (.github/workflows/nightly-smoke.yml).

Opens popular sites one by one in a fresh process - Google and VK sign-in, YouTube, banks - and
checks that the browser is still alive after the page has had time to load. A crash keeps its
logcat crash buffer, its newest tombstone and the backtrace symbolicated by Mozilla's server
(symbolicate.py). The report goes to stdout (the job log, which a cloud session can read), to a
Markdown file for the issue comment and to the job summary.

  scripts/ci/release_smoke.py --apk app-full-localRelease.apk --package io.github.mikespl187.vola.preview \\
      --report smoke.md
Exits 1 when any site crashed the browser. When the emulator itself hangs (adb gets no answer or
says the device is offline, or Android's own system_server dies and takes every app with it), the
site is marked as not checked, the emulator gets a few minutes to come back and the run goes on; a
hang is never counted as a crash of the browser.
"""

import argparse
import dataclasses
import os
import re
import subprocess
import sys
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import symbolicate  # noqa: E402

# Sites people open every day, and the ones that crashed before (#123, H1: Google sign-in).
SITES = (
    ("Google: вход", "https://accounts.google.com/"),
    ("Google: аккаунт", "https://accounts.google.com/ServiceLogin?continue=https%3A%2F%2Fmyaccount.google.com%2F"),
    ("VK ID", "https://id.vk.ru/"),
    ("VK", "https://vk.com/"),
    ("Почта Mail", "https://account.mail.ru/login"),
    ("Сбербанк Онлайн", "https://online.sberbank.ru/"),
    ("Т-Банк", "https://www.tbank.ru/login/"),
    ("ВТБ Онлайн", "https://online.vtb.ru/"),
    ("Госуслуги", "https://www.gosuslugi.ru/"),
    ("Яндекс", "https://ya.ru/"),
    ("Википедия", "https://ru.wikipedia.org/"),
    # Last: software-GPU media pages are the heaviest and have stalled SwiftShader HALs on following sites.
    ("YouTube", "https://m.youtube.com/"),
    ("YouTube: видео", "https://www.youtube.com/watch?v=jNQXAC9IVRw"),
)

# Sites after which the emulator needs a breather: two nights running, Sberbank and T-Bank right
# after YouTube found system_server stalled and the kernel reporting a workqueue lockup, with
# memory to spare (#80, I's analysis of run 39003181223) - the software GPU leaves the CPU behind.
HEAVY_SITES = {"YouTube", "YouTube: видео"}
COOLDOWN_SECONDS = 30


@dataclasses.dataclass
class SiteResult:
    name: str
    url: str
    alive: bool
    crash_log: str = ""
    tombstone: str = ""
    symbolicated: list = dataclasses.field(default_factory=list)
    loaded: bool = True  # Gecko started a content process for the page
    # When the process is gone without a crash log: why Android says it ended, what `am start` said
    # and the system log around it. Without these a quiet death (killed for memory, the app ending
    # itself) reads exactly like a crash with no trace.
    exit_info: str = ""
    start_output: str = ""
    system_log: str = ""
    # A page that never got a content process: what was in front instead (a prompt, an error page).
    screen: str = ""
    # The emulator hung on this site, so nothing about the browser is known; [stall] says how.
    stalled: bool = False
    stall: str = ""

    @property
    def quiet_death(self):
        return self.crashed and not self.alive and not self.crash_log.strip()

    @property
    def unopened(self):
        return not self.stalled and not self.crashed and not self.loaded

    @property
    def java_crash(self):
        return "FATAL EXCEPTION" in self.crash_log

    @property
    def crashed(self):
        return not self.stalled and (not self.alive or bool(self.crash_log.strip()))


class EmulatorStuck(Exception):
    """adb got no answer or Android itself restarted: the emulator, not the browser, stopped working."""


# What adb says on stderr when it lost the emulator, rather than when the command failed on it.
LOST_DEVICE_MARKERS = ("device offline", "no devices/emulators found", "device not found",
                       "device still connecting", "error: closed", "protocol fault")

# Hangs a run gets over before it stops: a hang that keeps coming back is no longer one bad page.
MAX_STALLS = 2


def adb(*args, check=False, timeout=120):
    # A hang or a lost device is never read as empty output: an empty pidof would look like a crash.
    # Once the emulator hung, adb fails at once with "device offline", and every later site read
    # as a crash with no trace (nightly runs 9.10-13.10, #134).
    try:
        result = subprocess.run(["adb", *args], capture_output=True, text=True, errors="replace",
                                timeout=timeout, check=check)
    except subprocess.TimeoutExpired:
        raise EmulatorStuck(f"adb {' '.join(args)}: no answer in {timeout} s") from None
    error = (result.stderr or "").strip()
    if result.returncode != 0 and any(marker in error.lower() for marker in LOST_DEVICE_MARKERS):
        raise EmulatorStuck(f"adb {' '.join(args)}: {error.splitlines()[-1]}")
    return result.stdout


def wait_for_boot(timeout=300):
    adb("wait-for-device", timeout=timeout)
    deadline = time.time() + timeout
    while time.time() < deadline:
        if adb("shell", "getprop", "sys.boot_completed").strip() == "1":
            adb("shell", "input", "keyevent", "82")
            return
        time.sleep(3)
    raise SystemExit("the emulator did not boot")


def enable_adb_root(timeout=300, sleep=None, attempts=10):
    """Restarts adbd as root and waits out its asynchronous disconnect/reconnect cycle."""
    sleep = sleep or time.sleep
    out = adb("root")  # tombstones are readable only as root; google_apis images allow it
    if "already running as root" not in out.lower():
        sleep(2)
    for attempt in range(attempts):
        try:
            wait_for_boot(timeout)
            return
        except EmulatorStuck:
            if attempt + 1 >= attempts:
                raise
            sleep(2)


# The workflow's own emulator command (nightly-smoke.yml), so a dead system can be started again cold.
EMULATOR_COMMAND = "SMOKE_EMULATOR_COMMAND"
EMULATOR_LOG = "SMOKE_EMULATOR_LOG"


def emulator_running():
    return subprocess.run(["pgrep", "-f", "qemu-system"], capture_output=True).returncode == 0


def restart_emulator(step):
    """Starts the emulator again after system_server died.

    adb reboot never finished booting after such a death (#218, #316: no boot_completed in 378 s),
    while a cold start of the same AVD boots in about a minute. Without the workflow's command
    (a local run) the emulator is rebooted through adb as before.
    """
    command = os.environ.get(EMULATOR_COMMAND)
    if not command:
        step("adb reboot")
        adb("reboot", timeout=60)
        time.sleep(10)
        return
    step("adb emu kill")
    try:
        adb("emu", "kill", timeout=30)
    except EmulatorStuck:
        pass
    deadline = time.time() + 30
    while emulator_running() and time.time() < deadline:
        time.sleep(2)
    if emulator_running():
        step("the emulator did not quit, killing it")
        subprocess.run(["pkill", "-9", "-f", "qemu-system"], check=False)
        time.sleep(2)
    step("starting the emulator again")
    with open(os.environ.get(EMULATOR_LOG, os.devnull), "a") as log:
        subprocess.Popen(["bash", "-c", command], stdout=log, stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL,
                         start_new_session=True)


def recover(reason="", timeout=240):
    """Whether the emulator answers again after a hang; it gets [timeout] seconds.

    After system_server died the emulator is started again: its graphics services, which outlive
    system_server, kept spinning at 100 % CPU (#264) and every later site died with the system.
    """
    started = time.time()

    def step(what):
        # Each step goes to the job log: a recovery that printed nothing left only its duration (#218).
        print(f"RECOVER +{time.time() - started:.0f} s: {what}", flush=True)

    try:
        adb("reconnect", "offline", timeout=30)
    except EmulatorStuck:
        pass
    try:
        if SYSTEM_RESTART in reason:
            restart_emulator(step)
            step("waiting for the restart")
            wait_for_boot(timeout)
            step("waiting for boot")
            enable_adb_root(timeout)
        else:
            step("waiting for boot")
            wait_for_boot(timeout)
        answered = adb("shell", "echo", "ok", timeout=30).strip() == "ok"
        step("the emulator answers" if answered else "the emulator does not answer")
        return answered
    except (EmulatorStuck, SystemExit) as error:
        step(f"gave up: {error}")
        return False


def newest_tombstone(since):
    """The text tombstone written after [since] (a set of names seen before), or ""."""
    names = adb("shell", "ls", "-t", "/data/tombstones").split()
    for name in names:
        if name not in since and not name.endswith(".pb"):
            return adb("shell", "cat", f"/data/tombstones/{name}")[:20000]
    return ""


def stuck_diagnostics():
    """What the emulator was doing when adb stopped answering, for the job log; each probe may hang too."""
    # The runner's own memory first: a runner swapping to disk stalls the emulator's disk.
    print("::group::stuck emulator: runner memory", flush=True)
    try:
        print(subprocess.run(["free", "-m"], capture_output=True, text=True, timeout=10).stdout, flush=True)
    except (OSError, subprocess.TimeoutExpired) as error:
        print(error, flush=True)
    print("::endgroup::", flush=True)
    for title, command in (
        ("memory", ["shell", "cat", "/proc/meminfo"]),
        ("load", ["shell", "top", "-b", "-n", "1", "-m", "15"]),
        ("logcat (last 150 lines)", ["logcat", "-d", "-t", "150"]),
    ):
        print(f"::group::stuck emulator: {title}", flush=True)
        try:
            print(adb(*command, timeout=30)[:20000], flush=True)
        except EmulatorStuck as error:
            print(error, flush=True)
        print("::endgroup::", flush=True)


# The log lines that tell why a process ended or never started.
SYSTEM_LOG_MARKERS = ("ActivityManager", "ActivityTaskManager", "lowmemorykiller", "lmkd", "libprocessgroup",
                      "GeckoRuntime", "GeckoThread", "Gecko", "AndroidRuntime", "DEBUG", "Process", "Vola")


def exit_reasons(dump, limit=12):
    """The ApplicationExitInfo records of `dumpsys activity exit-info`, newest first, a few lines each."""
    records, current = [], []
    for line in dump.splitlines():
        stripped = line.strip()
        if stripped.startswith("ApplicationExitInfo #"):
            if current:
                records.append(current)
            current = [stripped]
        elif current and stripped and len(current) < 6:
            current.append(stripped)
    if current:
        records.append(current)
    return "\n".join("\n".join(record) for record in records[:limit])


def system_log_tail(log, package, limit=120):
    """The lines of the main and system logs that speak of the package or of process deaths."""
    lines = [line for line in log.splitlines()
             if package in line or any(marker in line for marker in SYSTEM_LOG_MARKERS)]
    return "\n".join(lines[-limit:])


def system_server_pid():
    return adb("shell", "pidof", "system_server").strip()


SYSTEM_RESTART = "system_server перезапустился"


def system_restart(before, after):
    """How Android's system_server changed while a site was open, or "" when it stayed.

    When it dies (ANR, then killed) every app goes with it and leaves no crash log of its own: the
    night of 14.10 counted six such deaths as crashes of the browser (#134).
    """
    if not before or after == before:
        return ""
    return f"{SYSTEM_RESTART} (pid {before} → {after or 'нет'})"


def focus_lines(dump):
    """Which window has the focus and which app is in front, from `dumpsys window displays`."""
    return "\n".join(line.strip() for line in dump.splitlines()
                     if "mCurrentFocus" in line or "mFocusedApp" in line)


def has_content_process(ps_output, package):
    """Whether `ps` lists a Gecko content process (`:tab...` or GeckoView 159+ `:sandboxed_tab...`)."""
    return bool(re.search(rf"(?m)(?:^|\s){re.escape(package)}:(?:sandboxed_)?tab\S*", ps_output))


def format_crash_log(crash_log, head=25, tail=25):
    """Keeps both the exception header and the tail so StackOverflowError headers are never clipped."""
    lines = crash_log.strip().splitlines()
    if len(lines) <= head + tail:
        return lines
    omitted = len(lines) - head - tail
    return [*lines[:head], f"... ({omitted} lines omitted) ...", *lines[-tail:]]


def wait_until_responsive(timeout=90, probe_timeout=5, pause=5, clock=time.monotonic, sleep=time.sleep):
    """Waits until the emulator answers a trivial adb command quickly; EmulatorStuck when it never does.

    A site opened while the emulator is still busy with the previous one fails for the emulator's
    sake, not the browser's, so each site starts only once adb answers within [probe_timeout].
    """
    deadline = clock() + timeout
    last = ""
    while True:
        try:
            adb("shell", "true", timeout=probe_timeout)
            return
        except EmulatorStuck as error:
            last = str(error)
        if clock() >= deadline:
            raise EmulatorStuck(f"not responsive for {timeout} s before the site ({last})")
        sleep(pause)


def check_site(package, name, url, settle):
    wait_until_responsive()
    system_before = system_server_pid()
    adb("shell", "am", "force-stop", package)
    adb("logcat", "-b", "all", "-c")
    before = set(adb("shell", "ls", "/data/tombstones").split())
    start_output = adb("shell", "am", "start", "-a", "android.intent.action.VIEW", "-d", f"'{url}'", "-p", package)
    time.sleep(settle)
    restart = system_restart(system_before, system_server_pid())
    if restart:
        raise EmulatorStuck(restart)
    alive = bool(adb("shell", "pidof", package).strip())
    # Gecko renders pages in "<package>:tabN" or "<package>:sandboxed_tab..."; without one the page never started loading.
    # No screencap here: on the emulator's software GPU it hangs the system while a video plays.
    loaded = has_content_process(adb("shell", "ps", "-A", "-o", "NAME"), package)
    crash_log = adb("logcat", "-d", "-b", "crash")
    tombstone = newest_tombstone(before) if not alive or crash_log.strip() else ""
    result = SiteResult(name, url, alive, crash_log, tombstone, loaded=loaded, start_output=start_output.strip())
    if result.crashed:
        result.symbolicated = symbolicate.symbolicate(crash_log + "\n" + tombstone)
    if result.quiet_death:
        result.exit_info = exit_reasons(adb("shell", "dumpsys", "activity", "exit-info", package))
        result.system_log = system_log_tail(adb("logcat", "-d", "-b", "main,system,events", "-t", "2000"), package)
    if result.unopened:
        result.screen = (
            focus_lines(adb("shell", "dumpsys", "window", "displays"))
            or focus_lines(adb("shell", "dumpsys", "window", "windows"))
        )
        result.system_log = system_log_tail(adb("logcat", "-d", "-b", "main,system", "-t", "2000"), package)
    if name in HEAVY_SITES:
        # Stop the video before the next site, and give the emulator time to catch up.
        adb("shell", "am", "force-stop", package)
        time.sleep(COOLDOWN_SECONDS)
    return result


def report(results, version, aborted=""):
    crashed = [result for result in results if result.crashed]
    unopened = [result for result in results if result.unopened]
    verdict = "✅ без вылетов" if not crashed else f"❌ вылетов: {len(crashed)} из {len(results)}"
    if unopened:
        verdict += f" · ⚠️ не открылись: {len(unopened)}"
    stalled = [result for result in results if result.stalled]
    if stalled:
        verdict += f" · ⏸ эмулятор зависал: {len(stalled)}"
    if aborted:
        verdict += f" · ⚠️ прогон прерван: проверено {len(results)} из {len(SITES)}"
    lines = [f"## Ночной smoke-тест release · {version} · {verdict}", ""]
    if aborted:
        lines += [f"Прерван: `{aborted}`", ""]
    lines += ["| Сайт | Результат |", "|---|---|"]
    for result in results:
        if result.stalled:
            status = "⏸ эмулятор завис, сайт не проверен"
        elif result.unopened:
            status = "⚠️ страница не открылась (нет процесса вкладки)"
        elif not result.crashed:
            status = "✅ жив"
        elif result.java_crash:
            status = "❌ вылет (Java)"
        else:
            status = "❌ вылет" if not result.alive else "⚠️ сбой в журнале, процесс жив"
        lines.append(f"| [{result.name}]({result.url}) | {status} |")
    for result in stalled:
        lines += ["", f"⏸ {result.name}: `{result.stall}`"]
    for result in unopened:
        lines += ["", f"### ⚠️ {result.name}: что было на экране", ""]
        for title, text in (("Окно в фокусе (dumpsys window)", result.screen),
                            ("Журнал (процессы и Gecko)", result.system_log)):
            if text:
                lines += [f"<details><summary>{title}</summary>", "", "```", *text.splitlines(), "```",
                          "</details>"]
    for result in crashed:
        lines += ["", f"### {result.name}", f"`{result.url}`", ""]
        for number, block in enumerate(result.symbolicated, start=1):
            lines += [f"Стек {number} (расшифровка symbolication.services.mozilla.com):", "```", *block, "```"]
        crash_lines = format_crash_log(result.crash_log)
        if crash_lines:
            lines += ["<details><summary>Журнал сбоев (logcat -b crash)</summary>", "", "```", *crash_lines, "```",
                      "</details>"]
        if result.quiet_death:
            lines += ["Процесс завершился без журнала сбоев.", ""]
            for title, text in (
                ("Причина выхода (dumpsys activity exit-info)", result.exit_info),
                ("am start", result.start_output),
                ("Журнал системы (процессы и Gecko)", result.system_log),
            ):
                if text:
                    lines += [f"<details><summary>{title}</summary>", "", "```", *text.splitlines(), "```",
                              "</details>"]
    return "\n".join(lines) + "\n"


def aborted_at(reason):
    print(f"ABORT {reason}", flush=True)
    return reason


def run_sites(package, settle, check=None, recover_emulator=None):
    """The result of every site, and why the run stopped early ("" when it did not)."""
    check = check or check_site
    recover_emulator = recover_emulator or recover
    results = []
    stalls = 0
    for name, url in SITES:
        try:
            result = check(package, name, url, settle)
        except EmulatorStuck as error:  # the sites checked so far still make the report
            print(f"STALL {name}: {error}", flush=True)
            stuck_diagnostics()
            stalls += 1
            if stalls > MAX_STALLS or not recover_emulator(str(error)):
                return results, aborted_at(f"{name}: эмулятор перестал отвечать ({error})")
            results.append(SiteResult(name, url, alive=True, stalled=True, stall=str(error)))
            continue
        except Exception as error:
            return results, aborted_at(f"{name}: {type(error).__name__}: {error}")
        label = "CRASH" if result.crashed else "EMPTY" if result.unopened else "ok"
        print(f"{label:5} {name} {url}", flush=True)
        results.append(result)
    return results, ""


def main(argv):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--apk", required=True)
    parser.add_argument("--package", required=True)
    parser.add_argument("--report", required=True)
    parser.add_argument("--version", default=os.environ.get("GITHUB_SHA", "")[:7] or "local")
    parser.add_argument("--settle", type=int, default=35, help="seconds a page gets to load")
    args = parser.parse_args(argv)

    wait_for_boot()
    enable_adb_root()
    adb("install", "-r", "-g", args.apk, check=True, timeout=600)
    adb("shell", "pm", "grant", args.package, "android.permission.POST_NOTIFICATIONS")

    results, aborted = run_sites(args.package, args.settle)

    text = report(results, args.version, aborted)
    Path(args.report).write_text(text, encoding="utf-8")
    print(text, flush=True)
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a", encoding="utf-8") as handle:
            handle.write(text)
    return 1 if aborted or any(result.crashed for result in results) else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
