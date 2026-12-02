import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import vm from "node:vm";

const read = (path) => readFileSync(new URL(`../${path}`, import.meta.url), "utf8");

const geckoExtractor = read("app/src/gecko/assets/candy_privacy/content.js")
  .split("function extractCandyReaderPayload() {")[1]
  .split("\nbrowser.runtime.onMessage.addListener(")[0];
const webViewExtractor = read("app/src/main/java/dev/sk2andy/materialbrowser/reader/ReaderExtraction.kt")
  .split('val javascript: String = """')[1]
  .split('""".trimIndent()')[0];

/** Matches the selector lists the extractors use: tags, tag[attr], tag[attr="value"], #id. */
function matches(element, selectorList) {
  return selectorList.split(",").map((part) => part.trim()).some((selector) => {
    if (selector.startsWith("#")) return element.attributes.id === selector.slice(1);
    const match = /^([a-z0-9]*)(?:\[([a-z-]+)(?:="([^"]*)")?\])?$/i.exec(selector);
    if (!match) throw new Error(`Unsupported selector ${selector}`);
    const [, tag, attribute, value] = match;
    if (tag && element.tagName !== tag.toUpperCase()) return false;
    if (!attribute) return true;
    if (!(attribute in element.attributes)) return false;
    return value === undefined || element.attributes[attribute] === value;
  });
}

class FakeText {
  constructor(text) {
    this.text = text;
    this.parentElement = null;
  }

  get nodeType() {
    return 3;
  }

  get textContent() {
    return this.text;
  }

  cloneNode() {
    return new FakeText(this.text);
  }
}

class FakeElement {
  constructor(tag, attributes = {}, children = []) {
    this.tagName = tag.toUpperCase();
    this.attributes = attributes;
    this.parentElement = null;
    this.childNodes = [];
    children.forEach((child) => this.append(typeof child === "string" ? new FakeText(child) : child));
  }

  append(child) {
    child.parentElement = this;
    this.childNodes.push(child);
  }

  get nodeType() {
    return 1;
  }

  get id() {
    return this.attributes.id || "";
  }

  get className() {
    return this.attributes.class || "";
  }

  get href() {
    return this.attributes.href || "";
  }

  get src() {
    return this.attributes.src || "";
  }

  get alt() {
    return this.attributes.alt || "";
  }

  get lang() {
    return this.attributes.lang || "";
  }

  getAttribute(name) {
    return name in this.attributes ? this.attributes[name] : null;
  }

  get content() {
    return this.attributes.content;
  }

  get textContent() {
    return this.childNodes.map((child) => child.textContent).join("");
  }

  // Detached clones have no layout, so innerText falls back to the text like textContent.
  get innerText() {
    return this.textContent;
  }

  get descendants() {
    return this.childNodes.filter((child) => child instanceof FakeElement)
      .flatMap((child) => [child, ...child.descendants]);
  }

  querySelectorAll(selector) {
    return this.descendants.filter((element) => matches(element, selector));
  }

  querySelector(selector) {
    return this.querySelectorAll(selector)[0] || null;
  }

  closest(selector) {
    for (let element = this; element; element = element.parentElement) {
      if (matches(element, selector)) return element;
    }
    return null;
  }

  contains(node) {
    for (let current = node; current; current = current.parentElement) {
      if (current === this) return true;
    }
    return false;
  }

  cloneNode(deep) {
    return new FakeElement(
      this.tagName,
      { ...this.attributes },
      deep ? this.childNodes.map((child) => child.cloneNode(true)) : [],
    );
  }

  remove() {
    if (!this.parentElement) return;
    this.parentElement.childNodes = this.parentElement.childNodes.filter((child) => child !== this);
    this.parentElement = null;
  }
}

const h = (tag, attributes, ...children) => new FakeElement(tag, attributes, children);

function pageContext(...content) {
  let htmlAttrs = {};
  let headNodes = [];
  let bodyNodes = content;
  if (content.length === 1 && content[0]?.__pageConfig) {
    htmlAttrs = content[0].htmlAttrs || {};
    headNodes = content[0].head || [];
    bodyNodes = content[0].body || [];
  }
  const head = h("head", {}, ...headNodes);
  const body = h("body", {}, ...bodyNodes);
  const html = h("html", htmlAttrs, head, body);
  const document = {
    documentElement: html,
    body,
    title: "Nested article",
    querySelector: (selector) => html.querySelector(selector),
    querySelectorAll: (selector) => html.querySelectorAll(selector),
  };
  return vm.createContext({
    document,
    location: { href: "https://news.example/nested", hostname: "news.example" },
    getComputedStyle: () => ({}),
    URL,
  });
}

function extractWithGecko(...content) {
  const context = pageContext(...content);
  vm.runInContext(`function extractCandyReaderPayload() {${geckoExtractor}`, context);
  return vm.runInContext("extractCandyReaderPayload()", context);
}

function extractWithWebView(...content) {
  return JSON.parse(vm.runInContext(webViewExtractor, pageContext(...content)));
}

const nestedArticle = () => h(
  "article",
  {},
  h("h1", {}, "Nested blocks"),
  h("p", {}, "An opening paragraph that sets the scene."),
  h("blockquote", {}, h("p", {}, "A quoted paragraph that must appear once.")),
  h(
    "ul",
    {},
    h(
      "li",
      {},
      "Outer item",
      h("ul", {}, h("li", {}, "Inner item with ", h("a", { href: "https://docs.example/inner" }, "a link"))),
    ),
    h("li", {}, h("p", {}, "Item with a paragraph")),
  ),
);

const expectedBlocks = [
  { kind: "heading", level: 1, text: "Nested blocks", links: [] },
  { kind: "paragraph", level: 0, text: "An opening paragraph that sets the scene.", links: [] },
  { kind: "quote", level: 0, text: "A quoted paragraph that must appear once.", links: [] },
  { kind: "listitem", level: 0, text: "Outer item", links: [] },
  {
    kind: "listitem",
    level: 0,
    text: "Inner item with a link",
    links: [{ label: "a link", url: "https://docs.example/inner" }],
    spans: [{ start: 16, end: 22, style: "link", url: "https://docs.example/inner" }],
  },
  { kind: "listitem", level: 0, text: "Item with a paragraph", links: [] },
];

for (const [engine, extract] of [["Gecko", extractWithGecko], ["System WebView", extractWithWebView]]) {
  test(`${engine} reader extraction emits nested quotes and list items once`, () => {
    const payload = extract(nestedArticle());

    assert.equal(payload.title, "Nested article");
    assert.deepEqual(JSON.parse(JSON.stringify(payload.blocks)), expectedBlocks);
  });

  test(`${engine} reader extraction skips blocks inside a quote, even in a nested list`, () => {
    const article = h(
      "article",
      {},
      h(
        "blockquote",
        {},
        h("ul", {}, h("li", {}, "Quoted outer", h("ol", {}, h("li", {}, "Quoted inner")))),
      ),
    );

    assert.deepEqual(
      JSON.parse(JSON.stringify(extract(article).blocks)),
      [{ kind: "quote", level: 0, text: "Quoted outer Quoted inner", links: [] }],
    );
  });

  test(`${engine} reader extraction keeps a space where the page breaks a line or a block`, () => {
    const article = h(
      "article",
      {},
      h("p", {}, "Line one", h("br", {}), "line two"),
      h("blockquote", {}, h("div", {}, "First verse"), h("div", {}, "second verse")),
    );

    assert.deepEqual(
      JSON.parse(JSON.stringify(extract(article).blocks.map((block) => block.text))),
      ["Line one line two", "First verse second verse"],
    );
  });

  test(`${engine} reader extraction keeps code, tables, captions, definitions and bare text divs`, () => {
    const article = h(
      "article",
      {},
      h("p", {}, "A short intro."),
      h("pre", {}, h("code", {}, "fun main() {\n    println(1)\n}\n")),
      h(
        "table",
        {},
        h("tr", {}, h("th", {}, "Route"), h("th", {}, "Length")),
        h("tr", {}, h("td", {}, "Grotto"), h("td", {}, h("p", {}, "4 km"))),
      ),
      h("figure", {}, h("figcaption", {}, "The grotto in February")),
      h("dl", {}, h("dt", {}, "Ice"), h("dd", {}, "Strong by mid-February")),
      h("div", {}, "A paragraph written as a bare div, long enough to be the story's own text."),
      h("div", {}, "Share"),
      h("div", {}, h("p", {}, "A paragraph inside a wrapper div is read once.")),
    );

    assert.deepEqual(
      JSON.parse(JSON.stringify(extract(article).blocks.map((block) => [block.kind, block.text]))),
      [
        ["paragraph", "A short intro."],
        ["code", "fun main() {\n    println(1)\n}"],
        ["paragraph", "Route · Length"],
        ["paragraph", "Grotto · 4 km"],
        ["paragraph", "The grotto in February"],
        ["paragraph", "Ice"],
        ["paragraph", "Strong by mid-February"],
        ["paragraph", "A paragraph written as a bare div, long enough to be the story's own text."],
        ["paragraph", "A paragraph inside a wrapper div is read once."],
      ],
    );
  });

  test(`${engine} reader extraction reads the longest article, not a teaser before it`, () => {
    const teaser = h("article", {}, h("p", {}, "A teaser card for another story."));
    const story = h(
      "article",
      {},
      h("p", {}, "The story itself, with more text than any teaser on the page around it."),
    );

    assert.deepEqual(
      JSON.parse(JSON.stringify(extract(teaser, story).blocks.map((block) => block.text))),
      ["The story itself, with more text than any teaser on the page around it."],
    );
  });

  test(`${engine} reader extraction penalizes comments, sidebars and link-heavy navs`, () => {
    const linkList = h(
      "div",
      { class: "sidebar-related" },
      h("p", {}, h("a", { href: "https://news.example/1" }, "Trending one with lots of anchor text")),
      h("p", {}, h("a", { href: "https://news.example/2" }, "Trending two with lots of anchor text")),
      h("p", {}, h("a", { href: "https://news.example/3" }, "Trending three with lots of anchor text")),
    );
    const story = h(
      "div",
      { class: "article-content" },
      h("p", {}, "First real paragraph of the story, rich in prose, punctuation, and meaning."),
      h("p", {}, "Second real paragraph continuing the report without boilerplate noise."),
      h("div", { id: "comments" }, h("p", {}, "User comment that should be stripped out.")),
    );

    const payload = extract(linkList, story);
    assert.deepEqual(
      JSON.parse(JSON.stringify(payload.blocks.map((block) => block.text))),
      [
        "First real paragraph of the story, rich in prose, punctuation, and meaning.",
        "Second real paragraph continuing the report without boilerplate noise.",
      ],
    );
  });

  test(`${engine} reader extraction emits structured inline spans, figures, byline and lang without innerHTML`, () => {
    const page = {
      __pageConfig: true,
      htmlAttrs: { lang: "en-US" },
      head: [h("meta", { name: "author", content: "Ada Lovelace" })],
      body: [
        h(
          "article",
          {},
          h(
            "p",
            {},
            "Use ",
            h("strong", {}, "bold"),
            ", ",
            h("em", {}, "italic"),
            ", ",
            h("code", {}, "val x = 1"),
            ", and ",
            h("a", { href: "https://docs.example/spec" }, "the spec"),
            " plus ",
            h("a", { href: "javascript:alert(1)" }, "ignored"),
            ".",
          ),
          h(
            "figure",
            {},
            h("img", { src: "https://cdn.example/photo.jpg", alt: "Mountain ridge" }),
            h("figcaption", {}, "Morning fog over the ridge"),
          ),
          h(
            "figure",
            {},
            h("img", { src: "javascript:alert(2)", alt: "Bad" }),
          ),
        ),
      ],
    };

    const payload = extract(page);
    assert.equal(payload.byline, "Ada Lovelace");
    assert.equal(payload.lang, "en-US");
    assert.equal(payload.blocks.length, 2);

    const para = JSON.parse(JSON.stringify(payload.blocks[0]));
    assert.equal(para.text, "Use bold, italic, val x = 1, and the spec plus ignored.");
    assert.deepEqual(para.spans, [
      { start: 4, end: 8, style: "bold" },
      { start: 10, end: 16, style: "italic" },
      { start: 18, end: 27, style: "code" },
      { start: 33, end: 41, style: "link", url: "https://docs.example/spec" },
    ]);

    const fig = JSON.parse(JSON.stringify(payload.blocks[1]));
    assert.deepEqual(fig, {
      kind: "figure",
      level: 0,
      text: "Morning fog over the ridge",
      links: [],
      imageUrl: "https://cdn.example/photo.jpg",
      imageCaption: "Morning fog over the ridge",
    });
  });

  test(`${engine} reader extraction falls back to data-src for lazy-loaded placeholder images`, () => {
    const article = h(
      "article",
      {},
      h("p", {}, "Lead paragraph describing the photo below in enough detail to stand as the story."),
      h(
        "figure",
        {},
        h("img", {
          src: "data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///ywAAAAAAQABAAACAUwAOw==",
          "data-src": "https://cdn.example/lazy-photo.webp",
          alt: "Glacier valley",
        }),
        h("figcaption", {}, "Afternoon light in the valley"),
      ),
    );

    const payload = extract(article);
    const fig = JSON.parse(JSON.stringify(payload.blocks[1]));
    assert.deepEqual(fig, {
      kind: "figure",
      level: 0,
      text: "Afternoon light in the valley",
      links: [],
      imageUrl: "https://cdn.example/lazy-photo.webp",
      imageCaption: "Afternoon light in the valley",
    });
  });
}
