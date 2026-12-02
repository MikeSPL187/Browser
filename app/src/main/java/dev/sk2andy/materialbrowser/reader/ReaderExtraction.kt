package dev.sk2andy.materialbrowser.reader

import org.json.JSONArray
import org.json.JSONObject

object ReaderExtractionScript {
    val javascript: String = """
        (() => {
          const pageRoot = document.body;
          const visibleText = (pageRoot?.innerText || '')
            .replace(/[\u0000-\u001f\u007f]+/g, ' ')
            .replace(/\s+/g, ' ')
            .trim()
            .slice(0, 2000);
          const hasVisibleContent = (() => {
            if (!pageRoot) return false;
            if (visibleText) return true;
            return Array.from(
              pageRoot.querySelectorAll('img,svg,canvas,video,iframe,object,embed')
            ).some(node => {
              if (node.id === 'gt-nvframe' || node.closest('#gt-nvframe,[hidden],[aria-hidden="true"]')) return false;
              const style = getComputedStyle(node);
              if (style.display === 'none' || style.visibility === 'hidden' || style.opacity === '0' || style.contentVisibility === 'hidden') return false;
              const rect = node.getBoundingClientRect();
              return rect.width >= 32 && rect.height >= 32 && rect.width * rect.height >= 4096;
            });
          })();
          const clean = value => (value || '').replace(/[\u0000-\u001f\u007f]+/g, ' ').replace(/\s+/g, ' ').trim();
          const attr = (node, name) => (node?.getAttribute ? node.getAttribute(name) : node?.attributes?.[name]) || '';
          const hintOf = node => (attr(node, 'class') || node?.className || '') + ' ' + (node?.id || '');
          const negativeHint = /(comment|disqus|sidebar|widget|footer|header|nav|menu|breadcrumb|related|recommend|promo|sponsor|advert|banner|cookie|consent|share|social|popup|modal|newsletter|subscribe)/i;
          const positiveHint = /(article|story|content|entry|post|main|prose|markdown|body-text)/i;
          const safeHttpUrl = raw => {
            const trimmed = (raw || '').trim();
            if (!trimmed || trimmed.length > 2048 || /[\u0000-\u0020\u007f]/.test(trimmed)) return null;
            try {
              const parsed = new URL(trimmed, location.href);
              if ((parsed.protocol !== 'http:' && parsed.protocol !== 'https:') || parsed.username || parsed.password) return null;
              return parsed.href.slice(0, 2048);
            } catch {
              return /^https?:\/\/[^@\s]+$/i.test(trimmed) ? trimmed.slice(0, 2048) : null;
            }
          };
          const linkDensity = node => {
            const total = clean(node.textContent || '').length;
            if (!total) return 0;
            const linkLen = Array.from(node.querySelectorAll('a[href]')).reduce((sum, a) => sum + clean(a.textContent || '').length, 0);
            return linkLen / total;
          };
          const scoreNode = node => {
            const raw = clean(node.textContent || '');
            if (!raw) return 0;
            const tag = node.tagName.toUpperCase();
            const hint = hintOf(node);
            let score = raw.length + node.querySelectorAll('p').length * 40 + ((raw.match(/[,.;!?]/g) || []).length * 6);
            if (tag === 'ARTICLE') score *= 1.4;
            else if (tag === 'MAIN') score *= 1.25;
            else if (tag === 'SECTION') score *= 1.05;
            else if (tag === 'BODY') score *= 0.85;
            if (negativeHint.test(hint) && !positiveHint.test(hint)) score *= 0.12;
            else if (positiveHint.test(hint)) score *= 1.35;
            const density = linkDensity(node);
            if (density > 0.5) score *= 0.15;
            else if (density > 0.35) score *= 0.45;
            else if (density > 0.2) score *= 0.8;
            return score;
          };
          // Readability-style candidate scoring: pick the best article or content container while
          // penalizing comments, navigation, sidebars, footers, and high link density.
          const selectSource = () => {
            const articles = Array.from(document.querySelectorAll('article'));
            if (articles.length > 0) {
              return articles.reduce((best, node) => (!best || scoreNode(node) > scoreNode(best) ? node : best), null);
            }
            const main = document.querySelector('main');
            const candidates = Array.from(document.querySelectorAll('main,section,div')).filter(node => {
              const len = clean(node.textContent || '').length;
              if (len < 80) return false;
              const hint = hintOf(node);
              if (negativeHint.test(hint) && !positiveHint.test(hint)) return false;
              return node.tagName.toUpperCase() === 'MAIN' || positiveHint.test(hint) || node.querySelectorAll('p').length >= 2;
            });
            let best = null;
            let bestScore = 0;
            candidates.forEach(node => {
              const score = scoreNode(node);
              if (!best || score > bestScore || (best.contains(node) && score >= bestScore * 0.72)) {
                best = node;
                bestScore = score;
              }
            });
            return best || main || document.body;
          };
          const source = selectSource();
          if (!source) {
            return JSON.stringify({error: 'missing-root', hasVisibleContent, visibleText});
          }
          const root = source.cloneNode(true);
          root.querySelectorAll('script,style,noscript,template,iframe,object,embed,canvas,svg,form,input,button,nav,aside,footer,video,audio').forEach(node => node.remove());
          Array.from(root.querySelectorAll('div,section,ul,ol,header')).forEach(node => {
            if (!root.contains(node)) return;
            const hint = hintOf(node);
            if (negativeHint.test(hint) && !positiveHint.test(hint) && !node.querySelector('article,main')) {
              node.remove();
            }
          });
          // A detached clone has no layout, so its innerText is its textContent and «line 1<br>line 2»
          // would run together: a line break and the edge of a block become a space instead.
          const breaking = new Set([
            'BR', 'P', 'DIV', 'LI', 'UL', 'OL', 'DL', 'DT', 'DD', 'TR', 'TD', 'TH', 'TABLE', 'BLOCKQUOTE',
            'SECTION', 'HEADER', 'FIGURE', 'FIGCAPTION', 'PRE', 'H1', 'H2', 'H3', 'H4', 'H5', 'H6'
          ]);
          const textOf = node => {
            if (node.nodeType === 3) return node.textContent || '';
            if (node.nodeType !== 1) return '';
            const inner = Array.from(node.childNodes).map(textOf).join('');
            return breaking.has(node.tagName.toUpperCase()) ? ' ' + inner + ' ' : inner;
          };
          const extractInline = (node, limit) => {
            let out = '';
            let pendingSpace = false;
            const spans = [];
            const pushSpan = (start, end, style, url) => {
              if (start >= end || spans.length >= 200) return;
              const prev = spans[spans.length - 1];
              if (prev && prev.style === style && prev.url === url && prev.end === start) {
                prev.end = end;
              } else {
                const entry = {start, end, style};
                if (url) entry.url = url;
                spans.push(entry);
              }
            };
            const walk = (current, flags) => {
              if (out.length >= limit) return;
              if (current.nodeType === 3) {
                const raw = (current.textContent || '').replace(/[\u0000-\u001f\u007f]+/g, ' ');
                if (!raw) return;
                const startsSpace = /^\s/.test(raw);
                const endsSpace = /\s$/.test(raw);
                const collapsed = raw.replace(/\s+/g, ' ').trim();
                if (startsSpace && out.length > 0) pendingSpace = true;
                if (collapsed) {
                  if (pendingSpace && out.length > 0 && out.length < limit) {
                    out += ' ';
                    pendingSpace = false;
                  }
                  const start = out.length;
                  const piece = collapsed.slice(0, limit - out.length);
                  out += piece;
                  const end = out.length;
                  if (flags.bold) pushSpan(start, end, 'bold');
                  if (flags.italic) pushSpan(start, end, 'italic');
                  if (flags.code) pushSpan(start, end, 'code');
                  if (flags.link) pushSpan(start, end, 'link', flags.link);
                }
                if (endsSpace && out.length > 0) pendingSpace = true;
                return;
              }
              if (current.nodeType !== 1) return;
              const tag = current.tagName.toUpperCase();
              const isBreak = breaking.has(tag);
              if (isBreak && out.length > 0) pendingSpace = true;
              const nextFlags = {
                bold: flags.bold || tag === 'STRONG' || tag === 'B',
                italic: flags.italic || tag === 'EM' || tag === 'I',
                code: flags.code || tag === 'CODE',
                link: flags.link || (tag === 'A' ? safeHttpUrl(current.href || attr(current, 'href')) : null)
              };
              Array.from(current.childNodes).forEach(child => walk(child, nextFlags));
              if (isBreak && out.length > 0) pendingSpace = true;
            };
            walk(node, {bold: false, italic: false, code: false, link: null});
            return {text: out, spans};
          };
          const blocks = [];
          const consumedCaptions = new Set();
          let totalChars = 0;
          let totalLinks = 0;
          // Code, table rows, captions and definitions are blocks too, so a listing or a table is never
          // silently missing from the article.
          const blockSelector = 'h1,h2,h3,h4,h5,h6,p,blockquote,li,pre,figcaption,dt,dd,tr';
          // A block inside another block is already in that block's text. The exception is an item of a
          // list nested in a list item: the outer item drops its nested lists, so their items stand alone.
          const isOwnBlock = node => {
            const outer = node.parentElement?.closest(blockSelector);
            if (!outer || outer === root || !root.contains(outer)) return true;
            const list = node.parentElement.closest('ul,ol');
            return outer.tagName.toLowerCase() === 'li' && !!list && outer.contains(list) && isOwnBlock(outer);
          };
          const blockContent = node => {
            if (node.tagName.toLowerCase() !== 'li') return node;
            const item = node.cloneNode(true);
            item.querySelectorAll('ul,ol').forEach(list => list.remove());
            return item;
          };
          // A listing keeps its lines and indentation; only control characters go.
          const codeText = node => (node.textContent || '')
            .replace(/\r\n?/g, '\n')
            .replace(/[\u0000-\u0008\u000b-\u001f\u007f]+/g, ' ')
            .replace(/^\n+|\s+$/g, '');
          // A table row reads cell by cell.
          const rowText = node => Array.from(node.childNodes)
            .filter(cell => cell.nodeType === 1 && /^t[dh]$/i.test(cell.tagName))
            .map(cell => clean(textOf(cell)))
            .filter(Boolean)
            .join(' · ');
          // Sites that write paragraphs as bare divs: a div with text of its own and no block inside.
          const isTextDiv = node => !node.querySelector(blockSelector + ',figure,div');
          root.querySelectorAll(blockSelector + ',figure,div').forEach(node => {
            if (blocks.length >= 600 || totalChars >= 500000) return;
            const tag = node.tagName.toLowerCase();
            if (tag === 'figure') {
              const img = node.querySelector('img');
              const imageUrl = safeHttpUrl(img?.src) || safeHttpUrl(attr(img, 'src')) || safeHttpUrl(attr(img, 'data-src'));
              if (!imageUrl) return;
              const captionNode = node.querySelector('figcaption');
              const caption = captionNode ? clean(textOf(captionNode)).slice(0, 600) : '';
              const alt = clean(img?.alt || attr(img, 'alt')).slice(0, 600);
              if (captionNode) consumedCaptions.add(captionNode);
              const limit = Math.min(12000, 500000 - totalChars);
              const text = (caption || alt).slice(0, limit);
              const figureBlock = {kind: 'figure', level: 0, text, links: [], imageUrl};
              if (caption) figureBlock.imageCaption = caption;
              blocks.push(figureBlock);
              totalChars += text.length;
              return;
            }
            if (tag === 'figcaption' && consumedCaptions.has(node)) return;
            if (tag === 'div' && !isTextDiv(node)) return;
            if (!isOwnBlock(node)) return;
            const content = blockContent(node);
            const limit = Math.min(12000, 500000 - totalChars);
            let text = '';
            let spans = [];
            if (tag === 'pre') {
              text = codeText(content).slice(0, limit);
            } else if (tag === 'tr') {
              text = rowText(content).slice(0, limit);
            } else {
              const extracted = extractInline(content, limit);
              text = extracted.text;
              spans = extracted.spans;
            }
            if (!text || text.length < (tag === 'div' ? 40 : 2)) return;
            const kind = /^h[1-6]$/.test(tag) ? 'heading' : tag === 'blockquote' ? 'quote' :
              tag === 'li' ? 'listitem' : tag === 'pre' ? 'code' : 'paragraph';
            const links = Array.from(content.querySelectorAll('a[href]')).slice(0, Math.min(40, 500 - totalLinks)).map(anchor => ({
              label: clean(textOf(anchor)),
              url: anchor.href
            }));
            const block = {kind, level: kind === 'heading' ? Number(tag.substring(1)) : 0, text, links};
            if (spans.length > 0) block.spans = spans;
            blocks.push(block);
            totalChars += text.length;
            totalLinks += links.length;
          });
          const byline = (() => {
            const meta = clean(document.querySelector('meta[name="author"]')?.content) ||
              clean(document.querySelector('meta[property="article:author"]')?.content);
            if (meta) return meta.slice(0, 200);
            const rel = document.querySelector('a[rel="author"],span[rel="author"],p[rel="author"]');
            if (rel) return clean(textOf(rel)).slice(0, 200) || null;
            const candidate = Array.from(document.querySelectorAll('p,span,div,address')).find(node =>
              /(byline|author)/i.test(hintOf(node)) && clean(node.textContent || '').length > 0 && clean(node.textContent || '').length <= 200
            );
            return candidate ? clean(textOf(candidate)).slice(0, 200) || null : null;
          })();
          const lang = clean(
            attr(document.documentElement, 'lang') ||
              document.documentElement?.lang ||
              document.querySelector('meta[http-equiv="content-language"]')?.content
          ).slice(0, 35) || null;
          const payload = {
            title: clean(document.querySelector('meta[property="og:title"]')?.content) || clean(document.title),
            siteName: clean(document.querySelector('meta[property="og:site_name"]')?.content) || clean(location.hostname),
            sourceUrl: location.href,
            hasVisibleContent,
            visibleText,
            blocks
          };
          if (byline) payload.byline = byline;
          if (lang) payload.lang = lang;
          return JSON.stringify(payload);
        })()
    """.trimIndent()
}

