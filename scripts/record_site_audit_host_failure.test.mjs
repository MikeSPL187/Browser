import assert from "node:assert/strict";
import test from "node:test";

import { parseHostFailureArgs } from "./record_site_audit_host_failure.mjs";

test("defaults optional duration-ms to 0 and accepts valid passes", () => {
  const parsed = parseHostFailureArgs(["current", "42", "app.apk", "timeout"]);
  assert.deepEqual(parsed, {
    pass: "current",
    rank: 42,
    appApkPath: "app.apk",
    reason: "timeout",
    durationMillis: 0,
  });
  const withDuration = parseHostFailureArgs(["safe-area", "1", "app.apk", "timeout", "1500"]);
  assert.equal(withDuration.durationMillis, 1500);
});

test("rejects traversal or unknown pass values and blank duration-ms", () => {
  assert.throws(
    () => parseHostFailureArgs(["../escape", "1", "app.apk", "timeout"]),
    /Invalid pass/,
  );
  assert.throws(
    () => parseHostFailureArgs(["unknown", "1", "app.apk", "timeout"]),
    /Invalid pass/,
  );
  assert.throws(
    () => parseHostFailureArgs(["current", "1", "app.apk", "timeout", ""]),
    /duration-ms/,
  );
  assert.throws(
    () => parseHostFailureArgs(["current", "1", "app.apk", "timeout", "   "]),
    /duration-ms/,
  );
  assert.throws(
    () => parseHostFailureArgs(["current", "1", "app.apk", "timeout", "-1"]),
    /duration-ms/,
  );
});
