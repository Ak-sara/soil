/* Shared bits for the Chat Plant pages (index / config / usage). */
window.CHAT = (function () {
  var S = window.Soil;
  var DB = 'chatdata';
  var PROVIDERS = {
    cerebras: 'https://api.cerebras.ai/v1',
    groq: 'https://api.groq.com/openai/v1',
  };
  var DEFAULT_MODEL = { cerebras: 'llama-3.3-70b', groq: 'llama-3.3-70b-versatile' };
  var SYS_DEFAULT =
    'You are a helpful assistant. Use fetch_url when the user gives a link or ' +
    'asks about a specific page; otherwise answer directly and stop calling tools ' +
    'once you can.';
  var DEFAULTS = { provider: 'cerebras', model: '', systemPrompt: SYS_DEFAULT, useFetchUrl: true };

  function ensure() {
    if (!S || !S.sql) return;
    S.sql.exec(DB, 'CREATE TABLE IF NOT EXISTS cfg (k TEXT PRIMARY KEY, v TEXT)');
    S.sql.exec(DB, 'CREATE TABLE IF NOT EXISTS msg (id INTEGER PRIMARY KEY, role TEXT, content TEXT, at INTEGER)');
    S.sql.exec(DB, 'CREATE TABLE IF NOT EXISTS usage_log (id INTEGER PRIMARY KEY, at INTEGER, model TEXT, prompt INTEGER, completion INTEGER, total INTEGER)');
  }
  function loadCfg() {
    ensure();
    var c = {};
    for (var k in DEFAULTS) c[k] = DEFAULTS[k];
    if (S && S.sql) {
      (S.sql.query(DB, 'SELECT k, v FROM cfg').rows || []).forEach(function (r) {
        try { c[r.k] = JSON.parse(r.v); } catch (e) {}
      });
    }
    return c;
  }
  function saveCfg(c) {
    if (!S || !S.sql) return;
    Object.keys(c).forEach(function (k) {
      S.sql.exec(DB, 'INSERT INTO cfg(k,v) VALUES(?,?) ON CONFLICT(k) DO UPDATE SET v=excluded.v', [k, JSON.stringify(c[k])]);
    });
  }

  return {
    S: S, DB: DB, PROVIDERS: PROVIDERS, DEFAULT_MODEL: DEFAULT_MODEL, SYS_DEFAULT: SYS_DEFAULT,
    ensure: ensure, loadCfg: loadCfg, saveCfg: saveCfg,
  };
})();
