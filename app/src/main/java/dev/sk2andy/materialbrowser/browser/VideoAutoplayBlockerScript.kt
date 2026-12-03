package dev.sk2andy.materialbrowser.browser

internal object VideoAutoplayBlockerScript {
    val installScript: String = """
        (() => {
          const mediaPrototype = window.HTMLMediaElement?.prototype;
          const videoType = window.HTMLVideoElement;
          if (!mediaPrototype || !videoType) return;

          const originalPause = mediaPrototype.pause;
          const playbackGrants = new WeakMap();
          let activationGeneration = 0;

          const grantPlayback = (video) => {
            playbackGrants.set(video, performance.now() + 1000);
          };
          const consumePlaybackGrant = (video) => {
            const expiresAt = playbackGrants.get(video) ?? 0;
            playbackGrants.delete(video);
            return expiresAt >= performance.now();
          };
          const hasCurrentTrustedActivation = () =>
            activationGeneration !== 0 && (navigator.userActivation?.isActive ?? true);
          const associatedGestureVideo = (event) => {
            if (event.type === 'pointerdown') return null;
            const eventPath = event.composedPath?.() ?? [event.target];
            const directVideo = eventPath.find((node) => node instanceof videoType);
            if (directVideo) return directVideo;
            for (const node of eventPath) {
              if (!(node instanceof Element)) continue;
              const className = typeof node.className === 'string' ? node.className : '';
              const identity = `${'$'}{node.localName} ${'$'}{node.id} ${'$'}{className}`;
              if (!/(player|video|media)/i.test(identity)) continue;
              const videos = node.querySelectorAll('video');
              if (videos.length === 1) return videos[0];
            }
            return null;
          };
          const beginTrustedActivation = (event) => {
            if (!event.isTrusted) return;
            const generation = ++activationGeneration;
            const video = associatedGestureVideo(event);
            if (video) grantPlayback(video);
            queueMicrotask(() => {
              if (activationGeneration === generation) activationGeneration = 0;
            });
          };

          const observedShadowRoots = new WeakSet();
          const guardedPrototypes = new WeakSet();
          const stopAutomaticPlayback = (event) => {
            const video = event.target;
            if (!video || typeof video.tagName !== 'string' || video.tagName.toUpperCase() !== 'VIDEO') return;
            if (consumePlaybackGrant(video) || hasCurrentTrustedActivation()) return;
            originalPause.call(video);
          };
          const observeShadowRoot = (shadowRoot) => {
            if (!shadowRoot || observedShadowRoots.has(shadowRoot)) return;
            observedShadowRoots.add(shadowRoot);
            mutationObserver.observe(shadowRoot, {
              attributes: true,
              attributeFilter: ['autoplay'],
              childList: true,
              subtree: true
            });
            shadowRoot.addEventListener('play', stopAutomaticPlayback, true);
            blockAutoplayAttribute(shadowRoot, true);
          };
          const patchMediaPrototypeForWindow = (targetWin) => {
            try {
              if (!targetWin) return;
              const targetProto = targetWin.HTMLMediaElement?.prototype;
              const targetVideoType = targetWin.HTMLVideoElement;
              if (!targetProto || !targetVideoType || guardedPrototypes.has(targetProto)) return;
              guardedPrototypes.add(targetProto);
              const targetPlayDesc = Object.getOwnPropertyDescriptor(targetProto, 'play');
              const targetOriginalPlay = targetProto.play;
              const targetBlockedPlay = function(...args) {
                const isVideo = this instanceof videoType || this instanceof targetVideoType;
                if (!isVideo) return targetOriginalPlay.apply(this, args);
                if (!hasCurrentTrustedActivation() && !consumePlaybackGrant(this)) {
                  return Promise.reject(
                    new DOMException('Video playback requires user interaction.', 'NotAllowedError')
                  );
                }
                grantPlayback(this);
                try {
                  const result = targetOriginalPlay.apply(this, args);
                  result?.then?.(undefined, () => playbackGrants.delete(this));
                  return result;
                } catch (error) {
                  playbackGrants.delete(this);
                  throw error;
                }
              };
              if (targetPlayDesc) {
                Object.defineProperty(targetProto, 'play', { ...targetPlayDesc, value: targetBlockedPlay });
              } else {
                targetProto.play = targetBlockedPlay;
              }
            } catch (_) {}
          };
          const guardFrameWindow = (frame) => {
            try {
              if (frame?.contentWindow) patchMediaPrototypeForWindow(frame.contentWindow);
            } catch (_) {}
          };
          const blockAutoplayAttribute = (root, scanShadowHosts = false) => {
            if (!root) return;
            if (root instanceof videoType) {
              if (root.autoplay) root.autoplay = false;
              if (!root.paused) originalPause.call(root);
              return;
            }
            if (root.shadowRoot) observeShadowRoot(root.shadowRoot);
            if (root.tagName === 'IFRAME') guardFrameWindow(root);
            const videos = root.querySelectorAll?.('video[autoplay]') ?? [];
            for (const video of videos) {
              if (video.autoplay) video.autoplay = false;
              if (!video.paused) originalPause.call(video);
            }
            const iframes = root.querySelectorAll?.('iframe') ?? [];
            for (const frame of iframes) {
              guardFrameWindow(frame);
            }
            if (scanShadowHosts) {
              const elements = root.querySelectorAll?.('*') ?? [];
              for (const el of elements) {
                if (el.shadowRoot) observeShadowRoot(el.shadowRoot);
              }
            }
          };
          const mutationObserver = new MutationObserver((records) => {
            for (const record of records) {
              if (record.type === 'attributes') {
                blockAutoplayAttribute(record.target);
              } else {
                for (const node of record.addedNodes) {
                  if (node.nodeType === Node.ELEMENT_NODE) blockAutoplayAttribute(node);
                }
              }
            }
          });
          mutationObserver.observe(document, {
            attributes: true,
            attributeFilter: ['autoplay'],
            childList: true,
            subtree: true
          });
          const originalAttachShadow = Element.prototype.attachShadow;
          if (typeof originalAttachShadow === 'function') {
            Element.prototype.attachShadow = function(init) {
              const shadow = originalAttachShadow.call(this, init);
              observeShadowRoot(shadow);
              return shadow;
            };
          }
          const iframeProto = window.HTMLIFrameElement?.prototype;
          if (iframeProto) {
            for (const prop of ['contentWindow', 'contentDocument']) {
              const desc = Object.getOwnPropertyDescriptor(iframeProto, prop);
              if (desc && typeof desc.get === 'function' && desc.configurable) {
                Object.defineProperty(iframeProto, prop, {
                  ...desc,
                  get() {
                    const value = desc.get.call(this);
                    if (prop === 'contentWindow' && value) patchMediaPrototypeForWindow(value);
                    else if (prop === 'contentDocument' && value?.defaultView) patchMediaPrototypeForWindow(value.defaultView);
                    return value;
                  }
                });
              }
            }
          }
          patchMediaPrototypeForWindow(window);
          blockAutoplayAttribute(document, true);

          window.addEventListener('play', stopAutomaticPlayback, true);
          window.addEventListener('pointerdown', beginTrustedActivation, true);
          window.addEventListener('click', beginTrustedActivation, true);
          window.addEventListener('keydown', beginTrustedActivation, true);
        })();
    """.trimIndent()
}
