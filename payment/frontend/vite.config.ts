import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";

export default defineConfig({
  plugins: [react()],
  server: {
    port: 5173,
    proxy: {
      "/api": {
        target: "http://localhost:8080",
        changeOrigin: false,
      },
      "/oauth2": {
        target: "http://localhost:8080",
        changeOrigin: false,
      },
      "/login": {
        target: "http://localhost:8080",
        changeOrigin: false,
      },
      "/logout": {
        target: "http://localhost:8080",
        changeOrigin: false,
      },
      "/actuator": {
        target: "http://localhost:8080",
        changeOrigin: false,
      },
    },
  },
  build: {
    outDir: "dist",
    emptyOutDir: true,
  },
});
