/* Backend: WebDAV — talks to a remote Soil device (or any WebDAV host) via fetch.
   One recursive PROPFIND (Depth: infinity) feeds the whole tree. */
(function () {
  const B = (window.EditorBackends = window.EditorBackends || {});

  B.webdav = {
    detect: () => false, // only reached via the WebDav button
    async create(url) {
      const base = url.replace(/\/+$/, '') + '/';
      const rootPath = decodeURIComponent(new URL(base).pathname).replace(/\/?$/, '/');
      const u = p => base + p.split('/').map(encodeURIComponent).join('/');
      const parent = p => (p.includes('/') ? p.slice(0, p.lastIndexOf('/')) : '');
      let flat = [];

      async function refresh() {
        const res = await fetch(base, { method: 'PROPFIND', headers: { Depth: 'infinity' } });
        if (!res.ok) throw new Error('PROPFIND ' + res.status);
        const doc = new DOMParser().parseFromString(await res.text(), 'application/xml');
        const out = [];
        for (const r of doc.getElementsByTagNameNS('DAV:', 'response')) {
          const href = r.getElementsByTagNameNS('DAV:', 'href')[0];
          if (!href) continue;
          const isDir = !!r.getElementsByTagNameNS('DAV:', 'collection')[0];
          let p = decodeURIComponent(new URL(href.textContent, base).pathname).replace(/\/$/, '');
          const rel = p.startsWith(rootPath) ? p.slice(rootPath.length) : p.replace(/^\//, '');
          if (!rel) continue; // the collection itself
          const cl = r.getElementsByTagNameNS('DAV:', 'getcontentlength')[0];
          const mt = r.getElementsByTagNameNS('DAV:', 'getlastmodified')[0];
          out.push({
            name: rel.split('/').pop(),
            path: rel,
            dir: isDir,
            size: cl ? +cl.textContent : 0,
            mtime: mt ? Date.parse(mt.textContent) || 0 : 0,
          });
        }
        flat = out;
      }
      await refresh();

      return {
        name: 'remote ' + new URL(base).host,
        writable: true,
        async list(dir) { return flat.filter(e => parent(e.path) === (dir || '')); },
        async read(p) { const r = await fetch(u(p)); if (!r.ok) throw new Error('GET ' + r.status); return r.text(); },
        async readBytes(p) { const r = await fetch(u(p)); if (!r.ok) throw new Error('GET ' + r.status); return new Uint8Array(await r.arrayBuffer()); },
        async write(p, text) { const r = await fetch(u(p), { method: 'PUT', body: text }); if (!r.ok) throw new Error('PUT ' + r.status); await refresh(); },
        async writeBytes(p, u8) { const r = await fetch(u(p), { method: 'PUT', body: u8 }); if (!r.ok) throw new Error('PUT ' + r.status); await refresh(); },
        async mkdir(p) { const r = await fetch(u(p), { method: 'MKCOL' }); if (!r.ok && r.status !== 405) throw new Error('MKCOL ' + r.status); await refresh(); },
        async remove(p) { const r = await fetch(u(p), { method: 'DELETE' }); if (!r.ok && r.status !== 404) throw new Error('DELETE ' + r.status); await refresh(); },
        async rename(a, b) {
          const r = await fetch(u(a), { method: 'MOVE', headers: { Destination: u(b), Overwrite: 'T' } });
          if (!r.ok) throw new Error('MOVE ' + r.status);
          await refresh();
        },
        fileURL(p) { return u(p); },
        refresh,
      };
    },
  };
})();
