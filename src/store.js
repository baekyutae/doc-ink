// 문서와 필기를 기기(브라우저) 안 IndexedDB에 저장한다.
// docs: 목록용 정보, files: 원본 파일 바이트, ink: 문서별 필기, folders: 폴더
const DB_NAME = 'doc-ink';
const VERSION = 2;
const STORES = ['docs', 'files', 'ink', 'folders'];

let dbp = null;
const mem = Object.fromEntries(STORES.map((s) => [s, new Map()])); // IndexedDB를 못 쓸 때 대체

function open() {
  if (dbp) return dbp;
  dbp = new Promise((resolve) => {
    try {
      const req = indexedDB.open(DB_NAME, VERSION);
      req.onupgradeneeded = () => {
        const db = req.result;
        for (const s of STORES) if (!db.objectStoreNames.contains(s)) db.createObjectStore(s, { keyPath: 'id' });
      };
      req.onsuccess = () => resolve(req.result);
      req.onerror = () => resolve(null);
      req.onblocked = () => resolve(null);
    } catch {
      resolve(null);
    }
  });
  return dbp;
}

async function run(store, mode, fn) {
  const db = await open();
  if (!db) {
    const r = fn(null, mem[store]);
    return r && !(r instanceof Map) && 'result' in r ? r.result : undefined;
  }
  return new Promise((resolve, reject) => {
    const tx = db.transaction(store, mode);
    const req = fn(tx.objectStore(store), null);
    tx.oncomplete = () => resolve(req && 'result' in req ? req.result : undefined);
    tx.onerror = () => reject(tx.error);
    tx.onabort = () => reject(tx.error);
  });
}

const getAll = (store) => run(store, 'readonly', (s, m) => (s ? s.getAll() : { result: [...m.values()] })).then((l) => l || []);
const get = (store, id) => run(store, 'readonly', (s, m) => (s ? s.get(id) : { result: m.get(id) }));
const put = (store, rec) => run(store, 'readwrite', (s, m) => (s ? s.put(rec) : m.set(rec.id, rec)));
const del = (store, id) => run(store, 'readwrite', (s, m) => (s ? s.delete(id) : m.delete(id)));

export const isPersistent = async () => !!(await open());

export const listDocs = () => getAll('docs');
export const getDoc = (id) => get('docs', id);
export const putDoc = (doc) => put('docs', doc);
export const getFile = (id) => get('files', id).then((r) => r?.bytes);
export const putFile = (id, bytes) => put('files', { id, bytes });
export const getInk = (id) => get('ink', id).then((r) => r?.pages || {});
export const putInk = (id, pages) => put('ink', { id, pages, updatedAt: Date.now() });

export async function deleteDoc(id) {
  await del('docs', id);
  await del('files', id);
  await del('ink', id);
}

export const listFolders = () => getAll('folders').then((l) => l.sort((a, b) => a.name.localeCompare(b.name, 'ko')));
export const putFolder = (f) => put('folders', f);

// 폴더를 지우면 안의 문서는 "폴더 없음"으로 옮긴다(문서는 지우지 않음)
export async function deleteFolder(id) {
  for (const d of await listDocs()) if (d.folder === id) await putDoc({ ...d, folder: '' });
  await del('folders', id);
}

// 브라우저가 저장 공간이 부족할 때 데이터를 지우지 않도록 요청
export async function persist() {
  try {
    if (navigator.storage?.persisted && (await navigator.storage.persisted())) return true;
    return (await navigator.storage?.persist?.()) || false;
  } catch {
    return false;
  }
}

export async function usage() {
  try {
    return await navigator.storage.estimate();
  } catch {
    return null;
  }
}

// ---------- 백업 ----------
// 형식: JSON { app, version, exportedAt, folders, docs: [{ doc, file(base64), ink }] }
const b64 = (buf) => {
  const u = new Uint8Array(buf);
  let s = '';
  for (let i = 0; i < u.length; i += 0x8000) s += String.fromCharCode(...u.subarray(i, i + 0x8000));
  return btoa(s);
};
const unb64 = (s) => {
  const bin = atob(s);
  const u = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) u[i] = bin.charCodeAt(i);
  return u.buffer;
};

export async function exportBackup(ids) {
  const docs = (await listDocs()).filter((d) => !ids || ids.includes(d.id));
  const used = new Set(docs.map((d) => d.folder).filter(Boolean));
  const folders = (await listFolders()).filter((f) => !ids || used.has(f.id));
  const out = [];
  for (const d of docs) {
    const bytes = await getFile(d.id);
    out.push({ doc: d, file: bytes ? b64(bytes) : null, ink: await getInk(d.id) });
  }
  return JSON.stringify({ app: 'doc-ink', version: 1, exportedAt: Date.now(), folders, docs: out });
}

// 같은 문서(같은 id)가 이미 있으면 필기를 백업 쪽으로 덮어쓴다. 결과: 가져온 문서 수
export async function importBackup(text) {
  const data = JSON.parse(text);
  if (data?.app !== 'doc-ink' || !Array.isArray(data.docs)) throw new Error('doc-ink 백업 파일이 아니에요');
  const folders = await listFolders();
  const fmap = {};
  for (const f of data.folders || []) {
    if (typeof f?.id !== 'string' || typeof f?.name !== 'string') continue;
    const same = folders.find((x) => x.id === f.id || x.name === f.name);
    if (same) fmap[f.id] = same.id;
    else {
      await putFolder({ id: f.id, name: f.name, createdAt: f.createdAt || Date.now() });
      fmap[f.id] = f.id;
    }
  }
  let n = 0;
  for (const item of data.docs) {
    const d = item?.doc;
    if (!d || typeof d.id !== 'string' || typeof d.name !== 'string' || !['pdf', 'hwp'].includes(d.type)) continue;
    if (item.file) await putFile(d.id, unb64(item.file));
    else if (!(await getFile(d.id))) continue;
    const doc = {
      id: d.id,
      name: d.name,
      type: d.type,
      size: +d.size || 0,
      addedAt: +d.addedAt || Date.now(),
      openedAt: +d.openedAt || Date.now(),
      inkedAt: +d.inkedAt || 0,
      pages: +d.pages || 0,
      inkPages: +d.inkPages || 0,
      lastPage: +d.lastPage || 0,
      folder: fmap[d.folder] || '',
      thumb: typeof d.thumb === 'string' && d.thumb.startsWith('data:image/') ? d.thumb : '',
    };
    await putDoc(doc);
    if (item.ink && typeof item.ink === 'object') await putInk(d.id, item.ink);
    n++;
  }
  return n;
}
