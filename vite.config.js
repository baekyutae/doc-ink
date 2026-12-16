import { defineConfig } from 'vite';

export default defineConfig({
  base: './', // 어느 주소(하위 경로 포함)에 올려도 동작하도록 상대 경로로 빌드
  build: { target: 'es2022', chunkSizeWarningLimit: 2000 },
  server: { host: true },
});
