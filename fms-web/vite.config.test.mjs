import { defineConfig, loadEnv } from 'vite'
import vue from '@vitejs/plugin-vue'

export default defineConfig(({ mode }) => {
  loadEnv(mode, process.cwd(), '')

  return {
    plugins: [vue()],
    server: {
      host: '127.0.0.1',
      port: 15173,
      proxy: {
        '/api': {
          target: 'http://127.0.0.1:18080',
          changeOrigin: true
        }
      }
    }
  }
})
