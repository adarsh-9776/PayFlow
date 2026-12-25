import { defineConfig, loadEnv } from 'vite'
import react from '@vitejs/plugin-react'
import tailwindcss from '@tailwindcss/vite'

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), 'PAYFLOW_API_TARGET')
  const target = env.PAYFLOW_API_TARGET || 'http://127.0.0.1:8081'
  if (!/^http:\/\/127\.0\.0\.1:\d{1,5}$/.test(target) || !URL.canParse(target)) {
    throw new Error('PAYFLOW_API_TARGET must be an HTTP origin on 127.0.0.1 with a port.')
  }
  return {
    plugins: [react(), tailwindcss()],
    server: {
      host: '127.0.0.1',
      port: 5173,
      strictPort: true,
      cors: false,
      proxy: { '/api/v1/': { target } },
    },
    preview: { host: '127.0.0.1', cors: false, proxy: {} },
  }
})
