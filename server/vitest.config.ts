import { cloudflareTest } from "@cloudflare/vitest-plugin";
import { defineConfig } from "vitest/config";

export default defineConfig({
  plugins: [
    cloudflareTest({
      wrangler: { configPath: "./wrangler.jsonc" },
      // Not a real password: nothing outside the tests ever uses it.
      miniflare: { bindings: { OWNER_PASSWORD: "tests only: velvet otter piano" } },
    }),
  ],
});
