import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'

// Served by hubstitute at /_hubstitute/ui (UiConfiguration): a path no GitHub URL uses, since
// logins can't start with an underscore. Assets get content hashes, so they're cached forever;
// index.html and config.json are revalidated.
export default defineConfig({
  base: '/_hubstitute/ui/',
  plugins: [react()],
  build: {
    outDir: 'target/classes/hubstitute-ui',
    emptyOutDir: true,
  },
  server: {
    // `npm run dev` next to a running hubstitute: the API and the UI's config come from it.
    port: 5173,
    proxy: {
      '/_hubstitute/ui/config.json': 'http://localhost:8080',
      '^/(?!_hubstitute/ui/).*': 'http://localhost:8080',
    },
  },
})
