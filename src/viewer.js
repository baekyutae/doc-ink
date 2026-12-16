// 문서 페이지를 세로로 늘어놓고, 각 페이지 위에 손글씨 레이어를 얹는다.
// 좌표는 문서 페이지 단위(예: A4 = 793.7 x 1122.5)로 저장해서 확대/축소나
// 페이지를 그리는 방식이 바뀌어도 필기 위치가 유지된다.

const GAP = 14; // 페이지 사이 간격(px, 확대 1배 기준)
const PALM = 45; // 접촉 면이 이보다 크면(px) 손바닥으로 보고 무시
const MIN_ZOOM = 0.5;
const MAX_ZOOM = 4;

export function createViewer(scroller, { onPage, onChange, onHistory }) {
  const box = document.createElement('div');
  box.className = 'pages';
  scroller.replaceChildren(box);

  let doc = null; // 렌더러 { pageCount, size(i), render(i, host, cssW), close() }
  let ink = {}; // { [page]: stroke[] }
  let pages = []; // { el, content, canvas, cache, rendered, w, h }
  let zoom = 1;
  let fitW = 0; // 확대 1배일 때 페이지 폭(px)
  let tool = { kind: 'pen', color: '#1b1b1b', width: 2.2 };
  let undo = [];
  let redo = [];
  let penSeen = readFlag('penSeen');

  // ---------- 페이지 배치 ----------
  const io = new IntersectionObserver(
    (entries) => {
      for (const e of entries) {
        const p = pages[+e.target.dataset.i];
        if (!p) continue;
        if (e.isIntersecting) show(p);
        else hide(p);
      }
    },
    { root: scroller, rootMargin: '150% 0px' }
  );

  function pageW(p) {
    return fitW * zoom * (p.w / maxW());
  }
  function maxW() {
    let m = 0;
    for (const p of pages) m = Math.max(m, p.w);
    return m || 1;
  }

  function layout() {
    const avail = scroller.clientWidth - 24;
    fitW = Math.max(200, Math.min(avail, 1000));
    box.style.setProperty('--gap', GAP * zoom + 'px');
    for (const p of pages) {
      const w = pageW(p);
      p.el.style.width = w + 'px';
      p.el.style.height = (w * p.h) / p.w + 'px';
    }
    resizeCanvases();
  }

  let resizeTimer = 0;
  function resizeCanvases(now) {
    clearTimeout(resizeTimer);
    const go = () => {
      for (const p of pages) if (p.rendered) fitCanvas(p);
      // PDF는 확대 후 다시 그려야 선명하다
      if (doc?.kind === 'pdf') for (const p of pages) if (p.rendered) drawContent(p);
    };
    if (now) go();
    else resizeTimer = setTimeout(go, 180);
  }

  function fitCanvas(p) {
    const w = p.el.clientWidth;
    const h = p.el.clientHeight;
    const dpr = Math.min(window.devicePixelRatio || 1, 2);
    // 큰 확대에서 메모리 폭주를 막기 위해 한 변 4096px 상한
    const k = Math.min(dpr, 4096 / Math.max(w, h));
    p.canvas.width = Math.max(1, Math.round(w * k));
    p.canvas.height = Math.max(1, Math.round(h * k));
    p.k = (p.canvas.width / p.w); // 페이지 단위 → 캔버스 픽셀
    p.cache = null;
    paint(p);
  }

  async function drawContent(p) {
    const token = (p.token = (p.token || 0) + 1);
    try {
      await doc.render(p.i, p.content, p.el.clientWidth);
      if (token !== p.token) return;
      p.el.classList.remove('loading');
    } catch (err) {
      p.content.textContent = '이 페이지를 그리지 못했습니다: ' + (err?.message || err);
      p.el.classList.remove('loading');
    }
  }

  function show(p) {
    if (p.rendered) return;
    p.rendered = true;
    drawContent(p);
    fitCanvas(p);
  }

  function hide(p) {
    if (!p.rendered || p === active?.p) return;
    p.rendered = false;
    p.token = (p.token || 0) + 1;
    p.content.replaceChildren();
    p.el.classList.add('loading');
    p.canvas.width = p.canvas.height = 1;
    p.cache = null;
  }

  // ---------- 필기 그리기 ----------
  function strokePath(ctx, s, k) {
    const pts = s.pts;
    ctx.strokeStyle = s.color;
    ctx.lineCap = 'round';
    ctx.lineJoin = 'round';
    if (s.kind === 'hl') {
      ctx.globalAlpha = 0.38;
      ctx.globalCompositeOperation = 'multiply';
    }
    if (pts.length === 1 || !s.pr) {
      ctx.lineWidth = s.width * k;
      ctx.beginPath();
      ctx.moveTo(pts[0][0] * k, pts[0][1] * k);
      if (pts.length === 1) ctx.lineTo(pts[0][0] * k + 0.01, pts[0][1] * k);
      for (let i = 1; i < pts.length - 1; i++) {
        const mx = ((pts[i][0] + pts[i + 1][0]) / 2) * k;
        const my = ((pts[i][1] + pts[i + 1][1]) / 2) * k;
        ctx.quadraticCurveTo(pts[i][0] * k, pts[i][1] * k, mx, my);
      }
      if (pts.length > 1) ctx.lineTo(pts[pts.length - 1][0] * k, pts[pts.length - 1][1] * k);
      ctx.stroke();
    } else {
      // 펜 필압: 구간마다 굵기를 바꾼다
      for (let i = 1; i < pts.length; i++) {
        const a = pts[i - 1];
        const b = pts[i];
        const pr = (a[2] + b[2]) / 2;
        ctx.lineWidth = s.width * k * (0.35 + pr * 1.1);
        ctx.beginPath();
        ctx.moveTo(a[0] * k, a[1] * k);
        ctx.lineTo(b[0] * k, b[1] * k);
        ctx.stroke();
      }
    }
    ctx.globalAlpha = 1;
    ctx.globalCompositeOperation = 'source-over';
  }

  function paint(p, live) {
    const c = p.canvas;
    const ctx = c.getContext('2d');
    if (!p.cache) {
      const off = document.createElement('canvas');
      off.width = c.width;
      off.height = c.height;
      const o = off.getContext('2d');
      for (const s of ink[p.i] || []) strokePath(o, s, p.k);
      p.cache = off;
    }
    ctx.clearRect(0, 0, c.width, c.height);
    ctx.drawImage(p.cache, 0, 0);
    if (live) strokePath(ctx, live, p.k);
  }

  function repaint(i) {
    const p = pages[i];
    if (p?.rendered) {
      p.cache = null;
      paint(p);
    }
  }

  // ---------- 입력 처리 ----------
  // 펜이 한 번이라도 쓰이면 손가락은 스크롤 전용이 된다(진짜 손바닥 무시).
  // 손가락만 되는 기기(갤럭시 탭 A7 등)에서는 한 손가락 = 필기, 두 손가락 = 이동/확대.
  const touches = new Map(); // pointerId → {x, y}
  let active = null; // 진행 중인 필기 { id, p, stroke | erase, t0 }
  let gesture = null; // 두 손가락 또는 손 도구 이동 { ... }
  let fling = 0;

  function pageAt(x, y) {
    const el = document.elementFromPoint(x, y)?.closest?.('.page');
    return el && box.contains(el) ? pages[+el.dataset.i] : null;
  }

  function toPage(p, e) {
    const r = p.el.getBoundingClientRect();
    const s = p.w / r.width;
    return [(e.clientX - r.left) * s, (e.clientY - r.top) * s];
  }

  function isPalm(e) {
    return e.pointerType === 'touch' && (e.width > PALM || e.height > PALM);
  }

  function canDraw(e) {
    if (tool.kind === 'hand') return false;
    if (e.pointerType === 'pen') return true;
    if (e.pointerType === 'mouse') return e.button === 0;
    return !penSeen; // touch
  }

  scroller.addEventListener('pointerdown', (e) => {
    cancelAnimationFrame(fling);
    if (e.pointerType === 'pen' && !penSeen) {
      penSeen = true;
      writeFlag('penSeen', true);
    }
    if (isPalm(e)) return;
    if (e.pointerType === 'touch') touches.set(e.pointerId, { x: e.clientX, y: e.clientY });

    // 두 번째 손가락: 방금 시작한 손가락 필기는 취소하고 이동/확대로 전환
    if (e.pointerType === 'touch' && touches.size >= 2) {
      if (active && active.touch) abortActive();
      startGesture();
      return;
    }
    if (active || gesture) return;

    if (canDraw(e)) {
      const p = pageAt(e.clientX, e.clientY);
      if (!p) return startPan(e);
      scroller.setPointerCapture?.(e.pointerId);
      const [x, y] = toPage(p, e);
      if (tool.kind === 'eraser') {
        active = { id: e.pointerId, p, erase: [], touch: e.pointerType === 'touch' };
        eraseAt(p, x, y);
      } else {
        const pr = e.pointerType === 'pen' && e.pressure > 0;
        const stroke = { kind: tool.kind, color: tool.color, width: tool.width, pr, pts: [[x, y, pr ? e.pressure : 0.5]] };
        active = { id: e.pointerId, p, stroke, touch: e.pointerType === 'touch', t0: e.timeStamp };
        paint(p, stroke);
      }
      e.preventDefault();
      return;
    }
    startPan(e);
  });

  scroller.addEventListener('pointermove', (e) => {
    if (touches.has(e.pointerId)) touches.set(e.pointerId, { x: e.clientX, y: e.clientY });
    if (gesture) return moveGesture(e);
    if (!active || e.pointerId !== active.id) return;
    const list = e.getCoalescedEvents?.() || [e];
    const p = active.p;
    if (active.erase) {
      for (const ev of list) eraseAt(p, ...toPage(p, ev));
      return;
    }
    const pts = active.stroke.pts;
    const minD = 0.6 * (p.w / p.el.clientWidth);
    for (const ev of list) {
      const [x, y] = toPage(p, ev);
      const last = pts[pts.length - 1];
      if (Math.hypot(x - last[0], y - last[1]) < minD) continue;
      pts.push([x, y, active.stroke.pr ? ev.pressure || 0.5 : 0.5]);
    }
    paint(p, active.stroke);
  });

  const end = (e) => {
    touches.delete(e.pointerId);
    if (gesture) {
      if (gesture.pan && gesture.id === e.pointerId) endPan(e);
      else if (!gesture.pan && touches.size < 2) gesture = null;
      return;
    }
    if (!active || e.pointerId !== active.id) return;
    if (e.type === 'pointercancel') return abortActive();
    commitActive();
  };
  scroller.addEventListener('pointerup', end);
  scroller.addEventListener('pointercancel', end);
  scroller.addEventListener('lostpointercapture', (e) => active && e.pointerId === active.id && commitActive());

  function commitActive() {
    const a = active;
    active = null;
    if (!a) return;
    if (a.erase) {
      if (a.erase.length) push({ page: a.p.i, add: [], remove: a.erase });
      return;
    }
    (ink[a.p.i] ||= []).push(a.stroke);
    push({ page: a.p.i, add: [a.stroke], remove: [] });
    repaint(a.p.i);
  }

  function abortActive() {
    const a = active;
    active = null;
    if (!a) return;
    if (a.erase && a.erase.length) {
      (ink[a.p.i] ||= []).push(...a.erase); // 지운 것 되돌리기
    }
    repaint(a.p.i);
  }

  function eraseAt(p, x, y) {
    const r = Math.max(6, tool.width) * (p.w / p.el.clientWidth) * 1.5;
    const list = ink[p.i] || [];
    const keep = [];
    for (const s of list) {
      if (hits(s, x, y, r + s.width / 2)) active.erase.push(s);
      else keep.push(s);
    }
    if (keep.length !== list.length) {
      ink[p.i] = keep;
      repaint(p.i);
    }
  }

  function hits(s, x, y, r) {
    const pts = s.pts;
    if (pts.length === 1) return Math.hypot(pts[0][0] - x, pts[0][1] - y) <= r;
    for (let i = 1; i < pts.length; i++) {
      if (segDist(pts[i - 1], pts[i], x, y) <= r) return true;
    }
    return false;
  }

  function segDist(a, b, x, y) {
    const dx = b[0] - a[0];
    const dy = b[1] - a[1];
    const l = dx * dx + dy * dy;
    let t = l ? ((x - a[0]) * dx + (y - a[1]) * dy) / l : 0;
    t = Math.max(0, Math.min(1, t));
    return Math.hypot(a[0] + t * dx - x, a[1] + t * dy - y);
  }

  // 한 손가락(손 도구)이나 마우스로 끌어서 이동, 놓으면 관성으로 미끄러짐
  function startPan(e) {
    scroller.setPointerCapture?.(e.pointerId);
    gesture = { pan: true, id: e.pointerId, x: e.clientX, y: e.clientY, vx: 0, vy: 0, t: e.timeStamp };
  }

  function endPan() {
    const { vx, vy } = gesture;
    gesture = null;
    let v = [vx, vy];
    const step = () => {
      v = [v[0] * 0.94, v[1] * 0.94];
      if (Math.hypot(...v) < 0.02) return;
      scroller.scrollLeft -= v[0] * 16;
      scroller.scrollTop -= v[1] * 16;
      fling = requestAnimationFrame(step);
    };
    if (!matchMedia('(prefers-reduced-motion: reduce)').matches) fling = requestAnimationFrame(step);
  }

  function startGesture() {
    const [a, b] = [...touches.values()];
    gesture = {
      pan: false,
      d: Math.hypot(a.x - b.x, a.y - b.y),
      cx: (a.x + b.x) / 2,
      cy: (a.y + b.y) / 2,
      z: zoom,
    };
  }

  function moveGesture(e) {
    if (gesture.pan) {
      if (e.pointerId !== gesture.id) return;
      const dx = e.clientX - gesture.x;
      const dy = e.clientY - gesture.y;
      const dt = Math.max(1, e.timeStamp - gesture.t);
      scroller.scrollLeft -= dx;
      scroller.scrollTop -= dy;
      gesture.vx = 0.6 * gesture.vx + 0.4 * (dx / dt);
      gesture.vy = 0.6 * gesture.vy + 0.4 * (dy / dt);
      gesture.x = e.clientX;
      gesture.y = e.clientY;
      gesture.t = e.timeStamp;
      return;
    }
    if (touches.size < 2) return;
    const [a, b] = [...touches.values()];
    const d = Math.hypot(a.x - b.x, a.y - b.y);
    const cx = (a.x + b.x) / 2;
    const cy = (a.y + b.y) / 2;
    scroller.scrollLeft -= cx - gesture.cx;
    scroller.scrollTop -= cy - gesture.cy;
    gesture.cx = cx;
    gesture.cy = cy;
    if (gesture.d > 0) setZoom(gesture.z * (d / gesture.d), cx, cy);
  }

  // ---------- 확대/축소 (기준점 유지) ----------
  function setZoom(z, cx, cy) {
    z = Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, z));
    if (Math.abs(z - zoom) < 0.001) return;
    const r = scroller.getBoundingClientRect();
    const px = (cx ?? r.left + r.width / 2) - r.left;
    const py = (cy ?? r.top + r.height / 2) - r.top;
    const fx = (scroller.scrollLeft + px) / zoom;
    const fy = (scroller.scrollTop + py) / zoom;
    zoom = z;
    layout();
    scroller.scrollLeft = fx * zoom - px;
    scroller.scrollTop = fy * zoom - py;
    onChange?.();
  }

  // 트랙패드/마우스: Ctrl + 휠로 확대
  scroller.addEventListener(
    'wheel',
    (e) => {
      if (!e.ctrlKey) return;
      e.preventDefault();
      setZoom(zoom * Math.exp(-e.deltaY * 0.01), e.clientX, e.clientY);
    },
    { passive: false }
  );

  // ---------- 실행 취소 ----------
  function push(act) {
    undo.push(act);
    if (undo.length > 200) undo.shift();
    redo = [];
    changed();
  }

  function apply(act, reverse) {
    const list = (ink[act.page] ||= []);
    const add = reverse ? act.remove : act.add;
    const rem = new Set(reverse ? act.add : act.remove);
    ink[act.page] = list.filter((s) => !rem.has(s)).concat(add);
    repaint(act.page);
    scrollToPage(act.page, true);
  }

  function changed() {
    onHistory?.(undo.length > 0, redo.length > 0);
    onChange?.(true);
  }

  // ---------- 현재 페이지 ----------
  let lastPage = -1;
  scroller.addEventListener(
    'scroll',
    () => {
      const mid = scroller.scrollTop + scroller.clientHeight / 3;
      let cur = 0;
      for (const p of pages) {
        if (p.el.offsetTop <= mid) cur = p.i;
        else break;
      }
      if (cur !== lastPage) {
        lastPage = cur;
        onPage?.(cur, pages.length);
      }
    },
    { passive: true }
  );

  function scrollToPage(i, onlyIfHidden) {
    const p = pages[i];
    if (!p) return;
    const top = p.el.offsetTop;
    const bottom = top + p.el.offsetHeight;
    if (onlyIfHidden && bottom > scroller.scrollTop && top < scroller.scrollTop + scroller.clientHeight) return;
    scroller.scrollTop = top - 8;
  }

  const ro = new ResizeObserver(() => {
    if (!pages.length) return;
    const ratio = scroller.scrollTop / Math.max(1, box.scrollHeight);
    layout();
    scroller.scrollTop = ratio * box.scrollHeight;
  });
  ro.observe(scroller);

  return {
    async load(renderer, kind, saved, view = {}) {
      this.unload();
      doc = renderer;
      doc.kind = kind;
      ink = saved || {};
      zoom = Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, +view.zoom || 1));
      pages = [];
      const frag = document.createDocumentFragment();
      for (let i = 0; i < doc.pageCount; i++) {
        const { w, h } = doc.size(i);
        const el = document.createElement('div');
        el.className = 'page loading';
        el.dataset.i = i;
        const content = document.createElement('div');
        content.className = 'content';
        const canvas = document.createElement('canvas');
        canvas.className = 'ink';
        el.append(content, canvas);
        frag.append(el);
        pages.push({ i, el, content, canvas, w, h, rendered: false, k: 1 });
      }
      box.replaceChildren(frag);
      layout();
      for (const p of pages) io.observe(p.el);
      scroller.scrollTop = 0;
      lastPage = -1;
      const start = Math.min(Math.max(0, +view.page || 0), pages.length - 1);
      if (start > 0) scrollToPage(start);
      onPage?.(start, pages.length);
      lastPage = start;
      onHistory?.(false, false);
    },
    unload() {
      io.disconnect();
      doc?.close();
      doc = null;
      pages = [];
      undo = [];
      redo = [];
      active = null;
      gesture = null;
      touches.clear();
      box.replaceChildren();
    },
    setTool(t) {
      tool = { ...tool, ...t };
      scroller.dataset.tool = tool.kind;
    },
    undo() {
      const a = undo.pop();
      if (!a) return;
      apply(a, true);
      redo.push(a);
      changed();
    },
    redo() {
      const a = redo.pop();
      if (!a) return;
      apply(a, false);
      undo.push(a);
      changed();
    },
    zoomBy(f) {
      setZoom(zoom * f);
    },
    zoomFit() {
      setZoom(1);
    },
    get zoom() {
      return zoom;
    },
    get ink() {
      return ink;
    },
    get page() {
      return Math.max(0, lastPage);
    },
    clearPage(i = lastPage) {
      const list = ink[i] || [];
      if (!list.length) return;
      ink[i] = [];
      push({ page: i, add: [], remove: list });
      repaint(i);
    },
    resetPenDetection() {
      penSeen = false;
      writeFlag('penSeen', false);
    },
    get penSeen() {
      return penSeen;
    },
    goto: scrollToPage,
  };
}

function readFlag(k) {
  try {
    return localStorage.getItem('doc-ink:' + k) === '1';
  } catch {
    return false;
  }
}
function writeFlag(k, v) {
  try {
    localStorage.setItem('doc-ink:' + k, v ? '1' : '0');
  } catch {
    /* 저장 불가 */
  }
}
