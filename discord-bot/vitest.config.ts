import { defineConfig } from "vitest/config";
import { fileURLToPath } from "node:url";

export default defineConfig({
  plugins: [
    // Wrangler bundles .md and .html files as text (rules in wrangler.toml); do the same for the tests.
    {
      name: "markdown-as-text",
      enforce: "pre" as const,
      transform(code: string, id: string) {
        if (/\.(md|html)$/.test(id)) return { code: `export default ${JSON.stringify(code)};`, map: null };
      },
    },
  ],
  resolve: { alias: { "cloudflare:workers": fileURLToPath(new URL("./test/workers-stub.ts", import.meta.url)) } },
});
