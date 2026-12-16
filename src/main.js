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
  const d = {
    kind: 'pen',
    pen: { color: '#1b1b1b', size: 1 },
    hl: { color: '#ffe14d', size: 1 },
    eraser: { size: 1 },
    folder: 'all',
    sort: 'opened',
  };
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
const baseName = (n) => n.replace(/\.(hwpx?|pdf)$/i, '');

// ---------- 문서 목록 ----------
let folders = [];

async function renderLibrary() {
  const [docs, fl] = await Promise.all([store.listDocs(), store.listFolders()]);
  folders = fl;
  if (prefs.folder !== 'all' && prefs.folder !== '' && !folders.some((f) => f.id === prefs.folder)) prefs.folder = 'all';

  // 폴더 칩
  const count = (id) => docs.filter((d) => (id === 'all' ? true : (d.folder || '') === id)).length;
  const chips = [
    ['all', '전체'],
    ...folders.map((f) => [f.id, f.name]),
    ...(folders.length && count('') ? [['', '폴더 없음']] : []),
  ];
  $('#folders').innerHTML =
    chips
      .map(
        ([id, name]) =>
          `<button class="chip" role="tab" data-folder="${esc(id)}" aria-selected="${prefs.folder === id}">${esc(name)} <small>${count(id)}</small></button>`
      )
      .join('') +
    (prefs.folder !== 'all' && prefs.folder !== ''
      ? `<button class="chip icon" data-folder-menu aria-label="이 폴더 관리">${icon('more')}</button>`
      : '') +
    `<button class="chip add" data-new-folder>${icon('plus')}새 폴더</button>`;

  // 거르기와 정렬
  const q = $('#q').value.trim().toLowerCase();
  const list = docs
    .filter((d) => prefs.folder === 'all' || (d.folder || '') === prefs.folder)
    .filter((d) => !q || d.name.toLowerCase().includes(q));
  const by = {
    opened: (a, b) => b.openedAt - a.openedAt,
    inked: (a, b) => (b.inkedAt || 0) - (a.inkedAt || 0) || b.openedAt - a.openedAt,
    added: (a, b) => b.addedAt - a.addedAt,
    name: (a, b) => a.name.localeCompare(b.name, 'ko', { numeric: true }),
  }[prefs.sort];
  list.sort(by);

  const fname = (id) => folders.find((f) => f.id === id)?.name;
  $('#docs').innerHTML = list
    .map((d) => {
      const bits = [d.pages ? d.pages + '쪽' : '', d.inkPages ? `필기 ${d.inkPages}쪽` : '', prefs.folder === 'all' && fname(d.folder)]
        .filter(Boolean)
        .map(esc)
        .join(' · ');
      const resume = d.lastPage > 0 ? `<span class="resume">${esc(d.lastPage + 1)}쪽부터 이어 보기</span>` : '';
      return `<li class="card">
        <button class="doc" data-id="${esc(d.id)}">
          <span class="thumb">${d.thumb ? `<img src="${esc(d.thumb)}" alt="" loading="lazy" />` : ''}<span class="badge ${d.type}">${d.type === 'pdf' ? 'PDF' : '한글'}</span></span>
          <span class="name">${esc(d.name)}</span>
          <span class="meta">${bits}</span>
          <span class="meta">${esc(when(d.openedAt))}에 열어 봄</span>
          ${resume}
        </button>
        <button class="menu" data-menu="${esc(d.id)}" aria-label="${esc(d.name)} 메뉴">${icon('more')}</button>
      </li>`;
    })
    .join('');

  const empty = !list.length;
  $('#empty').hidden = !empty;
  $('#emptymsg').innerHTML = docs.length
    ? q
      ? '검색한 이름의 문서가 없어요.'
      : '이 폴더는 비어 있어요. 이 폴더를 보고 있을 때 <b>문서 추가</b>를 하면 이 폴더에 들어가요.'
    : '아직 문서가 없어요. 위의 <b>문서 추가</b>로 시나리오 파일을 골라 보세요.';
  $('#sort').value = prefs.sort;
  if (!(await store.isPersistent())) $('#warn').hidden = false;
  showUsage();
}

