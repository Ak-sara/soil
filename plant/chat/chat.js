/* Chat page: streaming turn loop + markdown rendering. Config lives in
   config.html, token stats in usage.html; shared helpers in common.js. */
(function () {
  'use strict';
  var C = window.CHAT;
  var S = C && C.S;
  var $ = function (id) { return document.getElementById(id); };

  if (!S || !S.net || !S.net.stream) {
    $('messages').innerHTML = '<div class="empty">Open this on the device from the Soil launcher.</div>';
    $('send').disabled = true; $('input').disabled = true;
    return;
  }
  S.hotReload(false); S.pullToRefresh(false);

  var MAX_TOOL_ITERS = 4;
  var HISTORY_MSGS = 24;
  var cfg = C.loadCfg();
  var history = [];
  var busy = false;
  var msgsEl = $('messages');

  /* ---------------- markdown ---------------- */
  function esc(s) { return s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;'); }
  function md(src) {
    var blocks = [];
    src = String(src).replace(/```(\w*)\n?([\s\S]*?)```/g, function (_, lang, code) {
      blocks.push('<pre><code>' + esc(code.replace(/\n$/, '')) + '</code></pre>');
      return '@@CB' + (blocks.length - 1) + '@@';
    });
    src = esc(src);
    src = src
      .replace(/^######\s+(.+)$/gm, '<h6>$1</h6>').replace(/^#####\s+(.+)$/gm, '<h5>$1</h5>')
      .replace(/^####\s+(.+)$/gm, '<h4>$1</h4>').replace(/^###\s+(.+)$/gm, '<h3>$1</h3>')
      .replace(/^##\s+(.+)$/gm, '<h2>$1</h2>').replace(/^#\s+(.+)$/gm, '<h1>$1</h1>');
    src = src.replace(/(?:^[ \t]*[-*]\s+.+(?:\n|$))+/gm, function (m) {
      return '<ul>' + m.trim().split('\n').map(function (l) {
        return '<li>' + l.replace(/^[ \t]*[-*]\s+/, '') + '</li>';
      }).join('') + '</ul>\n';
    });
    src = src.replace(/(?:^[ \t]*\d+\.\s+.+(?:\n|$))+/gm, function (m) {
      return '<ol>' + m.trim().split('\n').map(function (l) {
        return '<li>' + l.replace(/^[ \t]*\d+\.\s+/, '') + '</li>';
      }).join('') + '</ol>\n';
    });
    src = src
      .replace(/`([^`]+)`/g, '<code>$1</code>')
      .replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>')
      .replace(/(^|[^*\w])\*([^\s*][^*\n]*?[^\s*]|[^\s*])\*/g, '$1<em>$2</em>')
      .replace(/(^|[\s(])_([^\s_][^_\n]*?[^\s_]|[^\s_])_(?=[\s).,!?]|$)/g, '$1<em>$2</em>')
      .replace(/\[([^\]]+)\]\((https?:\/\/[^)\s]+)\)/g, '<a href="$2" target="_blank" rel="noopener">$1</a>');
    src = src.split(/\n{2,}/).map(function (chunk) {
      chunk = chunk.trim();
      if (!chunk) return '';
      if (/^(@@CB\d+@@|<(h[1-6]|ul|ol|pre))/.test(chunk)) return chunk;
      return '<p>' + chunk.replace(/\n/g, '<br>') + '</p>';
    }).join('\n');
    return src.replace(/@@CB(\d+)@@/g, function (_, i) { return blocks[+i]; });
  }

  /* ---------------- rendering ---------------- */
  function scroll() { msgsEl.scrollTop = msgsEl.scrollHeight; }
  function bubble(role, text, rendered) {
    var hint = $('emptyHint'); if (hint) hint.remove();
    var el = document.createElement('div');
    el.className = 'msg ' + role;
    if (rendered && role === 'assistant') { el.classList.add('md'); el.innerHTML = md(text || ''); }
    else el.textContent = text || '';
    msgsEl.appendChild(el); scroll();
    return el;
  }
  function finalizeBubble(el, text) {
    el.classList.add('md');
    el.innerHTML = md(text);
    scroll();
  }
  function chip(text, cls) {
    var el = document.createElement('div');
    el.className = 'chip' + (cls ? ' ' + cls : '');
    el.textContent = text;
    msgsEl.appendChild(el); scroll();
    return el;
  }
  function renderHistory() {
    msgsEl.innerHTML = '';
    if (!history.length) {
      msgsEl.innerHTML = '<div class="empty" id="emptyHint">Set your API key in <a href="config.html">⚙</a>, then say hi.</div>';
      return;
    }
    history.forEach(function (m) { bubble(m.role, m.content, m.role === 'assistant'); });
  }

  /* ---------------- tool: fetch_url ---------------- */
  var FETCH_URL_SCHEMA = {
    type: 'function',
    function: {
      name: 'fetch_url',
      description: 'Fetch a specific http(s) URL and return its readable text. For a page the user linked — not a search engine.',
      parameters: { type: 'object', properties: { url: { type: 'string', description: 'The URL to fetch' } }, required: ['url'] },
    },
  };
  function toolSchemas() { return cfg.useFetchUrl ? [FETCH_URL_SCHEMA] : []; }

  function htmlToText(h) {
    return h.replace(/<(script|style|noscript|svg|nav|footer)[\s\S]*?<\/\1>/gi, ' ')
      .replace(/<!--[\s\S]*?-->/g, ' ')
      .replace(/<br\s*\/?>/gi, '\n')
      .replace(/<\/(p|div|h[1-6]|li|tr)>/gi, '\n')
      .replace(/<[^>]+>/g, ' ')
      .replace(/&nbsp;/g, ' ').replace(/&amp;/g, '&').replace(/&lt;/g, '<')
      .replace(/&gt;/g, '>').replace(/&quot;/g, '"').replace(/&#39;/g, "'")
      .replace(/[ \t]+/g, ' ').replace(/\n\s*\n+/g, '\n\n').trim();
  }
  async function execTool(name, args) {
    if (name !== 'fetch_url') return { error: 'unknown tool: ' + name };
    var url = (args && args.url) || '';
    if (!/^https?:\/\//i.test(url)) return { error: 'not an http(s) URL' };
    try {
      var r = await fetch('/_api/proxy?url=' + encodeURIComponent(url));
      if (!r.ok) return { error: 'fetch failed (' + r.status + ')' };
      var ct = r.headers.get('content-type') || '';
      var raw = await r.text();
      var text = /html/i.test(ct) ? htmlToText(raw) : raw;
      return { url: url, text: text.slice(0, 6000), truncated: text.length > 6000 };
    } catch (e) { return { error: 'fetch failed: ' + e.message }; }
  }

  /* ---------------- turn loop ---------------- */
  function accToolCalls(acc, deltas) {
    deltas.forEach(function (d) {
      var i = d.index == null ? acc.length : d.index;
      if (!acc[i]) acc[i] = { id: '', type: 'function', function: { name: '', arguments: '' } };
      if (d.id) acc[i].id = d.id;
      if (d.function && d.function.name) acc[i].function.name = d.function.name;
      if (d.function && d.function.arguments) acc[i].function.arguments += d.function.arguments;
    });
  }
  function recordUsage(model, u) {
    if (!u || !u.total_tokens) return;
    try {
      S.sql.exec(C.DB, 'INSERT INTO usage_log(at, model, prompt, completion, total) VALUES(?,?,?,?,?)',
        [Date.now(), model, u.prompt_tokens || 0, u.completion_tokens || 0, u.total_tokens || 0]);
    } catch (e) {}
  }

  async function runTurn(userText) {
    setBusy(true);
    history.push({ role: 'user', content: userText });
    S.sql.exec(C.DB, 'INSERT INTO msg(role, content, at) VALUES(?,?,?)', ['user', userText, Date.now()]);
    bubble('user', userText);

    var baseUrl = C.PROVIDERS[cfg.provider];
    var model = cfg.model || C.DEFAULT_MODEL[cfg.provider];
    var messages = [{ role: 'system', content: cfg.systemPrompt || C.SYS_DEFAULT }]
      .concat(history.slice(-HISTORY_MSGS));
    var usage = null;

    try {
      for (var iter = 0; iter < MAX_TOOL_ITERS; iter++) {
        var bub = bubble('assistant', '');
        var content = '';
        var toolCalls = [];
        var st = { buf: '' };

        await S.net.stream(baseUrl + '/chat/completions', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          secret: 'llm',
          body: JSON.stringify({
            model: model, messages: messages, temperature: 0.4,
            stream: true, stream_options: { include_usage: true },
            tools: toolSchemas().length ? toolSchemas() : undefined,
            tool_choice: toolSchemas().length ? 'auto' : undefined,
          }),
        }, function (frag) {
          st.buf += frag;
          var lines = st.buf.split('\n');
          st.buf = lines.pop();
          lines.forEach(function (raw) {
            var line = raw.trim();
            if (line.slice(0, 5) !== 'data:') return;
            var payload = line.slice(5).trim();
            if (payload === '[DONE]') return;
            var obj; try { obj = JSON.parse(payload); } catch (e) { return; }
            if (obj.usage) usage = obj.usage;
            var d = obj.choices && obj.choices[0] && obj.choices[0].delta;
            if (d) {
              if (d.content) { content += d.content; bub.textContent = content; scroll(); }
              if (d.tool_calls) accToolCalls(toolCalls, d.tool_calls);
            }
          });
        });

        toolCalls = toolCalls.filter(Boolean);

        if (!toolCalls.length) {
          if (content) {
            finalizeBubble(bub, content);
            history.push({ role: 'assistant', content: content });
            S.sql.exec(C.DB, 'INSERT INTO msg(role, content, at) VALUES(?,?,?)', ['assistant', content, Date.now()]);
          } else {
            bub.remove();
          }
          break;
        }

        if (content) finalizeBubble(bub, content); else bub.remove();
        messages.push({ role: 'assistant', content: content || null, tool_calls: toolCalls });
        for (var k = 0; k < toolCalls.length; k++) {
          var call = toolCalls[k];
          var args = {}; try { args = JSON.parse(call.function.arguments || '{}'); } catch (e) {}
          var lbl = call.function.name + '  ' + (args.url || args.query || '');
          var ch = chip('↗ ' + lbl);
          var result;
          try { result = await execTool(call.function.name, args); } catch (e) { result = { error: e.message }; }
          var bad = !!(result && result.error);
          ch.textContent = (bad ? '✕ ' : '✓ ') + lbl;
          ch.className = 'chip ' + (bad ? 'bad' : 'ok');
          messages.push({ role: 'tool', tool_call_id: call.id, content: JSON.stringify(result).slice(0, 8000) });
        }
        if (iter === MAX_TOOL_ITERS - 1) bubble('assistant', '(stopped after too many tool calls)');
      }
    } catch (e) {
      bubble('assistant', '⚠ ' + (e && e.message || e));
    }
    recordUsage(model, usage);
    setBusy(false);
  }

  /* ---------------- wiring ---------------- */
  function setBusy(b) { busy = b; $('send').disabled = b; $('input').disabled = b; }

  $('modelTag').textContent = cfg.provider + ' · ' + (cfg.model || C.DEFAULT_MODEL[cfg.provider]);

  var input = $('input');
  input.addEventListener('input', function () {
    input.style.height = 'auto';
    input.style.height = Math.min(input.scrollHeight, 120) + 'px';
  });
  $('composer').addEventListener('submit', function (e) {
    e.preventDefault();
    if (busy) return;
    var text = input.value.trim();
    if (!text) return;
    if (!S.secrets.has('llm')) { location.href = 'config.html'; return; }
    input.value = ''; input.style.height = 'auto';
    runTurn(text);
  });
  input.addEventListener('keydown', function (e) {
    if (e.key === 'Enter' && !e.shiftKey) { e.preventDefault(); $('composer').dispatchEvent(new Event('submit')); }
  });

  /* ---------------- boot ---------------- */
  try {
    C.ensure();
    var rows = S.sql.query(C.DB, 'SELECT role, content FROM msg ORDER BY id DESC LIMIT 80').rows || [];
    history = rows.reverse().map(function (m) { return { role: m.role, content: m.content }; });
  } catch (e) {}
  renderHistory();
})();
