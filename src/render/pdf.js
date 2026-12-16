// PDF 문서를 pdf.js로 페이지별 그림(canvas)으로 그린다.
import workerUrl from 'pdfjs-dist/legacy/build/pdf.worker.min.mjs?url';

let lib = null;

async function load() {
  if (!lib) {
    lib = import('pdfjs-dist/legacy/build/pdf.min.mjs').then((m) => {
      m.GlobalWorkerOptions.workerSrc = workerUrl;
      return m;
    });
    lib.catch(() => (lib = null));
  }
  return lib;
}

export async function openPdf(bytes, { onProgress } = {}) {
  onProgress?.('PDF 불러오는 중');
  const pdfjs = await load();
  const pdf = await pdfjs.getDocument({ data: new Uint8Array(bytes), isEvalSupported: false }).promise;
  const sizes = [];
  for (let i = 1; i <= pdf.numPages; i++) {
    const p = await pdf.getPage(i);
    const v = p.getViewport({ scale: 1 });
    sizes.push({ w: v.width, h: v.height });
  }
  return {
    pageCount: pdf.numPages,
    size: (i) => sizes[i],
    async render(i, host, cssWidth) {
      const page = await pdf.getPage(i + 1);
      const base = page.getViewport({ scale: 1 });
      // 화면 폭과 기기 픽셀 밀도에 맞춰 선명하게. 메모리를 아끼려고 상한을 둔다.
      const dpr = Math.min(window.devicePixelRatio || 1, 2);
      const scale = Math.min((cssWidth * dpr) / base.width, 3);
      const vp = page.getViewport({ scale });
      const c = document.createElement('canvas');
      c.width = Math.floor(vp.width);
      c.height = Math.floor(vp.height);
      await page.render({ canvasContext: c.getContext('2d'), viewport: vp }).promise;
      host.replaceChildren(c);
    },
    async thumb(width = 320) {
      const page = await pdf.getPage(1);
      const base = page.getViewport({ scale: 1 });
      const vp = page.getViewport({ scale: width / base.width });
      const c = document.createElement('canvas');
      c.width = Math.round(vp.width);
      c.height = Math.round(vp.height);
      await page.render({ canvasContext: c.getContext('2d'), viewport: vp }).promise;
      return c.toDataURL('image/jpeg', 0.72);
    },
    close() {
      pdf.destroy();
    },
  };
}
