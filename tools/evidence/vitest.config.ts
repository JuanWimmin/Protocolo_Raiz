import { defineConfig } from "vitest/config";

export default defineConfig({
  test: {
    include: ["test/**/*.test.ts"],
    environment: "node",
    // Ningún test toca la red: la de los tests es la falsa, en memoria.
    testTimeout: 30_000,
  },
});