async function showUsage() {
  const u = await store.usage();
  if (!u?.usage) return ($('#usage').textContent = '');
  const persisted = await navigator.storage?.persisted?.().catch(() => false);
  $('#usage').textContent =
    `사용 중 ${mb(u.usage)}` + (persisted ? ' · 저장 공간 보호됨' : ' · 저장 공간이 부족하면 브라우저가 지울 수 있어요');
}
const mb = (n) => (n < 1048576 ? Math.max(1, Math.round(n / 1024)) + 'KB' : (n / 1048576).toFixed(1) + 'MB');

function when(t) {
  const d = new Date(t);
  const now = new Date();
  const hm = d.toLocaleTimeString('ko-KR', { hour: 'numeric', minute: '2-digit' });
  if (d.toDateString() === now.toDateString()) return '오늘 ' + hm;
  const y = new Date(now);
  y.setDate(now.getDate() - 1);
  if (d.toDateString() === y.toDateString()) return '어제 ' + hm;
  return d.toLocaleDateString('ko-KR', { month: 'long', day: 'numeric' });
}

$('#q').addEventListener('input', () => renderLibrary());
$('#sort').addEventListener('change', (e) => {
  prefs.sort = e.target.value;
  savePrefs();
  renderLibrary();
});

$('#folders').addEventListener('click', async (e) => {
  const chip = e.target.closest('[data-folder]');
  if (chip) {
    prefs.folder = chip.dataset.folder;
    savePrefs();
    return renderLibrary();
  }
  if (e.target.closest('[data-new-folder]')) {
    const f = await newFolder();
    if (f) {
      prefs.folder = f.id;
      savePrefs();
      renderLibrary();
    }
    return;
  }
  if (e.target.closest('[data-folder-menu]')) folderMenu(prefs.folder);
});

async function newFolder() {
  const name = (await askText('새 폴더 이름 (예: 2026 걷기대회)', { ok: '만들기' }))?.trim();
  if (!name) return null;
  const f = { id: 'f' + Date.now().toString(36), name: name.slice(0, 60), createdAt: Date.now() };
  await store.putFolder(f);
  return f;
}

async function folderMenu(id) {
  const f = folders.find((x) => x.id === id);
  if (!f) return;
  const act = await sheet(f.name, [
    ['rename', '폴더 이름 바꾸기'],
    ['backup', '이 폴더 백업 저장'],
    ['delete', '폴더 삭제 (문서는 남아요)', 'danger'],
  ]);
  if (act === 'rename') {
    const name = (await askText('폴더 이름', { value: f.name, ok: '바꾸기' }))?.trim();
    if (name) await store.putFolder({ ...f, name: name.slice(0, 60) });
  } else if (act === 'backup') {
    const ids = (await store.listDocs()).filter((d) => d.folder === id).map((d) => d.id);
    if (!ids.length) return toast('폴더에 문서가 없어요.');
    await saveBackup(ids, f.name);
  } else if (act === 'delete') {
    if (await ask(`"${f.name}" 폴더를 삭제할까요? 안에 있던 문서는 "폴더 없음"으로 옮겨집니다.`, '삭제')) {
      await store.deleteFolder(id);
      prefs.folder = 'all';
      savePrefs();
    }
  }
  renderLibrary();
}

$('#docs').addEventListener('click', async (e) => {
  const m = e.target.closest('[data-menu]');
  if (m) return docMenu(m.dataset.menu);
  const btn = e.target.closest('[data-id]');
  if (btn) openDoc(btn.dataset.id);
});

