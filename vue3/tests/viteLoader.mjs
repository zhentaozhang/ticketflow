import path from 'node:path'
import { fileURLToPath } from 'node:url'
import { createServer } from 'vite'

const __dirname = path.dirname(fileURLToPath(import.meta.url))
const root = path.resolve(__dirname, '..')

/**
 * Create a lightweight Vite SSR module loader for running TS unit tests
 * with full `@/*` alias support and zero extra test-framework dependencies.
 */
export async function createTsLoader() {
  const server = await createServer({
    root,
    configFile: false,
    logLevel: 'silent',
    resolve: {
      alias: {
        '@': path.resolve(root, 'src'),
      },
    },
    server: {
      middlewareMode: true,
      hmr: false,
      watch: null,
    },
    appType: 'custom',
  })

  return {
    load: (specifier) => server.ssrLoadModule(specifier),
    close: () => server.close(),
  }
}
