import './style.css';
import * as store from './store.js';
import { createViewer } from './viewer.js';

const $ = (s) => document.querySelector(s);
const esc = (s) =>
  String(s).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]);

// ---------- 도구 설정 ----------
const PEN_COLORS = [
  ['#1b1b1b', '검정'],
  ['#e5322d', '빨강'],
  ['#1f5fd1', '파랑'],
];
const HL_COLORS = [
  ['#ffe14d', '노랑'],
  ['#74f08a', '연두'],
  ['#ff8ad8', '분홍'],
];
const SIZES = { pen: [1.2, 2.2, 4], hl: [10, 16, 24], eraser: [8, 16, 28] };

const prefs = loadPrefs();
function loadPrefs() {
  const d = { kind: 'pen', pen: { color: '#1b1b1b', size: 1 }, hl: { color: '#ffe14d', size: 1 }, eraser: { size: 1 } };
  try {
    return { ...d, ...JSON.parse(localStorage.getItem('doc-ink:prefs') || '{}') };
  } catch {
    return d;
  }
}
function savePrefs() {
  try {
    localStorage.setItem('doc-ink:prefs', JSON.stringify(prefs));
  } catch {
    /* 저장 불가 */
  }
}

// ---------- 화면 전환 ----------
const views = { library: $('#library'), reader: $('#reader') };
function showView(name) {
  for (const [k, el] of Object.entries(views)) el.hidden = k !== name;
}

// ---------- 문서 형식 판별 (확장자 대신 파일 내용으로) ----------
function sniff(bytes, name) {
  const b = new Uint8Array(bytes.slice(0, 8));
  if (b[0] === 0x25 && b[1] === 0x50 && b[2] === 0x44 && b[3] === 0x46) return 'pdf'; // %PDF
  if (b[0] === 0xd0 && b[1] === 0xcf && b[2] === 0x11 && b[3] === 0xe0) return 'hwp'; // HWP 5.0
  if (b[0] === 0x50 && b[1] === 0x4b) return 'hwp'; // HWPX (zip)
  if (/\.(hwp|hwpx)$/i.test(name)) return 'hwp';
  if (/\.pdf$/i.test(name)) return 'pdf';
  return null;
}

// 카카오톡 등에서 받은 파일 이름 정리: "TalkFile_" 접두어와 중복 확장자 제거
function cleanName(name) {
  return name.replace(/^TalkFile_/, '').replace(/(\.(hwpx?|pdf))+$/i, (m) => m.slice(m.lastIndexOf('.')));
}

// ---------- 문서 목록 ----------
async function renderLibrary() {
  const list = await store.listDocs();
  const box = $('#docs');
  $('#empty').hidden = list.length > 0;
  box.innerHTML = list
    .map(
      (d) => `<li>
        <button class="doc" data-id="${esc(d.id)}">
          <span class="badge ${d.type}">${d.type === 'pdf' ? 'PDF' : '한글'}</span>
          <span class="name">${esc(d.name)}</span>
          <span class="meta">${d.pages ? esc(d.pages) + '쪽 · ' : ''}${esc(when(d.openedAt))}${d.inked ? ' · 필기 있음' : ''}</span>
        </button>
        <button class="del" data-del="${esc(d.id)}" aria-label="${esc(d.name)} 삭제">${icon('trash')}</button>
      </li>`
    )
    .join('');
  if (!(await store.isPersistent())) $('#warn').hidden = false;
}

function when(t) {
  const d = new Date(t);
  const now = new Date();
  const same = d.toDateString() === now.toDateString();
  const hm = d.toLocaleTimeString('ko-KR', { hour: 'numeric', minute: '2-digit' });
  return same ? '오늘 ' + hm : d.toLocaleDateString('ko-KR', { month: 'long', day: 'numeric' }) + ' ' + hm;
}

$('#docs').addEventListener('click', async (e) => {
  const del = e.target.closest('[data-del]');
  if (del) {
    const id = del.dataset.del;
    const doc = await store.getDoc(id);
    if (await ask(`"${doc?.name || '문서'}"와 필기를 이 기기에서 삭제할까요?`, '삭제')) {
      await store.deleteDoc(id);
      renderLibrary();
    }
    return;
  }
  const btn = e.target.closest('[data-id]');
  if (btn) openDoc(btn.dataset.id);
});

