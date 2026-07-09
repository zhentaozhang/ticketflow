import { defineConfig, loadEnv } from 'vite'
import vue from '@vitejs/plugin-vue'
import path from "path";
import AutoImport from 'unplugin-auto-import/vite'
import Components from 'unplugin-vue-components/vite'
import { compression } from 'vite-plugin-compression2'
import type { ComponentResolver } from 'unplugin-vue-components/types'
import type { ConfigEnv, UserConfig } from 'vite'

/**
 * Element Plus 组件按目录拆分解析器
 *
 * 官方 ElementPlusResolver 生成的是 `import { ElXxx } from 'element-plus/es'`。
 * 而 `element-plus/es/index.mjs` 顶层执行了
 * `makeInstaller([...component_default, ...plugin_default])`，
 * component.mjs 里是全部 191 个组件的数组 —— 这个数组有副作用（传给 makeInstaller），
 * rollup 无法裁掉，于是不管项目实际用到几个组件，整个库都会被打进 chunk：
 * 实测只用到 34 个组件，产物仍有 145 个组件的定义、813 KB。
 *
 * 这里改成直接指向 `element-plus/es/components/<dir>/index.mjs`，
 * 该文件只导出该组件族的几个符号，且不会回引 barrel，才能得到真正的按需结果。
 *
 * 子组件（ElBreadcrumbItem / ElFormItem / ElMenuItem / ElTableColumn …）
 * 没有独立目录，统一映射回父目录。
 */
const EP_COMPONENT_DIR: Record<string, string> = {
  ElBreadcrumbItem: 'breadcrumb',
  ElCarouselItem: 'carousel',
  ElCollapseItem: 'collapse',
  ElFormItem: 'form',
  ElMenuItem: 'menu',
  ElSubMenu: 'menu',
  ElOption: 'select',
  ElRadioButton: 'radio',
  ElRadioGroup: 'radio',
  ElSkeletonItem: 'skeleton',
}

function toKebabCase(name: string): string {
  return name
    .replace(/^El/, '')
    .replace(/([a-z0-9])([A-Z])/g, '$1-$2')
    .toLowerCase()
}

function ElementPlusOnDemandResolver(): ComponentResolver {
  return {
    type: 'component',
    resolve: (name: string) => {
      if (!/^El[A-Z]/.test(name)) return
      const dir = EP_COMPONENT_DIR[name] ?? toKebabCase(name)
      return {
        name,
        from: `element-plus/es/components/${dir}/index.mjs`,
        sideEffects: [
          'element-plus/es/components/base/style/css',
          `element-plus/es/components/${dir}/style/css`,
        ],
      }
    },
  }
}

// https://vitejs.dev/config/
export default defineConfig(({ mode }: ConfigEnv): UserConfig => {
    const env = loadEnv(mode, process.cwd())
    const { VITE_APP_BASE_API, VITE_APP_URL } = env
    
    return {
        // 生产与开发都用站点根路径：原三元两边完全相同，属于无意义写法
        base: '/',
        plugins: [
            vue(),
            AutoImport({
                // 显式声明需要自动导入的能力，否则插件不会生成任何自动导入
                imports: ['vue', 'vue-router', 'pinia'],
                dts: 'auto-imports.d.ts',
            }),
            Components({
                resolvers: [ElementPlusOnDemandResolver()],
                dts: 'components.d.ts',
            }),
            // 产物预压缩：nginx 等静态服务器可直接下发 .gz / .br，
            // 省掉每个请求的实时压缩开销。不注册这个插件，dist 里就不会有 .gz/.br。
            // 插件一次只接受一个 algorithm，gzip 与 brotli 各起一个实例
            compression({ algorithm: 'brotliCompress', threshold: 1024 }),
            compression({ algorithm: 'gzip', threshold: 1024 }),
        ],
        resolve: {
            alias: {
                '~': path.resolve(__dirname, './'),
                '@': path.resolve(__dirname, './src')
            },
            extensions: ['.mjs', '.js', '.ts', '.jsx', '.tsx', '.json', '.vue']
        },
        server: {
            host: true,
            hmr: true,
            open: false,
            proxy: {
                [VITE_APP_BASE_API]: {
                    target: VITE_APP_URL,
                    changeOrigin: true,
                    rewrite: (p) => p.replace(/^\/api/, ''),
                    bypass(req, res, options) {
                        const target = (options as any).target || '';
                        const realUrl = target + ((options as any).rewrite ? (options as any).rewrite(req?.url || '') : '');
                        res.setHeader('A-Real-Url', realUrl);
                    },
                },
            },
        },
        build: {
            chunkSizeWarningLimit: 1500,
            rollupOptions: {
                output: {
                    manualChunks(id) {
                        if (id.includes('node_modules')) {
                            if (id.includes('element-plus') || id.includes('@element-plus')) {
                                return 'element-plus'
                            }
                            if (id.includes('vue') || id.includes('pinia') || id.includes('vue-router')) {
                                return 'vue-vendor'
                            }
                            return 'vendor'
                        }
                    }
                }
            }
        }
    }
})
