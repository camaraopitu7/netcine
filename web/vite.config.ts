import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'

// base relativa: o mesmo build funciona em qualquer subpasta (GitHub Pages,
// Cloudflare Pages, Netlify, domínio próprio) sem recompilar.
export default defineConfig({
  base: './',
  plugins: [react()],
  build: {
    target: 'es2020',
    sourcemap: false,
    chunkSizeWarningLimit: 1200,
    rollupOptions: {
      output: {
        manualChunks: {
          react: ['react', 'react-dom'],
          hls: ['hls.js'],
        },
      },
    },
  },
  server: { port: 5173 },
})
