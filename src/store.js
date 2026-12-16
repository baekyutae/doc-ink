// 문서와 필기를 기기(브라우저) 안 IndexedDB에 저장한다.
// docs: 목록용 정보, files: 원본 파일 바이트, ink: 문서별 필기
const DB_NAME = 'doc-ink';
const VERSION = 1;

let dbp = null;
const mem = { docs: new Map(), files: new Map(), ink: new Map() }; // IndexedDB를 못 쓸 때 대체

function open() {
  if (dbp) return dbp;
  dbp = new Promise((resolve) => {
    try {
      const req = indexedDB.open(DB_NAME, VERSION);
      req.onupgradeneeded = () => {
        const db = req.result;
        if (!db.objectStoreNames.contains('docs')) db.createObjectStore('docs', { keyPath: 'id' });
        if (!db.objectStoreNames.contains('files')) db.createObjectStore('files', { keyPath: 'id' });
        if (!db.objectStoreNames.contains('ink')) db.createObjectStore('ink', { keyPath: 'id' });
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

export const isPersistent = async () => !!(await open());

export function listDocs() {
  return run('docs', 'readonly', (s, m) => (s ? s.getAll() : { result: [...m.values()] })).then((list) =>
    (list || []).sort((a, b) => b.openedAt - a.openedAt)
  );
}

export function getDoc(id) {
  return run('docs', 'readonly', (s, m) => (s ? s.get(id) : { result: m.get(id) }));
}

export function putDoc(doc) {
  return run('docs', 'readwrite', (s, m) => (s ? s.put(doc) : m.set(doc.id, doc)));
}

export function getFile(id) {
  return run('files', 'readonly', (s, m) => (s ? s.get(id) : { result: m.get(id) })).then((r) => r?.bytes);
}

export function putFile(id, bytes) {
  return run('files', 'readwrite', (s, m) => (s ? s.put({ id, bytes }) : m.set(id, { id, bytes })));
}

export function getInk(id) {
  return run('ink', 'readonly', (s, m) => (s ? s.get(id) : { result: m.get(id) })).then((r) => r?.pages || {});
}

export function putInk(id, pages) {
  const rec = { id, pages, updatedAt: Date.now() };
  return run('ink', 'readwrite', (s, m) => (s ? s.put(rec) : m.set(id, rec)));
}

export async function deleteDoc(id) {
  await run('docs', 'readwrite', (s, m) => (s ? s.delete(id) : m.delete(id)));
  await run('files', 'readwrite', (s, m) => (s ? s.delete(id) : m.delete(id)));
  await run('ink', 'readwrite', (s, m) => (s ? s.delete(id) : m.delete(id)));
}