async function docMenu(id) {
  const doc = await store.getDoc(id);
  if (!doc) return;
  const act = await sheet(doc.name, [
    ['open', '열기'],
    ['rename', '이름 바꾸기'],
    ['move', '폴더로 옮기기'],
    ['backup', '이 문서 백업 저장 (필기 포함)'],
    ['delete', '삭제', 'danger'],
  ]);
  if (act === 'open') return openDoc(id);
  if (act === 'rename') {
    const ext = doc.name.match(/\.(hwpx?|pdf)$/i)?.[0] || '';
    const name = (await askText('문서 이름', { value: baseName(doc.name), ok: '바꾸기' }))?.trim();
    if (name) await store.putDoc({ ...doc, name: name.slice(0, 120) + ext });
  } else if (act === 'move') {
    const target = await sheet('어느 폴더로 옮길까요?', [
      ...folders.map((f) => [f.id, f.name + (f.id === doc.folder ? ' (지금 폴더)' : '')]),
      ['', '폴더 없음'],
      ['__new', '새 폴더 만들기'],
    ]);
    if (target === null) return;
    let fid = target;
    if (target === '__new') fid = (await newFolder())?.id;
    if (fid !== undefined) await store.putDoc({ ...doc, folder: fid });
  } else if (act === 'backup') {
    await saveBackup([id], baseName(doc.name));
  } else if (act === 'delete') {
    if (await ask(`"${doc.name}"와 필기를 이 기기에서 삭제할까요? 되돌릴 수 없어요.`, '삭제')) await store.deleteDoc(id);
  }
  renderLibrary();
}

// ---------- 파일 추가 ----------
for (const input of [$('#file'), $('#file2')]) {
  input.addEventListener('change', async () => {
    const files = [...(input.files || [])];
    input.value = '';
    if (files.length) importFiles(files, input.id === 'file2');
  });
}

// 끌어다 놓기 (PC에서 테스트할 때)
document.addEventListener('dragover', (e) => e.preventDefault());
document.addEventListener('drop', (e) => {
  e.preventDefault();
  const files = [...(e.dataTransfer?.files || [])];
  if (files.length) importFiles(files);
});

async function importFiles(files, openFirst = false) {
  store.persist().then(showUsage);
  const existing = await store.listDocs();
  const folder = prefs.folder === 'all' ? '' : prefs.folder;
  const added = [];
  let skipped = 0;
  for (const f of files) {
    const bytes = await f.arrayBuffer();
    const type = sniff(bytes, f.name);
    if (!type) {
      skipped++;
      continue;
    }
    const name = cleanName(f.name);
    // 같은 이름·같은 크기 파일은 이미 있는 문서로 본다(중복 방지, 기존 필기 유지)
    const same = existing.find((d) => d.name === name && d.size === f.size);
    if (same) {
      added.push(same.id);
      continue;
    }
    const id = 'd' + Date.now().toString(36) + Math.random().toString(36).slice(2, 7);
    const doc = { id, name, type, size: f.size, addedAt: Date.now(), openedAt: Date.now(), pages: 0, folder, lastPage: 0, inkPages: 0 };
    await store.putFile(id, bytes);
    await store.putDoc(doc);
    existing.push(doc);
    added.push(id);
  }
  if (skipped) toast(`${skipped}개 파일은 한글(hwp, hwpx)이나 PDF가 아니라서 건너뛰었어요.`);
  if (added.length === 1 || (openFirst && added.length)) return openDoc(added[0]);
  if (added.length) toast(`문서 ${added.length}개를 추가했어요.`);
  renderLibrary();
}

// 다른 앱의 "공유"로 받은 파일 (홈 화면에 설치한 경우, 서비스 워커가 보관해 둔 것)
async function takeShared() {
  try {
    if (!('caches' in window) || !new URLSearchParams(location.search).has('shared')) return;
    history.replaceState(null, '', location.pathname);
    const cache = await caches.open('doc-ink-share');
    const files = [];
    for (const req of await cache.keys()) {
      const res = await cache.match(req);
      const name = decodeURIComponent(res.headers.get('x-name') || 'shared');
      files.push(new File([await res.blob()], name));
      await cache.delete(req);
    }
    if (files.length) importFiles(files);
  } catch {
    /* 공유 받은 파일 없음 */
  }
}

// ---------- 문서 보기 ----------
let current = null; // { doc, renderer }
const viewer = createViewer($('#scroller'), {
  onPage: (i, n) => {
    $('#pageno').textContent = n ? `${i + 1} / ${n}` : '';
    if (current) scheduleView();
  },
  onChange: (inked) => (inked ? scheduleSave() : scheduleView()),
  onHistory: (u, r) => {
    $('#undo').disabled = !u;
    $('#redo').disabled = !r;
  },
});

