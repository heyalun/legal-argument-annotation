import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'

// 开发联动：前端 5173，后端 8080；/api 代理到后端（契约 /api/v1/annotation 与 /api/v1/teaching）
export default defineConfig({
  plugins: [react()],
  server: {
    port: 5173,
    proxy: {
      '/api': 'http://localhost:8080',
    },
  },
})
