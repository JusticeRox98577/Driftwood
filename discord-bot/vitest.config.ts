import { defineConfig } from "vitest/config";
import { fileURLToPath } from "node:url";

export default defineConfig({
  plugins: [
    // Wrangler bundles .md files as text (rules in wrangler.toml); do the same for the tests.
    {
      name: "markdown-as-text",
      enforce: "pre" as const,
      transform(code: string, id: string) {
        if (id.endsWith(".md")) return { code: `export default ${JSON.stringify(code)};`, map: null };
      },
    },
  ],
  resolve: { alias: { "cloudflare:workers": fileURLToPath(new URL("./test/workers-stub.ts", import.meta.url)) } },
});
