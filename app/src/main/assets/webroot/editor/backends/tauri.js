/* Backend: local filesystem via Tauri (desktop / Vorpal app).
   Needs the fs + dialog plugins registered and `withGlobalTauri: true`
   (so they are reachable as window.__TAURI__.fs / .dialog). UNTESTED here —
   adjust the import style to match your Tauri setup if needed. */
(function () {
  const B = (window.EditorBackends = window.EditorBackends || {});

  const T = () => window.__TAURI__ || {};

  function rooted(root, fs, core) {
    const sep = root.includes('\\') ? '\\' : '/';
    const abs = rel => (rel ? root + sep + rel.split('/').join(sep) : root);
    return {
      name: 'laptop ' + root.split(/[\\/]/).pop(),
      writable: true,
      async list(dir) {
        const entries = await fs.readDir(abs(dir));
        return entries.map(e => ({
          name: e.name,
          path: (dir ? dir + '/' : '') + e.name,
          dir: !!e.isDirectory,
          size: 0, mtime: 0,
        }));
      },
      async read(p) { return fs.readTextFile(abs(p)); },
      async readBytes(p) { return new Uint8Array(await fs.readFile(abs(p))); },
      async write(p, text) { await fs.writeTextFile(abs(p), text); },
      async writeBytes(p, u8) { await fs.writeFile(abs(p), u8); },
      async mkdir(p) { await fs.mkdir(abs(p), { recursive: true }); },
      async remove(p) { await fs.remove(abs(p), { recursive: true }); },
      async rename(a, b) { await fs.rename(abs(a), abs(b)); },
      fileURL(p) { return core && core.convertFileSrc ? core.convertFileSrc(abs(p)) : null; },
    };
  }

  B.tauri = {
    detect: () => !!window.__TAURI__,
    /** Prompt for a folder; returns a backend rooted there, or null if cancelled. */
    async pickRoot() {
      const { fs, dialog, core } = T();
      if (!fs || !dialog) throw new Error('Tauri fs/dialog plugins not available');
      const root = await dialog.open({ directory: true });
      if (!root) return null;
      const be = rooted(root, fs, core);
      be.pickRoot = () => B.tauri.pickRoot();
      return be;
    },
    async create() { return this.pickRoot(); },
  };
})();
