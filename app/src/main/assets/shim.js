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
  // A private SQLite database per name (letters/digits/_/- only). Lives in the
  // app's databases/ dir, never in the webroot. exec() → {changes,
  // lastInsertRowid}; query() → {columns, rows:[{col:val}]}; blobs come back as
  // base64 strings.
  var sql = {
    exec: function (db, statement, params) {
      try { return JSON.parse(n.sqlExec(db, statement, JSON.stringify(params || []))); }
      catch (e) { return { error: String(e) }; }
    },
    query: function (db, statement, params) {
      try { return JSON.parse(n.sqlQuery(db, statement, JSON.stringify(params || []))); }
      catch (e) { return { error: String(e) }; }
    },
    list: function () { try { return JSON.parse(n.sqlList() || '[]'); } catch (e) { return []; } },
    drop: function (db) { try { return JSON.parse(n.sqlDrop(db)); } catch (e) { return { error: String(e) }; } }
  };

  // Native fetch — bypasses CORS / mixed-content, host-gated by the Plant's
  // "net" capability. opts: { method, headers, body, secret, secretHeader,
  // secretFormat }. With `secret`, a "{secret}" token in the URL is substituted,
  // otherwise the value is sent as `secretHeader` (default Authorization) using
  // `secretFormat` (default "Bearer {}"). Resolves to { status, headers, body }.
  var netCbs = {}, netId = 0;
  window.__soilNet = function (id, res) {
    var cb = netCbs[id];
    if (!cb) return;
    delete netCbs[id];
    if (res && res.error) cb.reject(new Error(res.error));
    else cb.resolve(res);
  };
  window.__soilNetChunk = function (id, text) {
    var cb = netCbs[id];
    if (cb && cb.onChunk) { try { cb.onChunk(text); } catch (e) {} }
  };
  window.__soilNetDone = function (id, res) {
    var cb = netCbs[id];
    if (!cb) return;
    delete netCbs[id];
    if (res && res.error) cb.reject(new Error(res.error));
    else cb.resolve(res || { ok: true });
  };
  var net = {
    fetch: function (url, opts) {
      return new Promise(function (resolve, reject) {
        var id = ++netId;
        netCbs[id] = { resolve: resolve, reject: reject };
        try { n.netFetch(id, url, JSON.stringify(opts || {})); }
        catch (e) { delete netCbs[id]; reject(e); }
      });
    },
    // stream(url, opts, onChunk) — onChunk(text) fires per raw body fragment
    // (reassemble SSE / lines yourself). Resolves when the stream ends.
    stream: function (url, opts, onChunk) {
      return new Promise(function (resolve, reject) {
        var id = ++netId;
        netCbs[id] = { onChunk: onChunk || function () {}, resolve: resolve, reject: reject };
        try { n.netStream(id, url, JSON.stringify(opts || {})); }
        catch (e) { delete netCbs[id]; reject(e); }
      });
    }
  };

  // Per-Plant secret store, Keystore-encrypted. No getter — set / check / delete
  // / list names only; a value is usable via net.fetch({ secret: name }).
  var secrets = {
    set: function (name, value) { try { return JSON.parse(n.secretsSet(name, String(value))); } catch (e) { return { error: String(e) }; } },
    has: function (name) { return n.secretsHas(name) === 'true'; },
    delete: function (name) { try { return JSON.parse(n.secretsDelete(name)); } catch (e) { return { error: String(e) }; } },
    names: function () { try { return JSON.parse(n.secretsNames() || '[]'); } catch (e) { return []; } }
  };

  // Telegram Bot API sugar. api()/send()/updates() take the bot token directly
  // (keep it in localStorage). sendSecure(name, ...) pulls the token from the
  // secrets vault instead — the token never enters page JS.
  var telegram = {
    api: function (token, method, params) {
      var u = 'https://api.telegram.org/bot' + encodeURIComponent(token) + '/' + method;
      var qs = Object.keys(params || {})
        .map(function (k) { return encodeURIComponent(k) + '=' + encodeURIComponent(params[k]); })
        .join('&');
      if (qs) u += '?' + qs;
      return fetch('/_api/proxy?url=' + encodeURIComponent(u)).then(function (r) { return r.json(); });
    },
    send: function (token, chatId, text) {
      return telegram.api(token, 'sendMessage', { chat_id: chatId, text: text });
    },
    updates: function (token, offset) {
      return telegram.api(token, 'getUpdates', offset ? { offset: offset } : {});
    },
    sendSecure: function (secretName, chatId, text) {
      var u = 'https://api.telegram.org/bot{secret}/sendMessage?chat_id=' +
        encodeURIComponent(chatId) + '&text=' + encodeURIComponent(text);
      return net.fetch(u, { secret: secretName }).then(function (r) {
        try { return JSON.parse(r.body); } catch (e) { return r; }
      });
    }
  };

  window.Soil = {
    version: function () { return n.version(); },
    pullToRefresh: function (on) { n.setPullToRefresh(on !== false); },
    hotReload: function (on) { n.setHotReload(on !== false); },
    fs: fs,
    sql: sql,
    net: net,
    secrets: secrets,
    telegram: telegram,
    // Capability grants. list()/revoke() work from a system Plant only
    // (Settings → Permissions); other Plants get [] / an error.
    perm: {
      list: function () { try { return JSON.parse(n.permList() || '[]'); } catch (e) { return []; } },
      revoke: function (plant, cap) { try { return JSON.parse(n.permRevoke(plant, cap)); } catch (e) { return { error: String(e) }; } },
      debug: function () { try { return JSON.parse(n.permDebug()); } catch (e) { return { error: String(e) }; } },
      log: function (limit) { try { return JSON.parse(n.permLog(limit || 100) || '[]'); } catch (e) { return []; } },
      logClear: function () { try { return JSON.parse(n.permLogClear()); } catch (e) { return { error: String(e) }; } }
    },
    mission: {
      data: function () { try { return JSON.parse(n.missionData() || '[]'); } catch (e) { return []; } },
      open: function () { n.missionOpen(); },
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
