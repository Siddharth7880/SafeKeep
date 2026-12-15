import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'

// https://vite.dev/config/
export default defineConfig({
  plugins: [react()],
  test: {
    // node environment supports crypto.subtle and hash-wasm WASM loading
    environment: 'node',
    globals: true,
    pool: 'forks',
    maxWorkers: 1,
  },
})