// ---------- 파일 열기 ----------
for (const input of [$('#file'), $('#file2')]) {
  input.addEventListener('change', async () => {
    const f = input.files?.[0];
    input.value = '';
    if (f) importFile(f);
  });
}

// 끌어다 놓기 (PC에서 테스트할 때)
document.addEventListener('dragover', (e) => e.preventDefault());
document.addEventListener('drop', (e) => {
  e.preventDefault();
  const f = e.dataTransfer?.files?.[0];
  if (f) importFile(f);
});

async function importFile(f) {
  const bytes = await f.arrayBuffer();
  const type = sniff(bytes, f.name);
  if (!type) return toast('한글(hwp, hwpx) 또는 PDF 파일만 열 수 있어요.');
  const id = 'd' + Date.now().toString(36) + Math.random().toString(36).slice(2, 7);
  const doc = { id, name: cleanName(f.name), type, size: f.size, addedAt: Date.now(), openedAt: Date.now(), pages: 0 };
  await store.putFile(id, bytes);
  await store.putDoc(doc);
  openDoc(id, bytes);
}

// ---------- 문서 보기 ----------
let current = null; // { doc }
const viewer = createViewer($('#scroller'), {
  onPage: (i, n) => ($('#pageno').textContent = n ? `${i + 1} / ${n}` : ''),
  onChange: (inked) => inked && scheduleSave(),
  onHistory: (u, r) => {
    $('#undo').disabled = !u;
    $('#redo').disabled = !r;
  },
});

async function openDoc(id, bytes) {
  const doc = await store.getDoc(id);
  if (!doc) return toast('문서를 찾을 수 없어요.');
  bytes ||= await store.getFile(id);
  current = { doc };
  $('#title').textContent = doc.name;
  showView('reader');
  if (location.hash !== '#reader') history.pushState(null, '', '#reader');
  busy('여는 중');
  try {
    const opts = { onProgress: busy };
    let r;
    if (doc.type === 'pdf') {
      const { openPdf } = await import('./render/pdf.js');
      r = await openPdf(bytes, opts);
    } else {
      const { openHwp } = await import('./render/hwp.js');
      r = await openHwpWithPassword(openHwp, bytes, opts);
    }
    const ink = await store.getInk(id);
    await viewer.load(r, doc.type, ink);
    doc.pages = r.pageCount;
    doc.openedAt = Date.now();
    await store.putDoc(doc);
    busy(null);
  } catch (err) {
    busy(null);
    console.error(err);
    showView('library');
    toast('문서를 열지 못했어요: ' + (err?.message || err));
    current = null;
  }
}

async function openHwpWithPassword(openHwp, bytes, opts) {
  try {
    return await openHwp(bytes, opts);
  } catch (err) {
    const msg = String(err?.message || err);
    if (!/비밀번호|password|암호/i.test(msg)) throw err;
    busy(null);
    const pw = await askText('암호가 걸린 문서예요. 비밀번호를 입력하세요.');
    if (!pw) throw new Error('비밀번호가 필요합니다');
    busy('여는 중');
    return openHwp(bytes, { ...opts, password: pw });
  }
}

function closeDoc() {
  flushSave();
  viewer.unload();
  current = null;
  showView('library');
  renderLibrary();
}

$('#back').addEventListener('click', () => {
  if (location.hash === '#reader') history.back();
  else closeDoc();
});
window.addEventListener('popstate', () => {
  if (current && location.hash !== '#reader') closeDoc();
});

// ---------- 저장 ----------
let saveTimer = 0;
function scheduleSave() {
  clearTimeout(saveTimer);
  $('#saved').textContent = '저장 중';
  saveTimer = setTimeout(flushSave, 600);
}
function flushSave() {
  clearTimeout(saveTimer);
  if (!current) return;
  const ink = viewer.ink;
  const inked = Object.values(ink).some((l) => l.length);
  const { doc } = current;
  Promise.all([store.putInk(doc.id, ink), doc.inked !== inked && store.putDoc({ ...doc, inked })])
    .then(() => {
      doc.inked = inked;
      $('#saved').textContent = '저장됨';
    })
    .catch(() => ($('#saved').textContent = '저장 실패'));
}
document.addEventListener('visibilitychange', () => document.hidden && flushSave());
window.addEventListener('pagehide', flushSave);

