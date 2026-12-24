import { defineConfig } from "vite"
import react from "@vitejs/plugin-react"

export default defineConfig({
  base: "/admin/",
  plugins: [react()],
  server: {
    host: "127.0.0.1",
    proxy: {
      "^/admin/(topics|policies|execution_observations)([/?]|$)":
        process.env.ORBIT_URL ?? "http://127.0.0.1:8080",
    },
  },
})
