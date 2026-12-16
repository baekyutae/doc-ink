// 한글(hwp, hwpx) 문서를 탭 브라우저 안에서 해석해 페이지별 SVG로 그린다.
// 라이브러리: @rhwp/core (Rust + WebAssembly, MIT)
import DOMPurify from 'dompurify';
import wasmUrl from '@rhwp/core/rhwp_bg.wasm?url';

// 한컴 글꼴(함초롬돋움, 김해가야체 등)은 기기에 없으므로 고딕 계열은 나눔고딕, 바탕 계열은 나눔명조로
// 바꿔 그린다. rhwp가 넣는 긴 대체 글꼴 목록을 그대로 두면 브라우저가 엉뚱한 굵기의 글꼴을 골라
// 모든 글자가 굵게 보이는 문제가 있었다. 글자 폭 측정과 화면 표시에 같은 글꼴을 써야 줄바꿈이 맞는다.
const SANS = "'Nanum Gothic', 'Noto Sans KR', sans-serif";
const SERIF = "'Nanum Myeongjo', 'Noto Serif KR', serif";
const FONTS = ['Nanum Gothic', 'Nanum Myeongjo'];
const SERIF_HINT = /batang|바탕|명조|myeong|궁서|gung|times|serif|신명|견명|그래픽|graphic/i;

