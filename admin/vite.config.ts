import { defineConfig } from "vite"
import tailwindcss from "@tailwindcss/vite"
import { fileURLToPath } from "node:url"
import react from "@vitejs/plugin-react"

export default defineConfig({
  base: "/admin/",
  resolve: { alias: { "@": fileURLToPath(new URL("./src", import.meta.url)) } },
  plugins: [react(), tailwindcss()],
  server: {
    host: "127.0.0.1",
    proxy: {
      "^/admin/(audit|topics|policies)([/?]|$)":
        process.env.ORBIT_URL ?? "http://127.0.0.1:8080",
    },
  },
})
