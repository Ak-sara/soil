// Injected into every Plant (document-start + on page start/finish). Exposes a
// small window.Soil built on the native SoilNative bridge, and maps window.close()
// onto the native window stack so a Plant can dismiss itself.
(function () {
  if (window.__soil) return;
  var n = window.SoilNative;
  if (!n) return;
  window.__soil = true;

  // --- byte <-> base64 helpers (no Buffer in a WebView) -------------------
  function bytesToB64(data) {
    var u8 = data instanceof Uint8Array ? data
      : data instanceof ArrayBuffer ? new Uint8Array(data)
      : new Uint8Array(data || 0);
    var bin = '';
    for (var i = 0; i < u8.length; i++) bin += String.fromCharCode(u8[i]);
    return btoa(bin);
  }
  function b64ToBytes(b64) {
    var bin = atob(b64 || '');
    var u8 = new Uint8Array(bin.length);
    for (var i = 0; i < bin.length; i++) u8[i] = bin.charCodeAt(i);
    return u8;
  }
  // Node *Sync calls return undefined and throw on failure; our bridge returns
  // {ok:true} | {error}. Bridge that gap.
  function must(res) { if (res && res.error) throw new Error(res.error); return res; }
  function isUtf8(enc) { return typeof enc === 'string' && /^utf-?8$/i.test(enc); }

  var fs = {
    // --- Soil short form (unchanged) ------------------------------------
    read: function (p) { return n.fsRead(p); },
    readBytes: function (p) { return n.fsReadBase64(p); },
    write: function (p, s) { try { return JSON.parse(n.fsWrite(p, s == null ? '' : String(s))); } catch (e) { return { error: String(e) }; } },
    writeBytes: function (p, b64) { try { return JSON.parse(n.fsWriteBase64(p, b64)); } catch (e) { return { error: String(e) }; } },
    list: function (p) { try { return JSON.parse(n.fsList(p || '') || '[]'); } catch (e) { return []; } },
    mkdir: function (p) { try { return JSON.parse(n.fsMkdir(p)); } catch (e) { return { error: String(e) }; } },
    remove: function (p) { try { return JSON.parse(n.fsRemove(p)); } catch (e) { return { error: String(e) }; } },
    rename: function (a, b) { try { return JSON.parse(n.fsRename(a, b)); } catch (e) { return { error: String(e) }; } },
    exists: function (p) { return n.fsExists(p) === 'true'; },
    stat: function (p) { try { return JSON.parse(n.fsStat(p)); } catch (e) { return { exists: false }; } },

    // --- node:fs sync aliases -----------------------------------------
    // Paths are webroot-relative. readFileSync with a utf8 encoding returns a
    // string; with no encoding it returns a Uint8Array (not a Node Buffer).
    readFileSync: function (p, opts) {
      var enc = typeof opts === 'string' ? opts : (opts && opts.encoding);
      if (isUtf8(enc)) return n.fsRead(p);
      if (typeof enc === 'string' && /^base64$/i.test(enc)) return n.fsReadBase64(p);
      if (typeof enc === 'string') return n.fsRead(p); // latin1/ascii/hex: best effort
      return b64ToBytes(n.fsReadBase64(p));
    },
    writeFileSync: function (p, data, opts) {
      var enc = typeof opts === 'string' ? opts : (opts && opts.encoding);
      if (typeof data === 'string' && !/^base64$/i.test(enc || '')) { must(fs.write(p, data)); return; }
      if (typeof data === 'string') { must(fs.writeBytes(p, data)); return; } // already base64
      must(fs.writeBytes(p, bytesToB64(data)));
    },
    appendFileSync: function (p, data) {
      if (typeof data === 'string') {
        var cur = fs.exists(p) ? n.fsRead(p) : '';
        must(fs.write(p, cur + data));
        return;
      }
      var head = fs.exists(p) ? b64ToBytes(n.fsReadBase64(p)) : new Uint8Array(0);
      var tail = data instanceof Uint8Array ? data : new Uint8Array(data || 0);
      var out = new Uint8Array(head.length + tail.length);
      out.set(head, 0); out.set(tail, head.length);
      must(fs.writeBytes(p, bytesToB64(out)));
    },
    readdirSync: function (p, opts) {
      var entries = fs.list(p || '');
      if (opts && opts.withFileTypes) {
        return entries.map(function (e) {
          return {
            name: e.name,
            isDirectory: function () { return !!e.dir; },
            isFile: function () { return !e.dir; },
            isSymbolicLink: function () { return false; }
          };
        });
      }
      return entries.map(function (e) { return e.name; });
    },
    existsSync: function (p) { return fs.exists(p); },
    statSync: function (p) {
      var s = fs.stat(p);
      if (!s || !s.exists) {
        var err = new Error("ENOENT: no such file or directory, stat '" + p + "'");
        err.code = 'ENOENT';
        throw err;
      }
      return {
        size: s.size,
        mtimeMs: s.mtime,
        mtime: new Date(s.mtime),
        isDirectory: function () { return !!s.dir; },
        isFile: function () { return !s.dir; },
        isSymbolicLink: function () { return false; }
      };
    },
    mkdirSync: function (p) { must(fs.mkdir(p)); },
    rmSync: function (p) { must(fs.remove(p)); },
    unlinkSync: function (p) { must(fs.remove(p)); },
    rmdirSync: function (p) { must(fs.remove(p)); },
    renameSync: function (a, b) { must(fs.rename(a, b)); },
    copyFileSync: function (src, dst) { must(fs.writeBytes(dst, n.fsReadBase64(src))); }
  };

  // Read-only data (list plants, read/list/stat files) is portable HTTP now —
  // fetch('/_api/...'). window.Soil is only the non-portable bits: shell control,
  // per-Plant WebView toggles, the LAN-server switch, and fs writes (for editor).
  window.Soil = {
    version: function () { return n.version(); },
    pullToRefresh: function (on) { n.setPullToRefresh(on !== false); },
    hotReload: function (on) { n.setHotReload(on !== false); },
    fs: fs,
    mission: {
      data: function () { try { return JSON.parse(n.missionData() || '[]'); } catch (e) { return []; } },
      select: function (id) { n.missionSelect(id); },
      close: function (id) { n.missionClose(id); },
      dismiss: function () { n.missionDismiss(); }
    },
    server: {
      status: function () { try { return JSON.parse(n.serverStatus()); } catch (e) { return {}; } },
      start: function (kind) { try { return JSON.parse(n.serverStart(kind)); } catch (e) { return {}; } },
      stop: function (kind) { try { return JSON.parse(n.serverStop(kind)); } catch (e) { return {}; } },
      configure: function (opts) {
        try { return JSON.parse(n.serverConfigure(JSON.stringify(opts || {}))); } catch (e) { return {}; }
      }
    }
  };
  window.close = function () { n.close(); };

  // Node-flavoured globals so unmodified `require('node:fs')` snippets run.
  // Guarded so a Plant's own bundler runtime is never clobbered.
  if (!window.require) {
    window.require = function (m) {
      if (m === 'fs' || m === 'node:fs') return window.Soil.fs;
      throw new Error("Cannot find module '" + m + "' (Soil provides only 'node:fs')");
    };
  }
  if (!window.process) {
    window.process = { platform: 'android', env: {}, argv: [], cwd: function () { return ''; } };
  }
})();