// 목록의 첫 글꼴(문서가 지정한 원래 글꼴)만 보고 고딕/명조를 정한다
export function mapFamily(list) {
  const first = String(list).split(',')[0].replace(/['"]|&apos;|&quot;/g, '').trim();
  return SERIF_HINT.test(first) && !/sans/i.test(first) ? SERIF : SANS;
}

function mapFontShorthand(font) {
  const m = /^(.*?\d+(?:\.\d+)?px(?:\/\S+)?\s+)(.*)$/.exec(font);
  return m ? m[1] + mapFamily(m[2]) : font;
}

let ready = null;

function setup(onProgress) {
  if (ready) return ready;
  ready = (async () => {
    // 글자 폭 측정 함수(필수): WASM이 줄바꿈과 정렬을 계산할 때 호출한다.
    let ctx = null;
    let last = '';
    globalThis.measureTextWidth = (font, text) => {
      if (!ctx) ctx = document.createElement('canvas').getContext('2d');
      if (font !== last) {
        ctx.font = mapFontShorthand(font);
        last = font;
      }
      return ctx.measureText(text).width;
    };
    onProgress?.('글꼴 준비 중');
    try {
      await Promise.race([
        Promise.all(FONTS.flatMap((f) => [`400 16px "${f}"`, `700 16px "${f}"`]).map((f) => document.fonts.load(f, '가A'))),
        new Promise((r) => setTimeout(r, 6000)), // 오프라인이면 기본 글꼴로 진행
      ]);
    } catch {
      /* 기본 글꼴로 진행 */
    }
    onProgress?.('한글 해석기 불러오는 중 (처음 한 번만, 약 30MB)');
    const mod = await import('@rhwp/core');
    const resp = await fetch(wasmUrl);
    const bytes = await readWithProgress(resp, (got, total) =>
      onProgress?.(`한글 해석기 받는 중 ${mb(got)}${total ? ' / ' + mb(total) : ''}`)
    );
    await mod.default({ module_or_path: bytes });
    return mod;
  })();
  ready.catch(() => (ready = null)); // 실패하면 다음에 다시 시도
  return ready;
}

const mb = (n) => (n / 1048576).toFixed(1) + 'MB';

async function readWithProgress(resp, cb) {
  if (!resp.ok) throw new Error('해석기 파일을 받지 못했습니다 (' + resp.status + ')');
  const total = +resp.headers.get('content-length') || 0;
  if (!resp.body) return new Uint8Array(await resp.arrayBuffer());
  const reader = resp.body.getReader();
  const chunks = [];
  let got = 0;
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
    chunks.push(value);
    got += value.length;
    cb(got, total);
  }
  const out = new Uint8Array(got);
  let o = 0;
  for (const c of chunks) {
    out.set(c, o);
    o += c.length;
  }
  return out;
}

// 여러 페이지의 SVG를 한 화면에 넣으면 id가 겹치므로 페이지마다 접두어를 붙인다.
function scopeIds(root, prefix) {
  const ids = new Set();
  for (const el of root.querySelectorAll('[id]')) {
    ids.add(el.id);
    el.id = prefix + el.id;
  }
  if (!ids.size) return;
  const fix = (v) =>
    v.replace(/url\(\s*(['"]?)#([^'")\s]+)\1\s*\)/g, (m, q, id) => (ids.has(id) ? `url(#${prefix}${id})` : m));
  for (const el of root.querySelectorAll('*')) {
    for (const a of [...el.attributes]) {
      if (a.value.includes('url(')) el.setAttribute(a.name, fix(a.value));
      else if ((a.localName === 'href') && a.value.startsWith('#') && ids.has(a.value.slice(1)))
        el.setAttributeNS(a.namespaceURI, a.name, '#' + prefix + a.value.slice(1));
    }
  }
  for (const st of root.querySelectorAll('style')) st.textContent = fix(st.textContent);
}

let seq = 0;

export function toJpeg(src, size, width) {
  const c = document.createElement('canvas');
  c.width = width;
  c.height = Math.round((width * size.h) / size.w);
  const ctx = c.getContext('2d');
  ctx.fillStyle = '#fff';
  ctx.fillRect(0, 0, c.width, c.height);
  ctx.drawImage(src, 0, 0, c.width, c.height);
  try {
    return c.toDataURL('image/jpeg', 0.72);
  } catch {
    return '';
  }
}

export async function openHwp(bytes, { password, onProgress } = {}) {
  const mod = await setup(onProgress);
  onProgress?.('문서 해석 중');
  await new Promise((r) => setTimeout(r, 30)); // 진행 문구가 먼저 보이도록
  const data = new Uint8Array(bytes);
  const doc = password ? mod.HwpDocument.openWithPassword(data, password) : new mod.HwpDocument(data);
  const count = doc.pageCount();
  const sizes = [];
  for (let i = 0; i < count; i++) {
    const info = JSON.parse(doc.getPageInfo(i));
    sizes.push({ w: info.width, h: info.height });
  }
  const tag = 'd' + ++seq;
  return {
    pageCount: count,
    size: (i) => sizes[i],
    async render(i, host) {
      const raw = doc.renderPageSvg(i);
      const frag = DOMPurify.sanitize(raw, {
        USE_PROFILES: { svg: true, svgFilters: true },
        ADD_TAGS: ['use'],
        RETURN_DOM_FRAGMENT: true,
      });
      const svg = frag.querySelector('svg');
      if (!svg) throw new Error('페이지를 그리지 못했습니다');
      scopeIds(svg, `${tag}p${i}-`);
      for (const el of svg.querySelectorAll('[font-family]')) el.setAttribute('font-family', mapFamily(el.getAttribute('font-family')));
      svg.setAttribute('preserveAspectRatio', 'xMidYMid meet');
      svg.removeAttribute('width');
      svg.removeAttribute('height');
      host.replaceChildren(svg);
    },
    // 목록에 보여 줄 첫 페이지 미리보기(JPEG data URL)
    async thumb(width = 320) {
      const raw = doc.renderPageSvg(0);
      const frag = DOMPurify.sanitize(raw, { USE_PROFILES: { svg: true, svgFilters: true }, ADD_TAGS: ['use'], RETURN_DOM_FRAGMENT: true });
      const svg = frag.querySelector('svg');
      if (!svg) return '';
      for (const el of svg.querySelectorAll('[font-family]')) el.setAttribute('font-family', mapFamily(el.getAttribute('font-family')));
      const url = URL.createObjectURL(new Blob([new XMLSerializer().serializeToString(svg)], { type: 'image/svg+xml' }));
      try {
        const img = new Image();
        img.src = url;
        await img.decode();
        return toJpeg(img, sizes[0], width);
      } finally {
        URL.revokeObjectURL(url);
      }
    },
    close() {
      try {
        doc.free();
      } catch {
        /* 이미 해제됨 */
      }
    },
  };
}