object ReaderExtractionParser {
    fun parse(webViewResult: String?): ReaderExtractionResult {
        val jsonText = decodeJavascriptString(webViewResult)
            ?: return ReaderExtractionResult.Failure(ReaderExtractionFailure.InvalidResponse)
        return parseJson(jsonText)
    }

    internal fun parseJson(jsonText: String?): ReaderExtractionResult {
        val boundedJson = jsonText
            ?.takeIf { value -> value.length <= MAX_JSON_CHARS }
            ?: return ReaderExtractionResult.Failure(ReaderExtractionFailure.InvalidResponse)
        return runCatching {
            val root = JSONObject(boundedJson)
            if (root.has("error")) {
                return@runCatching ReaderExtractionResult.Failure(
                    ReaderExtractionFailure.EmptyArticle,
                )
            }
            val rawBlocks = root.optJSONArray("blocks") ?: JSONArray()
            val blocks = buildList {
                for (index in 0 until minOf(rawBlocks.length(), ReaderExtractionContract.MAX_BLOCKS)) {
                    val block = rawBlocks.optJSONObject(index) ?: continue
                    val rawLinks = block.optJSONArray("links") ?: JSONArray()
                    val links = buildList {
                        for (linkIndex in 0 until minOf(rawLinks.length(), 40)) {
                            val link = rawLinks.optJSONObject(linkIndex) ?: continue
                            add(
                                ReaderExtractionLink(
                                    label = link.optionalString("label"),
                                    url = link.optionalString("url"),
                                ),
                            )
                        }
                    }
                    val rawSpans = block.optJSONArray("spans") ?: JSONArray()
                    val spans = buildList {
                        for (spanIndex in 0 until minOf(rawSpans.length(), 200)) {
                            val span = rawSpans.optJSONObject(spanIndex) ?: continue
                            add(
                                ReaderExtractionSpan(
                                    start = span.optInt("start", -1),
                                    end = span.optInt("end", -1),
                                    style = span.optionalString("style"),
                                    url = span.optionalString("url"),
                                ),
                            )
                        }
                    }
                    add(
                        ReaderExtractionBlock(
                            kind = block.optionalString("kind"),
                            text = block.optionalString("text"),
                            level = block.optInt("level", 0),
                            links = links,
                            spans = spans,
                            imageUrl = block.optionalString("imageUrl"),
                            imageCaption = block.optionalString("imageCaption"),
                        ),
                    )
                }
            }
            ReaderExtractionContract.sanitize(
                ReaderExtractionPayload(
                    title = root.optionalString("title"),
                    sourceUrl = root.optionalString("sourceUrl"),
                    siteName = root.optionalString("siteName"),
                    blocks = blocks,
                    byline = root.optionalString("byline"),
                    lang = root.optionalString("lang"),
                ),
            )
        }.getOrElse {
            ReaderExtractionResult.Failure(ReaderExtractionFailure.InvalidResponse)
        }
    }

    /**
     * Decodes the JSON-encoded string that `WebView.evaluateJavascript` hands back for
     * [ReaderExtractionScript] into the raw JSON object text that [parseJson] reads.
     */
    fun decodeJavascriptString(result: String?): String? {
        val value = result?.takeIf { it != "null" && it.length <= MAX_JSON_CHARS } ?: return null
        return runCatching { JSONArray("[$value]").getString(0) }.getOrNull()
    }

    private fun JSONObject.optionalString(key: String): String? =
        if (has(key) && !isNull(key)) optString(key) else null

    private const val MAX_JSON_CHARS = 2_000_000
}
