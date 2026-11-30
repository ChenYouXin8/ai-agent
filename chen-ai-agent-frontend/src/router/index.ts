import type { App } from 'vue'
import type { RouteRecordRaw } from 'vue-router'
import { createRouter, createWebHashHistory } from 'vue-router'
import { setupPageGuard } from './permission'
import Shell from '@/views/shell/Shell.vue'

const routes: RouteRecordRaw[] = [
  {
    path: '/',
    component: Shell,
    redirect: '/workspace',
    children: [
      {
        path: '/workspace',
        name: 'Workspace',
        component: () => import('@/views/workspace/index.vue'),
      },
      {
        path: '/quality',
        name: 'Quality',
        component: () => import('@/views/quality/index.vue'),
      },
    ],
  },

  {
    path: '/404',
    name: '404',
    component: () => import('@/views/exception/404/index.vue'),
  },

  {
    path: '/500',
    name: '500',
    component: () => import('@/views/exception/500/index.vue'),
  },

  {
    path: '/:pathMatch(.*)*',
    name: 'notFound',
    redirect: '/404',
  },
]

export const router = createRouter({
  history: createWebHashHistory(),
  routes,
  scrollBehavior: () => ({ left: 0, top: 0 }),
})

setupPageGuard(router)

export async function setupRouter(app: App) {
  app.use(router)
  await router.isReady()
}
