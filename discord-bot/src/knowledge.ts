/**
 * What the bot knows, built once from files that are already public:
 *  - knowledge/suite.md: the products and where to find them
 *  - the website's Driftwood guide (oceanlive.org/driftwood-guide), which describes the released version. The help
 *    inside the app is not used here: it already describes the next build.
 *  - the Ocean guide behind the app's "Any questions?" chat
 * The text is the same on every request, so it stays in the prompt cache.
 */
import page from "../../site/public/driftwood-guide.html";
import guide from "../../ask-proxy/knowledge/ocean-guide.md";
import suite from "../knowledge/suite.md";

const ENTITIES: Record<string, string> = {
  amp: "&", lt: "<", gt: ">", quot: '"', apos: "'", nbsp: " ", rarr: "→", larr: "←", middot: "·", minus: "−",
  ndash: "–", mdash: "—", hellip: "…", times: "×", deg: "°", copy: "©", rsquo: "’", lsquo: "‘", ldquo: "“", rdquo: "”",
};

/** The page's main part as plain text: "## " for headings, "- " for list items, " | " between table cells. */
export function pageText(html: string): string {
  const main = /<main\b[^>]*>([\s\S]*?)<\/main>/.exec(html)?.[1];
  if (!main) throw new Error("the Driftwood guide has no <main>");
  return main
    .replace(/<!--[\s\S]*?-->|<(script|style|svg|nav|figure)\b[\s\S]*?<\/\1>/g, "")
    .replace(/\s+/g, " ")
    .replace(/<h([1-6])\b[^>]*>/g, (_, n: string) => `\n\n${"#".repeat(Number(n))} `)
    .replace(/<li\b[^>]*>/g, "\n- ")
    .replace(/<\/t[dh]>\s*(?=<t[dh]\b)/g, " | ")
    .replace(/<(p|tr|dt|dd|summary)\b[^>]*>|<br\s*\/?>|<\/(h[1-6]|table|ul|ol|summary)>/g, "\n")
    .replace(/<[^>]+>/g, "")
    .replace(/&(#x?[0-9a-f]+|[a-z]+);/gi, (all, e: string) =>
      e[0] === "#"
        ? String.fromCodePoint(e[1] === "x" || e[1] === "X" ? parseInt(e.slice(2), 16) : parseInt(e.slice(1), 10))
        : (ENTITIES[e] ?? all))
    .split("\n").map((l) => l.replace(/ +/g, " ").trim()).join("\n")
    .replace(/^- *\n+/gm, "- ")
    .replace(/\n{3,}/g, "\n\n")
    .trim();
}

export const KNOWLEDGE = [
  `<suite>\n${suite.trim()}\n</suite>`,
  `<driftwood_guide>\n${pageText(page)}\n</driftwood_guide>`,
  `<ocean_guide>\n${guide.trim()}\n</ocean_guide>`,
].join("\n\n");
