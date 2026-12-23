/**
 * What the bot knows, built once from files that are already public:
 *  - knowledge/suite.md: the products and where to find them
 *  - the in-car Driftwood help (the same text as oceanlive.org/driftwood-guide)
 *  - the Ocean guide behind the app's "Any questions?" chat
 * The text is the same on every request, so it stays in the prompt cache.
 */
import help from "../../driftwood/android/app/src/main/assets/help/nova_help.json";
import guide from "../../ask-proxy/knowledge/ocean-guide.md";
import suite from "../knowledge/suite.md";

interface Help {
  title: string;
  sections: { title: string; entries: { title: string; lines: string[] }[] }[];
}

/** The in-car help as plain text: a heading for each section, a line for each entry. */
export function helpText(h: Help): string {
  return h.sections
    .map((s) => `## ${s.title}\n` + s.entries.map((e) => `### ${e.title}\n${e.lines.join("\n")}`).join("\n"))
    .join("\n\n");
}

export const KNOWLEDGE = [
  `<suite>\n${suite.trim()}\n</suite>`,
  `<driftwood_guide>\n${helpText(help as Help).trim()}\n</driftwood_guide>`,
  `<ocean_guide>\n${guide.trim()}\n</ocean_guide>`,
].join("\n\n");
