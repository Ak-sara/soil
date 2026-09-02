/* Backend: the Soil app — window.Soil.fs (read + write) + SAF import. */
(function () {
  const B = (window.EditorBackends = window.EditorBackends || {});

  const fs = () => (window.Soil && window.Soil.fs) || null;
  const enc = p => p.split('/').map(encodeURIComponent).join('/');
  const must = r => { if (r && r.error) throw new Error(r.error); return r; };

  function b64ToBytes(b64) {
    const bin = atob(b64 || '');
    const u8 = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) u8[i] = bin.charCodeAt(i);
    return u8;
  }
  function bytesToB64(u8) {
    let bin = '';
    for (let i = 0; i < u8.length; i++) bin += String.fromCharCode(u8[i]);
    return btoa(bin);
  }

  B.soil = {
    detect: () => !!fs(),
    async create() {
      if (window.Soil) {
        try { window.Soil.pullToRefresh(false); window.Soil.hotReload(false); } catch (e) {}
      }
      return {
        name: 'device',
        writable: true,
        async list(dir) {
          return (fs().list(dir || '') || []).map(e => ({
            name: e.name,
            path: (dir ? dir + '/' : '') + e.name,
            dir: !!e.dir, size: e.size | 0, mtime: e.mtime | 0,
          }));
        },
        async read(p) { return fs().read(p); },
        async readBytes(p) { return b64ToBytes(fs().readBytes(p)); },
        async write(p, text) { must(fs().write(p, text)); },
        async writeBytes(p, u8) { must(fs().writeBytes(p, bytesToB64(u8))); },
        async mkdir(p) { must(fs().mkdir(p)); },
        async remove(p) { must(fs().remove(p)); },
        async rename(a, b) { must(fs().rename(a, b)); },
        fileURL(p) { return '/' + enc(p); },
        /** SAF picker → import the chosen files into `destDir` of the webroot. */
        async pickImport(destDir) {
          const input = document.getElementById('fileInput');
          input.value = '';
          const files = await new Promise(res => {
            const on = () => { input.removeEventListener('change', on); res([...input.files]); };
            input.addEventListener('change', on);
            input.click();
          });
          const added = [];
          for (const f of files) {
            const u8 = new Uint8Array(await f.arrayBuffer());
            const path = (destDir ? destDir + '/' : '') + f.name;
            must(fs().writeBytes(path, bytesToB64(u8)));
            added.push(path);
          }
          return added;
        },
      };
    },
  };
})();
