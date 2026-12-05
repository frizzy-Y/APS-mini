import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

export default defineConfig(({ mode }) => ({
  plugins: [vue()],
  server: {
    proxy: {
      '/api': mode === 'localdev' ? 'http://127.0.0.1:8767' : 'http://127.0.0.1:8766',
    },
  },
}))
