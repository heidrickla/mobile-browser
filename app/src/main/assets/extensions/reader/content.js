/*
 * Reader extraction content script.
 *
 * Runs in the page, reports to the native side over a WebExtension port.
 *
 * The extraction chain, cheapest and most reliable first:
 *
 *   0. Access declaration — schema.org isAccessibleForFree. Not extraction;
 *      it tells us whether extraction can possibly work, so failures are
 *      explicable rather than mysterious.
 *   1. JSON-LD articleBody
 *   2. Framework hydration payload (__NEXT_DATA__, __NUXT__, Apollo)
 *   3. Mozilla Readability, if vendored
 *   4. Text-density heuristic
 *
 * Everything here reads what the server already sent to this device. Nothing
 * re-requests content, spoofs a user agent, or manipulates access counters.
 */
(() => {
  "use strict";

  // Content scripts cannot open a native port themselves; background.js
  // holds it and relays both directions. See background.js for why.
  const BACKGROUND_PORT_NAME = "reader";
  const MIN_ARTICLE_CHARS = 500;

  let port = null;

  // ------------------------------------------------------------------ helpers

  const clean = (s) => (typeof s === "string" ? s.replace(/\s+/g, " ").trim() : "");

  function metaContent(names) {
    for (const name of names) {
      const el =
        document.querySelector(`meta[property="${name}"]`) ||
        document.querySelector(`meta[name="${name}"]`);
      const v = el && el.getAttribute("content");
      if (v && v.trim()) return v.trim();
    }
    return null;
  }

  function pageTitle() {
    return (
      metaContent(["og:title", "twitter:title"]) ||
      clean(document.querySelector("h1")?.textContent) ||
      clean(document.title) ||
      "Untitled"
    );
  }

  function pageByline() {
    return (
      metaContent(["author", "article:author", "parsely-author"]) ||
      clean(document.querySelector('[rel="author"], .byline, [itemprop="author"]')?.textContent) ||
      null
    );
  }

  function pageMeta() {
    return {
      title: pageTitle(),
      byline: pageByline(),
      siteName: metaContent(["og:site_name"]) || location.hostname,
      publishedTime: metaContent([
        "article:published_time",
        "datePublished",
        "parsely-pub-date",
      ]),
    };
  }

  /**
   * Strips anything executable or remote-loading before the HTML crosses into
   * the reader document. Reader mode must not re-run the page's scripts — that
   * would defeat the entire point of the JS policy.
   */
  function sanitize(html) {
    const doc = document.implementation.createHTMLDocument("");
    const root = doc.createElement("div");
    root.innerHTML = html;

    root
      .querySelectorAll(
        "script, style, iframe, object, embed, form, input, button, noscript, link, svg use"
      )
      .forEach((el) => el.remove());

    root.querySelectorAll("*").forEach((el) => {
      for (const attr of Array.from(el.attributes)) {
        const name = attr.name.toLowerCase();
        const value = attr.value || "";
        const isUnsafeUrl =
          (name === "href" || name === "src") &&
          /^\s*(javascript|data|vbscript):/i.test(value);
        if (name.startsWith("on") || isUnsafeUrl) {
          el.removeAttribute(attr.name);
        }
      }
    });

    // Resolve relative media against the page so images survive the move into
    // an in-memory document with no base URL.
    root.querySelectorAll("img[src], a[href]").forEach((el) => {
      const attr = el.tagName === "IMG" ? "src" : "href";
      const raw = el.getAttribute(attr);
      if (!raw) return;
      try {
        el.setAttribute(attr, new URL(raw, document.baseURI).href);
      } catch (_) {
        el.removeAttribute(attr);
      }
    });

    return root.innerHTML;
  }

  function paragraphsToHtml(text) {
    return clean(text)
      .split(/\n{2,}|(?<=\.)\s{2,}/)
      .map((p) => p.trim())
      .filter((p) => p.length > 0)
      .map((p) => `<p>${p.replace(/[<>&]/g, (c) => ({ "<": "&lt;", ">": "&gt;", "&": "&amp;" })[c])}</p>`)
      .join("\n");
  }

  // ------------------------------------------------- step 0: access declaration

  function forEachJsonLdNode(visit) {
    const blocks = document.querySelectorAll('script[type="application/ld+json"]');
    for (const block of blocks) {
      let parsed;
      try {
        parsed = JSON.parse(block.textContent);
      } catch (_) {
        continue;
      }
      const queue = Array.isArray(parsed) ? [...parsed] : [parsed];
      while (queue.length) {
        const node = queue.shift();
        if (!node || typeof node !== "object") continue;
        if (Array.isArray(node["@graph"])) queue.push(...node["@graph"]);
        visit(node);
      }
    }
  }

  /**
   * schema.org lets a publisher declare gating with `isAccessibleForFree: false`
   * plus a `hasPart` entry whose cssSelector marks the free portion. Google
   * requires this markup so gated pages can be indexed without it counting as
   * cloaking — which means publishers who gate at the server say so, in machine
   * readable form, right in the page.
   *
   * We read that declaration and report it. A page marked not-free with no
   * articleBody was never sent to this device, and no amount of client-side
   * work changes that. Saying so beats a silent empty reader view.
   */
  function readAccessDeclaration() {
    let declared = null;
    forEachJsonLdNode((node) => {
      if (declared) return;
      if (!("isAccessibleForFree" in node)) return;
      const raw = node.isAccessibleForFree;
      const free = raw === true || raw === "True" || raw === "true";
      if (free) return;
      declared = {
        gated: true,
        publisher: clean(
          typeof node.publisher === "object" ? node.publisher?.name : node.publisher
        ) || location.hostname,
      };
    });
    return declared;
  }

  // -------------------------------------------------------- step 1: JSON-LD

  const ARTICLE_TYPES = new Set([
    "Article",
    "NewsArticle",
    "ReportageNewsArticle",
    "BlogPosting",
    "TechArticle",
    "ScholarlyArticle",
    "AnalysisNewsArticle",
    "BackgroundNewsArticle",
    "OpinionNewsArticle",
    "ReviewNewsArticle",
  ]);

  function fromJsonLd() {
    let best = null;
    forEachJsonLdNode((node) => {
      const types = [].concat(node["@type"] || []);
      if (!types.some((t) => ARTICLE_TYPES.has(t))) return;
      const body = node.articleBody;
      if (typeof body !== "string" || body.length < MIN_ARTICLE_CHARS) return;
      if (!best || body.length > best.length) best = body;
    });
    if (!best) return null;
    return { contentHtml: paragraphsToHtml(best), textLength: best.length, source: "JSON_LD" };
  }

  // ------------------------------------------------------ step 2: hydration

  const BODY_KEYS = /^(articleBody|body|bodyHtml|content|contentHtml|text|richText)$/i;

  /** Depth-limited walk for the longest plausible body string in a JSON blob. */
  function deepFindBody(root, maxDepth = 12) {
    let best = "";
    const seen = new Set();
    const stack = [[root, 0]];

    while (stack.length) {
      const [node, depth] = stack.pop();
      if (!node || depth > maxDepth) continue;
      if (typeof node === "object") {
        if (seen.has(node)) continue;
        seen.add(node);
        for (const [key, value] of Object.entries(node)) {
          if (typeof value === "string") {
            if (BODY_KEYS.test(key) && value.length > best.length) best = value;
          } else if (value && typeof value === "object") {
            stack.push([value, depth + 1]);
          }
        }
      }
    }
    return best.length >= MIN_ARTICLE_CHARS ? best : null;
  }

  function fromHydration() {
    const candidates = [];

    const nextData = document.getElementById("__NEXT_DATA__");
    if (nextData) {
      try {
        candidates.push(JSON.parse(nextData.textContent));
      } catch (_) {}
    }
    for (const key of ["__NUXT__", "__APOLLO_STATE__", "__INITIAL_STATE__", "__DATA__"]) {
      try {
        if (window[key]) candidates.push(window[key]);
      } catch (_) {}
    }

    for (const candidate of candidates) {
      const body = deepFindBody(candidate);
      if (!body) continue;
      const looksLikeHtml = /<\/?(p|div|section|h[1-6])\b/i.test(body);
      return {
        contentHtml: looksLikeHtml ? sanitize(body) : paragraphsToHtml(body),
        textLength: body.length,
        source: "HYDRATION",
      };
    }
    return null;
  }

  // ----------------------------------------------------- step 3: Readability

  function fromReadability() {
    // Content scripts run in a sandbox whose top-level declarations land on the
    // sandbox global, not on `window` (which is the page's window). So check the
    // bare identifier first; `typeof` on an undeclared name is safe.
    const Impl =
      typeof Readability === "function"
        ? Readability
        : typeof window !== "undefined" && typeof window.Readability === "function"
          ? window.Readability
          : null;
    if (!Impl) return null;
    try {
      const clone = document.cloneNode(true);
      const parsed = new Impl(clone).parse();
      if (!parsed || !parsed.content) return null;
      const length = parsed.textContent ? parsed.textContent.length : 0;
      if (length < MIN_ARTICLE_CHARS) return null;
      return {
        contentHtml: sanitize(parsed.content),
        textLength: length,
        source: "READABILITY",
        title: clean(parsed.title) || undefined,
        byline: clean(parsed.byline) || undefined,
      };
    } catch (_) {
      return null;
    }
  }

  // ------------------------------------------------------ step 4: heuristic

  const NEGATIVE = /(comment|share|footer|header|nav|sidebar|promo|related|newsletter|subscribe|paywall|ad-|advert|social)/i;

  /**
   * Scores block containers by paragraph text volume, penalising link-heavy and
   * boilerplate-named nodes. A small stand-in for Readability, good enough for
   * conventionally structured articles.
   */
  function fromHeuristic() {
    const candidates = document.querySelectorAll(
      "article, main, [role=main], [itemprop=articleBody], .article-body, .post-content, div, section"
    );
    let best = null;
    let bestScore = 0;

    for (const el of candidates) {
      const idClass = `${el.id} ${el.className}`;
      if (typeof idClass === "string" && NEGATIVE.test(idClass)) continue;

      const paragraphs = el.querySelectorAll(":scope > p, :scope > div > p");
      if (paragraphs.length < 3) continue;

      let textLength = 0;
      for (const p of paragraphs) textLength += clean(p.textContent).length;
      if (textLength < MIN_ARTICLE_CHARS) continue;

      const linkChars = Array.from(el.querySelectorAll("a")).reduce(
        (sum, a) => sum + clean(a.textContent).length,
        0
      );
      const density = linkChars / Math.max(textLength, 1);
      if (density > 0.35) continue;

      const score = textLength * (1 - density) * (el.tagName === "ARTICLE" ? 1.5 : 1);
      if (score > bestScore) {
        bestScore = score;
        best = { el, textLength };
      }
    }

    if (!best) return null;
    return {
      contentHtml: sanitize(best.el.innerHTML),
      textLength: best.textLength,
      source: "HEURISTIC",
    };
  }

  // ------------------------------------------------------------ orchestration

  function extract() {
    const gate = readAccessDeclaration();

    for (const step of [fromJsonLd, fromHydration, fromReadability, fromHeuristic]) {
      const result = step();
      if (result) {
        const meta = pageMeta();
        return {
          type: "article",
          title: result.title || meta.title,
          byline: result.byline || meta.byline,
          siteName: meta.siteName,
          publishedTime: meta.publishedTime,
          contentHtml: result.contentHtml,
          textLength: result.textLength,
          source: result.source,
        };
      }
    }

    if (gate) {
      return {
        type: "error",
        gated: true,
        message:
          `${gate.publisher} marks this page as subscriber-only and did not send the ` +
          `article text to this device. There is nothing on this page to extract.`,
      };
    }
    return { type: "error", message: "No article content found on this page." };
  }

  /** Cheap check for the reader affordance; must not be expensive, runs on load. */
  function probe() {
    let estimated = 0;
    const paragraphs = document.querySelectorAll("p");
    for (const p of paragraphs) estimated += clean(p.textContent).length;

    const hasArticleMarkup = !!document.querySelector(
      "article, [itemprop=articleBody], [property='og:type'][content='article']"
    );
    const declaredArticle = metaContent(["og:type"]) === "article";

    return {
      type: "probe",
      readerable:
        estimated >= MIN_ARTICLE_CHARS &&
        (hasArticleMarkup || declaredArticle || paragraphs.length >= 5),
      estimatedLength: estimated,
    };
  }

  /**
   * Reverts scroll locks and removes fixed-position interstitials.
   *
   * This is rendering control over a document already in the DOM — the same
   * thing an element zapper or Reader View does. It does not fetch or unlock
   * anything the server withheld.
   */
  function cleanup() {
    for (const el of [document.documentElement, document.body]) {
      if (!el) continue;
      el.style.setProperty("overflow", "auto", "important");
      el.style.setProperty("position", "static", "important");
      el.style.setProperty("height", "auto", "important");
      el.classList.remove("noscroll", "no-scroll", "modal-open", "overflow-hidden");
    }

    const viewportH = window.innerHeight;
    for (const el of document.querySelectorAll("body *")) {
      const cs = getComputedStyle(el);
      if (cs.position !== "fixed" && cs.position !== "sticky") continue;
      const z = parseInt(cs.zIndex, 10) || 0;
      const rect = el.getBoundingClientRect();
      const coversViewport = rect.height > viewportH * 0.5 && rect.width > window.innerWidth * 0.5;
      if (z >= 100 || coversViewport) el.style.setProperty("display", "none", "important");
    }
    return { type: "probe", ...probe(), cleaned: true };
  }

  // ------------------------------------------------------------------ wiring

  function connect() {
    try {
      port = browser.runtime.connect({ name: BACKGROUND_PORT_NAME });
    } catch (e) {
      return;
    }

    port.onMessage.addListener((message) => {
      try {
        switch (message && message.command) {
          case "extract":
            port.postMessage(extract());
            break;
          case "cleanup":
            port.postMessage(cleanup());
            break;
          case "probe":
            port.postMessage(probe());
            break;
        }
      } catch (e) {
        port.postMessage({ type: "error", message: String(e && e.message) });
      }
    });

    const sendProbe = () => {
      try {
        port.postMessage(probe());
      } catch (_) {}
    };

    sendProbe();
    // Re-probe once after hydration settles, for client-rendered articles.
    setTimeout(sendProbe, 1200);
  }

  connect();
})();
