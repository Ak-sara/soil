/* Backend: Soil's /_api/fs/* REST endpoints — read-only (browser over LAN / Apache). */
(function () {
  const B = (window.EditorBackends = window.EditorBackends || {});
  const enc = p => p.split('/').map(encodeURIComponent).join('/');
  const RO = () => { throw new Error('read-only — this source cannot be edited'); };

  B.http = {
    detect: () => location.protocol.startsWith('http'),
    async create() {
      return {
        name: 'lan',
        writable: false,
        async list(dir) {
          const r = await fetch('/_api/fs/list?path=' + encodeURIComponent(dir || ''));
          const items = r.ok ? await r.json() : [];
          return items.map(e => ({
            name: e.name,
            path: (dir ? dir + '/' : '') + e.name,
            dir: !!e.dir, size: e.size | 0, mtime: e.mtime | 0,
          }));
        },
        async read(p) {
          const r = await fetch('/_api/fs/read?path=' + encodeURIComponent(p));
          return r.ok ? r.text() : '';
        },
        async readBytes(p) {
          const r = await fetch('/_api/fs/read?path=' + encodeURIComponent(p));
          return new Uint8Array(await r.arrayBuffer());
        },
        async write() { RO(); },
        async writeBytes() { RO(); },
        async mkdir() { RO(); },
        async remove() { RO(); },
        async rename() { RO(); },
        fileURL(p) { return '/' + enc(p); },
      };
    },
  };
})();
