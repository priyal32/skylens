import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";
import { fileURLToPath } from "node:url";
import { dirname, resolve } from "node:path";

const root = dirname(fileURLToPath(import.meta.url));

export default defineConfig({
  plugins: [react()],
  server: {
    proxy: {
      "/ws": { target: "http://localhost:8080", ws: true },
      "/flights": "http://localhost:8080",
      "/realtime": "http://localhost:8080",
      "/insights": "http://localhost:8080",
      "/ingestion": "http://localhost:8080",
      "/actuator": "http://localhost:8080",
      "/analytics": "http://localhost:8080",
      "/archive": "http://localhost:8080",
    },
  },
  build: {
    outDir: resolve(root, "../src/main/resources/static"),
    assetsDir: "app/assets",
    emptyOutDir: false,
  },
});
