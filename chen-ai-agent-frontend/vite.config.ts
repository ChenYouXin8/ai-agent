import path from 'path'
import type { PluginOption } from 'vite'
import { defineConfig, loadEnv } from 'vite'
import vue from '@vitejs/plugin-vue'
import { VitePWA } from 'vite-plugin-pwa'

function setupPlugins(env: ImportMetaEnv): PluginOption[] {
  return [
    vue(),
    env.VITE_GLOB_APP_PWA === 'true' && VitePWA({
      injectRegister: 'auto',
      manifest: {
        name: 'Chen AI Agent',
        short_name: 'Chen AI',
        icons: [
          { src: 'pwa-192x192.png', sizes: '192x192', type: 'image/png' },
          { src: 'pwa-512x512.png', sizes: '512x512', type: 'image/png' },
        ],
      },
    }),
  ]
}

export default defineConfig((env) => {
  const viteEnv = loadEnv(env.mode, process.cwd()) as unknown as ImportMetaEnv

  // 后端地址：默认本机 Spring Boot（context-path 为 /api），可用 VITE_APP_API_BASE_URL 覆盖
  const backendTarget = viteEnv.VITE_APP_API_BASE_URL || 'http://localhost:8123'

  return {
    resolve: {
      alias: {
        '@': path.resolve(process.cwd(), 'src'),
      },
    },
    plugins: setupPlugins(viteEnv),
    server: {
      host: '127.0.0.1',
      port: 5173,
      open: false,
      proxy: {
        // 后端 context-path 就是 /api，因此这里不做 rewrite，直接转发
        '/api': {
          target: backendTarget,
          changeOrigin: true,
        },
      },
    },
    build: {
      reportCompressedSize: false,
      sourcemap: false,
      commonjsOptions: {
        ignoreTryCatch: false,
      },
      rollupOptions: {
        output: {
          // 将体积较大的第三方依赖拆分为独立 chunk，避免主 chunk 超过 500 kB 告警阈值
          manualChunks(id) {
            if (!id.includes('node_modules'))
              return
            const normalized = id.replace(/\\/g, '/')
            if (/node_modules\/(naive-ui|vueuc|seemingly|treemate|vooks|vdirs|evtd|css-render|@css-render)\//.test(normalized))
              return 'naive-ui'
            if (/node_modules\/(markdown-it|markdown-it-link-attributes|katex|@vscode|highlight\.js|mermaid|mermaid-it-markdown|html-to-image)\//.test(normalized))
              return 'markdown-vendor'
            if (/node_modules\/(vue|vue-router|pinia|vue-i18n|vue-demi|@vue|@intlify)\//.test(normalized))
              return 'vue-vendor'
            return 'vendor'
          },
        },
      },
    },
  }
})
