/* Editor UI — backend-agnostic. Talks to one of window.EditorBackends
   (soil | tauri | webdav | http). Loaded after highlight.min.js and the
   backend scripts. */
(function () {
  'use strict';

  const $ = id => document.getElementById(id);
  const codeTA = $('code');
  const codeHL = document.querySelector('#codeHighlight code');
  const lineNumbers = $('lineNumbers');
  const main = document.querySelector('main');
  const tree = $('treeList');
  const saveBtn = $('saveBtn');
  const openBtn = $('openBtn');
  const webdavBtn = $('webdavBtn');
  const fileInput = $('fileInput');
  const workingEl = $('working');
  const separator = document.querySelector('.separator');
  const BE = window.EditorBackends || {};

  const imgView = document.createElement('img');
  imgView.id = 'imgView';
  main.appendChild(imgView);

  const fileInfoEl = $('fileInfo');
  const recentEl = $('recentList');

  const toastEl = document.createElement('div');
  toastEl.id = 'toast';
  document.querySelector("header").children[1].appendChild(toastEl);
  let toastT;
  function toast(m) {
    toastEl.textContent = m;
    toastEl.classList.add('show');
    clearTimeout(toastT);
    toastT = setTimeout(() => toastEl.classList.remove('show'), 2400);
  }

  const IMG_EXT = /\.(png|jpe?g|gif|webp|avif|bmp|ico)$/i;
  let backend = null;
  let currentPath = null;
  let selPath = null;        // selected tree node — a file OR a folder (for remove / move)
  let activeDir = '';        // target for import / ＋file / ＋dir — set by clicking a folder
  let dirty = false;
  let objURL = null;

  function setActiveDir(p) {
    activeDir = p || '';
    tree.querySelectorAll('span.curdir').forEach(s => s.classList.remove('curdir'));
    if (activeDir) {
      const hit = tree.querySelector('span.d[data-path="' + CSS.escape(activeDir) + '"]');
      if (hit) hit.classList.add('curdir');
    }
  }
  const join = (dir, name) => (dir ? dir + '/' : '') + name;

  function setWorking() {
    const label = currentPath == null ? ''
      : ((backend && backend.name && backend.name !== 'device') ? backend.name + ' · ' : '') + currentPath;
    workingEl.textContent = label;
    workingEl.title = label;
    workingEl.classList.toggle('dirty', dirty && currentPath != null);
  }
  const dirOf = p => (p && p.includes('/') ? p.slice(0, p.lastIndexOf('/')) : '');

  /* ---------- File panel + Recent list ---------- */
  function renderFileInfo() {
    if (currentPath == null) { fileInfoEl.textContent = '— no file —'; return; }
    const where = (backend && backend.name || '?') + (backend && !backend.writable ? '  (read-only)' : '');
    const body = main.dataset.view === 'image'
      ? '<b>type</b>  image'
      : '<b>lines</b> ' + codeTA.value.split('\n').length + '   <b>chars</b> ' + codeTA.value.length;
    fileInfoEl.innerHTML = '<b>path</b>  ' + currentPath + '\n<b>where</b> ' + where + '\n' + body;
  }
  const recentKey = () => 'editor.recent.' + ((backend && backend.name) || 'x');
  function loadRecent() { try { return JSON.parse(localStorage.getItem(recentKey()) || '[]'); } catch (e) { return []; } }
  function renderRecent() {
    recentEl.innerHTML = '';
    for (const p of loadRecent()) {
      const li = document.createElement('li');
      li.textContent = p;
      li.title = p;
      li.addEventListener('click', () => openFile(p));
      recentEl.appendChild(li);
    }
  }
  function pushRecent(path) {
    let r = loadRecent().filter(p => p !== path);
    r.unshift(path);
    r = r.slice(0, 12);
    try { localStorage.setItem(recentKey(), JSON.stringify(r)); } catch (e) {}
    renderRecent();
  }

  /* ---------- syntax overlay / line numbers ---------- */
  function highlightCode() {
    const r = hljs.highlightAuto(codeTA.value, ['xml', 'javascript', 'css', 'json']);
    codeHL.className = 'hljs language-' + (r.language || 'plaintext');
    codeHL.innerHTML = r.value;
    syncCodeScroll();
  }
  function updateLineNumbers() {
    const lines = codeTA.value.split('\n').length;
    main.style.setProperty('--gutter-w', (String(lines).length + 1.5) + 'ch');
    let out = '';
    for (let i = 1; i <= lines; i++) out += i + '\n';
    lineNumbers.textContent = out;
  }
  function syncCodeScroll() {
    codeHL.parentElement.scrollTop = codeTA.scrollTop;
    codeHL.parentElement.scrollLeft = codeTA.scrollLeft;
    lineNumbers.scrollTop = codeTA.scrollTop;
  }
  codeTA.addEventListener('input', () => {
    highlightCode();
    updateLineNumbers();
    renderFileInfo();
    if (currentPath != null && !dirty) { dirty = true; setWorking(); }
  });
  codeTA.addEventListener('scroll', syncCodeScroll);
  codeTA.addEventListener('keydown', e => {
    if (e.key !== 'Tab') return;
    e.preventDefault();
    const s = codeTA.selectionStart, en = codeTA.selectionEnd, v = codeTA.value;
    const lineFrom = v.lastIndexOf('\n', s - 1) + 1;
    if (s === en && !e.shiftKey) {
      codeTA.setRangeText('  ', s, s, 'end');
    } else {
      const seg = v.slice(lineFrom, en);
      codeTA.setRangeText(
        e.shiftKey ? seg.replace(/^( {1,2}|\t)/gm, '') : seg.replace(/^/gm, '  '),
        lineFrom, en, 'select',
      );
    }
    highlightCode();
    updateLineNumbers();
  });

  /* ---------- layout: sidebar resize / fullscreen / mode ---------- */
  let navDrag = null;
  separator.addEventListener('pointerdown', e => {
    navDrag = { startX: e.clientX, startWidth: document.querySelector('nav').getBoundingClientRect().width };
    separator.setPointerCapture(e.pointerId);
    document.body.style.cursor = 'col-resize';
    document.body.style.userSelect = 'none';
  });
  separator.addEventListener('pointermove', e => {
    if (!navDrag) return;
    const w = Math.min(Math.max(navDrag.startWidth + (navDrag.startX - e.clientX), 220), window.innerWidth * 0.6);
    document.body.style.gridTemplateColumns = `1fr auto ${w}px`;
  });
  const endDrag = () => {
    navDrag = null;
    document.body.style.cursor = '';
    document.body.style.userSelect = '';
  };
  separator.addEventListener('pointerup', endDrag);
  separator.addEventListener('pointercancel', endDrag);

  window.toggle_side = () => {
    document.body.dataset.mode = document.body.dataset.mode === 'editor' ? '' : 'editor';
  };
  window.fullscreen = async () => {
    if (window.__TAURI__ && window.__TAURI__.window) {
      const win = window.__TAURI__.window.getCurrentWindow();
      win.setFullscreen(!(await win.isFullscreen()));
    } else if (document.fullscreenElement) {
      document.exitFullscreen();
    } else {
      document.documentElement.requestFullscreen();
    }
  };
  window.showOverlay = id => {
    $('overlay').dataset.overlay = 'show';
    $(id).dataset.overlay = 'show';
  };
  window.closeOverlay = () => {
    $('overlay').dataset.overlay = 'none';
    document.querySelectorAll('#overlay>div').forEach(x => (x.dataset.overlay = 'none'));
  };

  /* ---------- dir tree ---------- */
  function markSelected(path) {
    tree.querySelectorAll('span.sel').forEach(s => s.classList.remove('sel'));
    const hit = tree.querySelector('span[data-path="' + CSS.escape(path) + '"]');
    if (hit) hit.classList.add('sel');
  }

  async function buildTree(dir, container) {
    let items = [];
    try { items = await backend.list(dir); } catch (e) { toast('list failed: ' + e.message); }
    items = items
      .filter(it => it.name !== '.DS_Store')
      .sort((a, b) => ((b.dir ? 1 : 0) - (a.dir ? 1 : 0)) || a.name.localeCompare(b.name));
    container.innerHTML = '';
    for (const it of items) {
      const li = document.createElement('li');
      const span = document.createElement('span');
      span.textContent = it.name;
      span.className = it.dir ? 'd' : 'f';
      span.dataset.path = it.path;
      li.appendChild(span);
      if (it.dir) {
        const sub = document.createElement('ul');
        sub.hidden = true;
        li.appendChild(sub);
        span.addEventListener('click', async () => {
          setActiveDir(it.path);                         // this folder is now the import / new target
          selPath = it.path;                             // …and the target for remove / move
          markSelected(it.path);
          if (!sub.dataset.loaded || !sub.children.length) {
            await buildTree(it.path, sub);
            sub.dataset.loaded = '1';
            if (!sub.children.length) {
              const e = document.createElement('li');
              e.textContent = '(empty)';
              e.style.opacity = '.5';
              sub.appendChild(e);
            }
            sub.hidden = false;
          } else {
            sub.hidden = !sub.hidden;
          }
          li.classList.toggle('dir-open', !sub.hidden);
        });
      } else {
        span.addEventListener('click', () => openFile(it.path));
      }
      container.appendChild(li);
    }
  }
  function refresh() { return buildTree('', tree); }

  /* ---------- open / save ---------- */
  async function openFile(path) {
    currentPath = path;
    selPath = path;
    setActiveDir(dirOf(path));   // opening a file makes its folder the active target
    dirty = false;
    setWorking();
    markSelected(path);
    toast(path);
    if (objURL) { URL.revokeObjectURL(objURL); objURL = null; }

    if (IMG_EXT.test(path)) {
      let src = backend.fileURL ? backend.fileURL(path) : null;
      if (!src) {
        try {
          objURL = URL.createObjectURL(new Blob([await backend.readBytes(path)]));
          src = objURL;
        } catch (e) { toast('open failed: ' + e.message); return; }
      }
      imgView.src = src;
      main.dataset.view = 'image';
      renderFileInfo();
      pushRecent(path);
      return;
    }

    main.dataset.view = 'text';
    let text;
    try { text = await backend.read(path); } catch (e) { toast('open failed: ' + e.message); return; }
    codeTA.value = text;
    dirty = false;
    setWorking();
    highlightCode();
    updateLineNumbers();
    renderFileInfo();
    pushRecent(path);
    codeTA.scrollTop = 0;
  }

  async function save() {
    if (currentPath == null) return toast('no file open');
    if (main.dataset.view === 'image') return toast('image — nothing to save');
    if (!backend.writable) return toast((backend.name || 'this source') + ' is read-only');
    try {
      await backend.write(currentPath, codeTA.value);
      dirty = false;
      setWorking();
      toast('saved  ' + currentPath);
      markSelected(currentPath);
      codeTA.focus();
    } catch (e) { toast('save failed: ' + e.message); }
  }
  if (saveBtn) saveBtn.addEventListener('click', save);
  document.addEventListener('keydown', e => {
    if ((e.ctrlKey || e.metaKey) && (e.key === 's' || e.key === 'S')) { e.preventDefault(); save(); }
  });

  /* ---------- find / replace ---------- */
  const findInput = $('find_text');
  const replaceInput = $('replace_with');
  const LINE_H = 18;   // must match `main textarea { line-height }` in index.html
  const escRe = s => s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');

  function scrollSelIntoView() {
    const line = codeTA.value.slice(0, codeTA.selectionStart).split('\n').length;
    const top = (line - 1) * LINE_H;
    if (top < codeTA.scrollTop || top > codeTA.scrollTop + codeTA.clientHeight - LINE_H * 2)
      codeTA.scrollTop = Math.max(0, top - LINE_H * 3);
    syncCodeScroll();
  }
  function findNext(backward) {
    const term = findInput.value;
    if (!term) return false;
    const hay = codeTA.value.toLowerCase();
    const needle = term.toLowerCase();
    let idx;
    if (backward) {
      idx = hay.lastIndexOf(needle, Math.max(0, codeTA.selectionStart - 1));
      if (idx < 0) idx = hay.lastIndexOf(needle);
    } else {
      idx = hay.indexOf(needle, codeTA.selectionEnd);
      if (idx < 0) idx = hay.indexOf(needle);
    }
    if (idx < 0) { toast('no match'); return false; }
    codeTA.focus();
    codeTA.setSelectionRange(idx, idx + term.length);
    scrollSelIntoView();
    return true;
  }
  function replaceOne() {
    if (main.dataset.view === 'image') return toast('image — nothing to edit');
    const term = findInput.value;
    if (!term) return;
    const sel = codeTA.value.slice(codeTA.selectionStart, codeTA.selectionEnd);
    if (sel.length && sel.toLowerCase() === term.toLowerCase()) {
      codeTA.setRangeText(replaceInput.value, codeTA.selectionStart, codeTA.selectionEnd, 'end');
      codeTA.dispatchEvent(new Event('input'));
    }
    findNext(false);
  }
  function replaceAll() {
    if (main.dataset.view === 'image') return toast('image — nothing to edit');
    const term = findInput.value;
    if (!term) return;
    let n = 0;
    codeTA.value = codeTA.value.replace(new RegExp(escRe(term), 'gi'), () => (n++, replaceInput.value));
    if (!n) return toast('no match');
    codeTA.dispatchEvent(new Event('input'));
    toast(n + ' replaced');
  }

  const tb = document.querySelector('.toolbar');
  if (tb) {
    const byIcon = c => { const i = tb.querySelector('.ic.' + c); return i ? i.closest('button') : null; };
    [byIcon('find'), byIcon('down')].forEach(b => b && (b.onclick = () => findNext(false)));
    const up = byIcon('up'); if (up) up.onclick = () => findNext(true);
    const rs = tb.querySelector('[data-replace="sel"]'); if (rs) rs.onclick = replaceOne;
    const ra = tb.querySelector('[data-replace="all"]'); if (ra) ra.onclick = replaceAll;
    findInput.addEventListener('keydown', e => {
      if (e.key === 'Enter') { e.preventDefault(); findNext(e.shiftKey); }
    });
    replaceInput.addEventListener('keydown', e => {
      if (e.key === 'Enter') { e.preventDefault(); replaceOne(); }
    });
  }
  document.addEventListener('keydown', e => {
    if ((e.ctrlKey || e.metaKey) && (e.key === 'f' || e.key === 'F')) {
      e.preventDefault(); findInput.focus(); findInput.select();
    }
  });

  /* ---------- tree header buttons + new file/dir ---------- */
  const summary = tree.closest('details').querySelector('summary');
  summary.querySelectorAll('button').forEach(b => {
    const ic = b.querySelector('i');
    if (!ic) return;
    if (ic.classList.contains('refresh')) {
      b.onclick = e => { e.preventDefault(); refresh(); };
    } else if (ic.classList.contains('remove')) {
      b.onclick = async e => {
        e.preventDefault();
        const target = selPath || currentPath;
        if (target == null) return toast('select a file or folder');
        if (!backend.writable) return toast('read-only');
        if (!confirm('Delete ' + target + '?')) return;
        try { await backend.remove(target); } catch (err) { return toast('delete failed: ' + err.message); }
        if (target === currentPath || (currentPath && currentPath.indexOf(target + '/') === 0)) {
          currentPath = null;
          dirty = false;
          setWorking();
          codeTA.value = '';
          highlightCode();
          updateLineNumbers();
          renderFileInfo();
        }
        selPath = null;
        refresh();
      };
    }
  });
  function addBtn(label, fn) {
    const b = document.createElement('button');
    b.textContent = label;
    b.onclick = e => { e.preventDefault(); fn(); };
    summary.appendChild(b);
  }
  addBtn('＋file', async () => {
    if (!backend.writable) return toast('read-only');
    const p = prompt('New file:', join(activeDir, 'untitled.txt'));
    if (!p) return;
    try { await backend.write(p, ''); } catch (e) { return toast(e.message); }
    await refresh();
    openFile(p);
  });
  addBtn('＋dir', async () => {
    if (!backend.writable) return toast('read-only');
    const p = prompt('New folder:', join(activeDir, 'newfolder'));
    if (!p) return;
    try { await backend.mkdir(p); } catch (e) { return toast(e.message); }
    refresh();
  });
  addBtn('move', async () => {                 // move / rename the selected file or folder
    const src = selPath || currentPath;
    if (src == null) return toast('select a file or folder');
    if (!backend.writable) return toast('read-only');
    const dest = prompt('Move / rename to:', src);
    if (!dest || dest === src) return;
    try { await backend.rename(src, dest); } catch (e) { return toast('move failed: ' + e.message); }
    if (src === currentPath) { currentPath = dest; setWorking(); renderFileInfo(); }
    selPath = dest;
    setActiveDir(dirOf(dest));
    await refresh();
    markSelected(dest);
    toast('moved → ' + dest);
  });

  /* ---------- "open" button ---------- */
  if (openBtn) {
    openBtn.addEventListener('click', async () => {
      if (BE.tauri && BE.tauri.detect()) {                 // desktop: choose a project folder
        try {
          const nb = await BE.tauri.pickRoot();
          if (nb) await setBackend(nb);
        } catch (e) { toast('open folder failed: ' + e.message); }
        return;
      }
      if (backend && backend.pickImport) {                 // Soil: import device files → active dir
        try {
          const added = await backend.pickImport(activeDir);
          await refresh();
          if (added && added.length) {
            openFile(added[added.length - 1]);
            toast('imported ' + added.length + ' → ' + (activeDir || '(root)'));
          }
        } catch (e) { toast('import failed: ' + e.message); }
        return;
      }
      // browser fallback: load one local file into the buffer
      fileInput.value = '';
      fileInput.onchange = () => {
        const f = fileInput.files[0];
        if (!f) return;
        const r = new FileReader();
        r.onload = () => {
          codeTA.value = r.result;
          dirty = true;
          setWorking();
          highlightCode();
          updateLineNumbers();
        };
        r.readAsText(f);
      };
      fileInput.click();
    });
  }

  /* ---------- WebDav overlay ---------- */
  window.webdavConnect = async url => {
    closeOverlay();
    if (!BE.webdav) return toast('webdav backend not loaded');
    try {
      await setBackend(await BE.webdav.create(url));
      toast('connected ' + url);
    } catch (e) { toast('connect failed: ' + e.message); }
  };

  /* ---------- backend wiring ---------- */
  const EMPTY_BACKEND = {
    name: 'no folder open',
    writable: false,
    async list() { return []; },
    async read() { return ''; },
    async readBytes() { return new Uint8Array(); },
    async write() { throw new Error('open a folder first'); },
    async writeBytes() { throw new Error('open a folder first'); },
    async mkdir() { throw new Error('open a folder first'); },
    async remove() { throw new Error('open a folder first'); },
    async rename() { throw new Error('open a folder first'); },
    fileURL() { return null; },
  };

  async function setBackend(be) {
    backend = be;
    currentPath = null;
    activeDir = '';
    dirty = false;
    codeTA.value = '';
    main.dataset.view = 'text';
    setWorking();
    highlightCode();
    updateLineNumbers();
    renderFileInfo();
    renderRecent();
    await refresh();
  }

  (async function boot() {
    updateLineNumbers();
    highlightCode();

    let pick = 'http';
    if (BE.tauri && BE.tauri.detect()) pick = 'tauri';
    else if (BE.soil && BE.soil.detect()) pick = 'soil';

    if (pick === 'soil' && webdavBtn) webdavBtn.hidden = true; // remote-edit is a desktop/browser feature

    if (pick === 'tauri') {
      backend = EMPTY_BACKEND;
      setWorking();
      toast('open a folder to start');
      return;
    }
    try {
      backend = await BE[pick].create();
    } catch (e) {
      toast(pick + ' init failed: ' + e.message);
      backend = await BE.http.create();
    }
    setWorking();
    renderFileInfo();
    renderRecent();
    await refresh();
  })();
})();
