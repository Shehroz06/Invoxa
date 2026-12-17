import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

// `npm run dev` serves the dashboard on :5173 and forwards /api to the Java server
// (`dev.ps1 serve`, port 8080 by default). `npm run build` writes dist/, which the Java
// server itself serves at http://localhost:8080/.
export default defineConfig({
  plugins: [react()],
  server: {
    port: 5173,
    proxy: { '/api': 'http://localhost:8080' },
  },
  build: { outDir: 'dist', sourcemap: false },
});
