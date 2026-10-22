package dev.lewis.mobilebrowser.reader

/** Typeface and size preferences for the reader document. */
data class ReaderTheme(
    val fontScale: Float = 1.0f,
    val serif: Boolean = true,
    val dark: Boolean = true,
)

/**
 * Builds the standalone reader document.
 *
 * The output is loaded via `GeckoSession.Loader().data(...)`, so it carries no
 * origin and no network access. Combined with the sanitiser in content.js, that
 * makes reader mode a genuinely inert render of already-fetched text.
 */
object ReaderRenderer {

    fun render(article: ReaderArticle, theme: ReaderTheme = ReaderTheme()): String {
        val family = if (theme.serif) {
            "Georgia, 'Times New Roman', serif"
        } else {
            "-apple-system, 'Roboto', system-ui, sans-serif"
        }
        val base = (18 * theme.fontScale).toInt()

        val meta = buildList {
            article.byline?.let { add(escape(it)) }
            article.siteName?.let { add(escape(it)) }
            article.publishedTime?.let { add(escape(it.take(10))) }
        }.joinToString(" · ")

        return """
<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src http: https:; style-src 'unsafe-inline'">
<meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">
<title>${escape(article.title)}</title>
<style>
  :root {
    color-scheme: ${if (theme.dark) "dark" else "light"};
    --bg: ${if (theme.dark) "#16161a" else "#fbfbf9"};
    --fg: ${if (theme.dark) "#e4e4e7" else "#1c1c1e"};
    --muted: ${if (theme.dark) "#8f8f99" else "#6b6b70"};
    --rule: ${if (theme.dark) "#2c2c32" else "#e2e2dd"};
    --accent: ${if (theme.dark) "#7aa2f7" else "#2d5fd0"};
  }
  * { box-sizing: border-box; }
  body {
    margin: 0;
    padding: 24px 20px 96px;
    background: var(--bg);
    color: var(--fg);
    font-family: $family;
    font-size: ${base}px;
    line-height: 1.65;
    -webkit-text-size-adjust: 100%;
    overflow-wrap: break-word;
  }
  main { max-width: 42em; margin: 0 auto; }
  h1 {
    font-size: ${(base * 1.7).toInt()}px;
    line-height: 1.2;
    letter-spacing: -0.015em;
    margin: 0 0 12px;
  }
  .meta {
    color: var(--muted);
    font-size: ${(base * 0.78).toInt()}px;
    font-family: -apple-system, system-ui, sans-serif;
    letter-spacing: 0.02em;
    padding-bottom: 20px;
    margin-bottom: 28px;
    border-bottom: 1px solid var(--rule);
  }
  p { margin: 0 0 1.25em; }
  h2, h3 { line-height: 1.3; margin: 1.8em 0 0.6em; }
  a { color: var(--accent); text-decoration-thickness: 1px; text-underline-offset: 2px; }
  img { max-width: 100%; height: auto; border-radius: 6px; margin: 1.5em 0; display: block; }
  figure { margin: 1.5em 0; }
  figcaption { color: var(--muted); font-size: ${(base * 0.8).toInt()}px; margin-top: 0.5em; }
  blockquote {
    margin: 1.5em 0;
    padding-left: 1.1em;
    border-left: 3px solid var(--rule);
    color: var(--muted);
  }
  pre, code { font-family: ui-monospace, 'SF Mono', Menlo, monospace; font-size: 0.88em; }
  pre { overflow-x: auto; padding: 14px; background: var(--rule); border-radius: 6px; }
  table { width: 100%; border-collapse: collapse; display: block; overflow-x: auto; }
  td, th { border: 1px solid var(--rule); padding: 8px; text-align: left; }
  .source {
    margin-top: 48px; padding-top: 16px;
    border-top: 1px solid var(--rule);
    color: var(--muted);
    font-family: -apple-system, system-ui, sans-serif;
    font-size: ${(base * 0.72).toInt()}px;
  }
</style>
</head>
<body>
<main>
  <h1>${escape(article.title)}</h1>
  ${if (meta.isNotEmpty()) "<div class=\"meta\">$meta</div>" else ""}
  ${article.contentHtml}
  <div class="source">
    Extracted via ${article.source.name.lowercase().replace('_', ' ')} ·
    ${article.textLength} characters
  </div>
</main>
</body>
</html>
        """.trimIndent()
    }

    private fun escape(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
}
