import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'

export default defineConfig({
  plugins: [react()],
  optimizeDeps: {
    exclude: ['pdfjs-dist'],
  },
  server: {
    proxy: {
      '/api/persist': {
        target: 'http://localhost:3001',
        changeOrigin: false,
      },
      '/api/devices': {
        target: 'http://localhost:3001',
        changeOrigin: false,
      },
      '/api/reports': {
        target: 'http://localhost:3001',
        changeOrigin: false,
      },
      // Fio's session-cookie dance needs our own server code, not a plain rewrite proxy.
      '/api/fio-fund': {
        target: 'http://localhost:3001',
        changeOrigin: false,
      },
      '/api/onemarkets': {
        target: 'https://www.onemarkets.cz',
        changeOrigin: true,
        rewrite: (path) => path.replace(/^\/api\/onemarkets/, ''),
      },
      '/api/yahoo': {
        target: 'https://query1.finance.yahoo.com',
        changeOrigin: true,
        rewrite: (path) => path.replace(/^\/api\/yahoo/, ''),
        headers: {
          'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36',
          'Accept': 'application/json, text/plain, */*',
        },
      },
      '/api/stooq': {
        target: 'https://stooq.com',
        changeOrigin: true,
        rewrite: (path) => path.replace(/^\/api\/stooq/, ''),
      },
    },
  },
  // tests/ui holds Playwright specs, which import @playwright/test and cannot run under
  // vitest — without this, `npm test` reports a failing file alongside its 105 passes.
  // .claude/ can hold whole git worktrees, each with its own tests and node_modules.
  test: {
    exclude: ['tests/ui/**', 'node_modules/**', 'dist/**', '.claude/**'],
  },
})
