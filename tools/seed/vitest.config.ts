import { defineConfig } from "vitest/config";

export default defineConfig({
  test: {
    include: ["test/**/*.test.ts"],
    environment: "node",
    // Ningún test sale a la red: el relayer de los tests es uno falso, por HTTP en 127.0.0.1.
    testTimeout: 30_000,
  },
});
