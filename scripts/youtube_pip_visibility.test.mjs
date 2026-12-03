import assert from "node:assert/strict";
import fs from "node:fs";
import test from "node:test";
import vm from "node:vm";

const CONTENT_SOURCE = fs.readFileSync(
  new URL("../app/src/gecko/assets/candy_privacy/content.js", import.meta.url),
  "utf8",
);

test("YouTube capture-phase visibilitychange listener invokes PiP playback scheduler before stopImmediatePropagation", () => {
  const windowListeners = [];
  const docWrapped = {};
  let scheduledCalls = 0;

  // Extract and execute just the top YouTube visibilitychange guard block with a stub scheduler.
  const guardMatch = CONTENT_SOURCE.match(
    /const candyUsesBackgroundVideoVisibilityFix =[\s\S]*?^\}/m,
  );
  assert.ok(guardMatch, "expected YouTube background visibility fix block in content.js");

  const context = vm.createContext({
    location: { hostname: "m.youtube.com" },
    document: { wrappedJSObject: docWrapped },
    window: {
      addEventListener(type, fn, capture) {
        windowListeners.push({ type, fn, capture });
      },
    },
    candyPictureInPicturePlayback: { expected: false },
    scheduleCandyPictureInPicturePlayback() {
      scheduledCalls += 1;
    },
    Object,
  });

  vm.runInContext(guardMatch[0], context);
  assert.equal(windowListeners.length, 1);
  assert.equal(windowListeners[0].type, "visibilitychange");
  assert.equal(windowListeners[0].capture, true);

  let stopped = false;
  const event = {
    stopImmediatePropagation() {
      stopped = true;
    },
  };

  // When PiP playback is not expected, stops propagation without scheduling PiP.
  windowListeners[0].fn(event);
  assert.equal(stopped, true);
  assert.equal(scheduledCalls, 0);

  // When PiP playback IS expected, invokes scheduleCandyPictureInPicturePlayback before stopping propagation.
  let scheduledBeforeStop = false;
  context.candyPictureInPicturePlayback.expected = true;
  context.scheduleCandyPictureInPicturePlayback = () => {
    scheduledBeforeStop = !stopped;
    scheduledCalls += 1;
  };
  stopped = false;
  windowListeners[0].fn(event);
  assert.equal(stopped, true);
  assert.equal(scheduledCalls, 1);
  assert.equal(scheduledBeforeStop, true);
});
