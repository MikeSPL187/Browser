package dev.sk2andy.materialbrowser.blocking

internal object ForcedPageZoomScript {
    fun create(forcedHosts: Collection<String>): String {
        val hosts = forcedHosts.asSequence()
            .mapNotNull(SiteExceptionRules::normalizedException)
            .distinct()
            .sorted()
            .toList()
        if (hosts.isEmpty()) return ""
        val encodedHosts = hosts.joinToString(prefix = "[", postfix = "]") { host ->
            "\"$host\""
        }
        return """
            (() => {
              if (window.top !== window) return;
              const forcedHosts = $encodedHosts;
              const host = location.hostname.toLowerCase().replace(/^\.+|\.+${'$'}/g, '');
              if (!forcedHosts.includes(host)) return;

              let observer = null;
              let observedHead = null;
              let headObserver = null;
              let applying = false;
              let startListener = null;
              const forceViewport = () => {
                if (applying) return;
                applying = true;
                document.querySelectorAll('meta[name]').forEach(viewport => {
                  if (viewport.getAttribute('name')?.toLowerCase() !== 'viewport') return;
                  const directives = (viewport.getAttribute('content') || '')
                    .replace(/\s*=\s*/g, '=')
                    .split(/[,;\s]+/)
                    .map(directive => directive.trim())
                    .filter(Boolean)
                    .filter(directive => {
                      const key = directive.split('=', 1)[0].toLowerCase();
                      return !['user-scalable', 'minimum-scale', 'maximum-scale'].includes(key);
                    });
                  directives.push('user-scalable=yes', 'maximum-scale=10');
                  const content = directives.join(', ');
                  if (viewport.getAttribute('content') !== content) {
                    viewport.setAttribute('content', content);
                  }
                });
                applying = false;
              };
              const attachHeadObserver = () => {
                const head = document.head;
                if (!head) {
                  if (observer) {
                    observer.disconnect();
                    observer = null;
                    observedHead = null;
                  }
                  return false;
                }
                if (observedHead === head) return true;
                if (observer) observer.disconnect();
                observedHead = head;
                observer = new MutationObserver(forceViewport);
                observer.observe(head, {
                  childList: true,
                  attributes: true,
                  attributeFilter: ['name', 'content'],
                  subtree: true
                });
                forceViewport();
                return true;
              };
              const start = () => {
                startListener = null;
                if (!document.documentElement) return;
                if (!headObserver) {
                  headObserver = new MutationObserver(() => {
                    if (!attachHeadObserver()) {
                      forceViewport();
                    }
                  });
                  headObserver.observe(document.documentElement, {
                    childList: true,
                    subtree: false
                  });
                }
                if (!attachHeadObserver()) {
                  forceViewport();
                }
              };
              if (document.documentElement) start();
              else {
                startListener = start;
                document.addEventListener('readystatechange', startListener, { once: true });
              }
            })();
        """.trimIndent()
    }
}
