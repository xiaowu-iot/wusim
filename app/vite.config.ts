import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

// 开发时：先单独起内核（java -jar wusim-core.jar --listen 127.0.0.1:18990 --token dev），
// 再 npm run dev，接口和 WebSocket 都转给内核
export default defineConfig({
  plugins: [vue()],
  base: './',
  build: { outDir: 'dist', emptyOutDir: true, chunkSizeWarningLimit: 800 },
  server: {
    port: 5190,
    proxy: {
      '/api': 'http://127.0.0.1:18990',
      '/ws': { target: 'ws://127.0.0.1:18990', ws: true }
    }
  }
})
