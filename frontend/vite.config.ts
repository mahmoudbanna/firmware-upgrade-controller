import react from '@vitejs/plugin-react'
import { defineConfig } from 'vite'

// `npm run dev` against a running stack. In Docker, nginx proxies /api instead.
export default defineConfig({
  plugins: [react()],
  server: {
    proxy: {
      '/api': {
        target: 'http://localhost:8080',
        rewrite: path => path.replace(/^\/api/, ''),
      },
    },
  },
})