async function openDoc(id) {
  const doc = await store.getDoc(id);
  if (!doc) return toast('문서를 찾을 수 없어요.');
  const bytes = await store.getFile(id);
  if (!bytes) return toast('문서 파일이 이 기기에 없어요. 백업에서 다시 불러와 주세요.');
  if (current) closeDoc(true);
  current = { doc };
  $('#title').textContent = doc.name;
  $('#saved').textContent = '';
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
    if (current?.doc.id !== id) return r.close();
    current.renderer = r;
    const ink = await store.getInk(id);
    await viewer.load(r, doc.type, ink, { page: doc.lastPage, zoom: doc.zoom });
    doc.pages = r.pageCount;
    doc.openedAt = Date.now();
    await patchDoc(id, { pages: doc.pages, openedAt: doc.openedAt });
    busy(null);
    if (doc.lastPage > 0) toast(`${doc.lastPage + 1}쪽부터 이어서 봅니다.`);
    if (!doc.thumb) makeThumb(doc, r);
  } catch (err) {
    busy(null);
    console.error(err);
    current = null;
    showView('library');
    toast('문서를 열지 못했어요: ' + (err?.message || err));
    renderLibrary();
  }
}

async function makeThumb(doc, r) {
  try {
    const t = await r.thumb?.(320);
    if (!t) return;
    doc.thumb = t;
    await patchDoc(doc.id, { thumb: t });
  } catch {
    /* 미리보기 없이 진행 */
  }
}

async function openHwpWithPassword(openHwp, bytes, opts) {
  try {
    return await openHwp(bytes, opts);
  } catch (err) {
    const msg = String(err?.message || err);
    if (!/비밀번호|password|암호/i.test(msg)) throw err;
    busy(null);
    const pw = await askText('암호가 걸린 문서예요. 비밀번호를 입력하세요.', { password: true, ok: '열기' });
    if (!pw) throw new Error('비밀번호가 필요합니다');
    busy('여는 중');
    return openHwp(bytes, { ...opts, password: pw });
  }
}

function closeDoc(switching) {
  if (!current) return;
  flushSave();
  flushView();
  viewer.unload();
  current = null;
  if (switching) return;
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
  if (!saveTimer || !current) return;
  clearTimeout(saveTimer);
  saveTimer = 0;
  const ink = viewer.ink;
  const { doc } = current;
  const inkPages = Object.values(ink).filter((l) => l.length).length;
  doc.inkPages = inkPages;
  doc.inkedAt = Date.now();
  Promise.all([store.putInk(doc.id, ink), patchDoc(doc.id, { inkPages, inkedAt: doc.inkedAt })])
    .then(() => {
      if (current?.doc === doc) $('#saved').textContent = '저장됨';
    })
    .catch(() => ($('#saved').textContent = '저장 실패'));
}

// 마지막으로 본 쪽과 확대 배율
let viewTimer = 0;
function scheduleView() {
  clearTimeout(viewTimer);
  viewTimer = setTimeout(flushView, 800);
}
function flushView() {
  clearTimeout(viewTimer);
  if (!current) return;
  const { doc } = current;
  doc.lastPage = viewer.page;
  doc.zoom = Math.round(viewer.zoom * 100) / 100;
  patchDoc(doc.id, { lastPage: doc.lastPage, zoom: doc.zoom });
}

// 문서 정보 일부만 고친다. 동시에 여러 번 불려도 서로 덮어쓰지 않도록 차례로 처리
let patchQueue = Promise.resolve();
function patchDoc(id, patch) {
  patchQueue = patchQueue
    .then(async () => {
      const d = await store.getDoc(id);
      if (d) await store.putDoc({ ...d, ...patch });
    })
    .catch(() => {});
  return patchQueue;
}

document.addEventListener('visibilitychange', () => {
  if (document.hidden) {
    flushSave();
    flushView();
  }
});
window.addEventListener('pagehide', () => {
  flushSave();
  flushView();
});