// ---------- 도구 막대 ----------
const tools = $('#tools');
function renderTools() {
  const k = prefs.kind;
  for (const b of tools.querySelectorAll('[data-tool]')) b.setAttribute('aria-pressed', b.dataset.tool === k);
  const colors = k === 'hl' ? HL_COLORS : k === 'pen' ? PEN_COLORS : [];
  $('#colors').innerHTML = colors
    .map(
      ([c, n]) =>
        `<button class="swatch" data-color="${c}" style="--c:${c}" aria-label="${n}" aria-pressed="${prefs[k].color === c}"></button>`
    )
    .join('');
  const sizes = SIZES[k] || [];
  $('#sizes').innerHTML = sizes
    .map(
      (s, i) =>
        `<button class="size" data-size="${i}" aria-label="굵기 ${i + 1}" aria-pressed="${prefs[k].size === i}"><i style="--s:${4 + i * 5}px"></i></button>`
    )
    .join('');
  $('#colors').hidden = !colors.length;
  $('#sizes').hidden = !sizes.length;
  viewer.setTool({
    kind: k,
    color: prefs[k]?.color,
    width: sizes[prefs[k]?.size ?? 1],
  });
  savePrefs();
}

tools.addEventListener('click', (e) => {
  const t = e.target.closest('[data-tool]');
  const c = e.target.closest('[data-color]');
  const s = e.target.closest('[data-size]');
  if (t) prefs.kind = t.dataset.tool;
  else if (c) prefs[prefs.kind].color = c.dataset.color;
  else if (s) prefs[prefs.kind].size = +s.dataset.size;
  else return;
  renderTools();
});

$('#undo').addEventListener('click', () => viewer.undo());
$('#redo').addEventListener('click', () => viewer.redo());
$('#zin').addEventListener('click', () => viewer.zoomBy(1.25));
$('#zout').addEventListener('click', () => viewer.zoomBy(0.8));
$('#zfit').addEventListener('click', () => viewer.zoomFit());
$('#clear').addEventListener('click', async () => {
  if (await ask('지금 보고 있는 페이지의 필기를 모두 지울까요? (실행 취소로 되돌릴 수 있어요)', '지우기')) viewer.clearPage();
});

document.addEventListener('keydown', (e) => {
  if (!current || e.target.closest('input, dialog')) return;
  const mod = e.ctrlKey || e.metaKey;
  if (mod && e.key.toLowerCase() === 'z') {
    e.preventDefault();
    e.shiftKey ? viewer.redo() : viewer.undo();
  } else if (mod && e.key.toLowerCase() === 'y') {
    e.preventDefault();
    viewer.redo();
  } else if (!mod) {
    const map = { h: 'hand', p: 'pen', l: 'hl', e: 'eraser' };
    if (map[e.key]) {
      prefs.kind = map[e.key];
      renderTools();
    }
  }
});

// ---------- 안내 창 (alert/confirm 대신) ----------
function ask(text, ok = '확인') {
  const d = $('#dialog');
  $('#dmsg').textContent = text;
  $('#dok').textContent = ok;
  $('#dinput').hidden = true;
  d.showModal();
  return new Promise((r) => d.addEventListener('close', () => r(d.returnValue === 'ok'), { once: true }));
}
function askText(text) {
  const d = $('#dialog');
  const input = $('#dinput');
  $('#dmsg').textContent = text;
  $('#dok').textContent = '열기';
  input.hidden = false;
  input.value = '';
  d.showModal();
  input.focus();
  return new Promise((r) => d.addEventListener('close', () => r(d.returnValue === 'ok' ? input.value : null), { once: true }));
}

let toastTimer = 0;
function toast(msg) {
  const t = $('#toast');
  t.textContent = msg;
  t.hidden = false;
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => (t.hidden = true), 4500);
}

function busy(msg) {
  const b = $('#busy');
  b.hidden = !msg;
  if (msg) $('#busymsg').textContent = msg;
}

// ---------- 아이콘 ----------
function icon(name) {
  const p = {
    trash: 'M4 7h16M9 7V4h6v3M6 7l1 13h10l1-13M10 11v6M14 11v6',
  }[name];
  return `<svg viewBox="0 0 24 24" aria-hidden="true"><path d="${p}"/></svg>`;
}

// ---------- 시작 ----------
if (location.hash === '#reader') history.replaceState(null, '', location.pathname + location.search);
renderTools();
renderLibrary();
showView('library');