// ---------- 백업 ----------
async function saveBackup(ids, label) {
  busy('백업 파일 만드는 중');
  try {
    const json = await store.exportBackup(ids);
    const d = new Date();
    const stamp = `${d.getFullYear()}${String(d.getMonth() + 1).padStart(2, '0')}${String(d.getDate()).padStart(2, '0')}`;
    const name = `doc-ink-백업-${(label || '전체').replace(/[\\/:*?"<>|]/g, '_')}-${stamp}.json`;
    const blob = new Blob([json], { type: 'application/json' });
    const a = document.createElement('a');
    a.href = URL.createObjectURL(blob);
    a.download = name;
    document.body.append(a);
    a.click();
    a.remove();
    setTimeout(() => URL.revokeObjectURL(a.href), 60000);
    toast(`백업 파일(${mb(blob.size)})을 저장했어요. 내 파일 > Download 폴더를 확인하세요. 저장되지 않았다면 이 화면에서는 다운로드가 막혀 있는 거예요.`);
  } catch (err) {
    toast('백업을 만들지 못했어요: ' + (err?.message || err));
  } finally {
    busy(null);
  }
}

$('#backup').addEventListener('click', async () => {
  if (!(await store.listDocs()).length) return toast('백업할 문서가 없어요.');
  saveBackup(null, '전체');
});

$('#restore').addEventListener('change', async (e) => {
  const f = e.target.files?.[0];
  e.target.value = '';
  if (!f) return;
  busy('백업 불러오는 중');
  try {
    const n = await store.importBackup(await f.text());
    toast(`문서 ${n}개를 불러왔어요.`);
  } catch (err) {
    toast('백업을 불러오지 못했어요: ' + (err?.message || err));
  } finally {
    busy(null);
    renderLibrary();
  }
});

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
  if (!current || e.target.closest('input, select, dialog')) return;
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

// ---------- 안내 창 (alert/confirm/prompt 대신) ----------
function ask(text, ok = '확인') {
  const d = $('#dialog');
  $('#dmsg').textContent = text;
  $('#dok').textContent = ok;
  $('#dinput').hidden = true;
  d.returnValue = '';
  d.showModal();
  return new Promise((r) => d.addEventListener('close', () => r(d.returnValue === 'ok'), { once: true }));
}
function askText(text, { value = '', ok = '확인', password = false } = {}) {
  const d = $('#dialog');
  const input = $('#dinput');
  $('#dmsg').textContent = text;
  $('#dok').textContent = ok;
  input.type = password ? 'password' : 'text';
  input.hidden = false;
  input.value = value;
  d.returnValue = '';
  d.showModal();
  input.focus();
  input.select();
  return new Promise((r) => d.addEventListener('close', () => r(d.returnValue === 'ok' ? input.value : null), { once: true }));
}
// 선택지 목록 창. 고른 값, 닫으면 null
function sheet(title, items) {
  const d = $('#sheet');
  $('#sheettitle').textContent = title;
  $('#sheetbtns').innerHTML = items
    .map(([v, label, cls]) => `<button value="${esc(v)}" data-v="${esc(v)}" class="${cls || ''}">${esc(label)}</button>`)
    .join('');
  let chosen = null;
  $('#sheetbtns').onclick = (e) => {
    const b = e.target.closest('[data-v]');
    if (b) chosen = b.dataset.v;
  };
  d.showModal();
  return new Promise((r) => d.addEventListener('close', () => r(chosen), { once: true }));
}
$('#sheet').addEventListener('click', (e) => e.target === e.currentTarget && e.currentTarget.close());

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
    more: 'M5 12h.01M12 12h.01M19 12h.01',
    plus: 'M12 5v14M5 12h14',
  }[name];
  return `<svg viewBox="0 0 24 24" aria-hidden="true"><path d="${p}"/></svg>`;
}

// ---------- 홈 화면 설치(앱처럼 쓰기)와 오프라인 ----------
if ('serviceWorker' in navigator && window.top === window && location.protocol === 'https:') {
  navigator.serviceWorker.register('./sw.js').catch(() => {});
}

// ---------- 시작 ----------
if (location.hash === '#reader') history.replaceState(null, '', location.pathname + location.search);
renderTools();
renderLibrary();
showView('library');
takeShared();
