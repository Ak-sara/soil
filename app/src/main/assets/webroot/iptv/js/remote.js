/*
 * Virtual remote overlay — for phones / Soil, where there is no TV remote.
 * It dispatches the same keydown keyCodes the app already listens for, so no
 * other code needs to know about touch. Hidden on a real Samsung TV.
 */
(function () {
    'use strict';

    if (typeof webapis !== 'undefined' && webapis.avplay) { return; } // real remote present

    var K = { UP: 38, DOWN: 40, LEFT: 37, RIGHT: 39, OK: 13, BACK: 10009, CH_UP: 427, CH_DOWN: 428 };

    function press(code) {
        var e = new KeyboardEvent('keydown', { bubbles: true, cancelable: true });
        // keyCode / which are read-only on the constructor — override the getters
        Object.defineProperty(e, 'keyCode', { get: function () { return code; } });
        Object.defineProperty(e, 'which', { get: function () { return code; } });
        document.dispatchEvent(e);
        wake();
    }

    var style = document.createElement('style');
    style.textContent = [
        '#vremote{position:fixed;left:2.5%;bottom:2.5%;z-index:99999;',
        'display:grid;grid-template-columns:repeat(3,1fr);gap:12px;width:440px;',
        'opacity:.2;transition:opacity .25s;-webkit-user-select:none;user-select:none;touch-action:manipulation}',
        '#vremote.awake{opacity:.96}',
        '#vremote button{all:unset;box-sizing:border-box;height:118px;',
        'display:flex;align-items:center;justify-content:center;',
        'font:600 42px system-ui,sans-serif;color:#fff;',
        'background:rgba(18,22,18,.74);border:1px solid rgba(255,255,255,.14);',
        'border-radius:20px;cursor:pointer}',
        '#vremote button:active{background:rgba(76,175,80,.55);border-color:#4caf50}',
        '#vremote .ok{background:rgba(76,175,80,.3)}',
        '#vremote .lbl{font-size:24px;letter-spacing:1px}',
        '#vremote span{visibility:hidden}'
    ].join('');
    document.head.appendChild(style);

    var pad = document.createElement('div');
    pad.id = 'vremote';

    function cell(label, code, cls) {
        var b = document.createElement('button');
        b.textContent = label;
        b.setAttribute('aria-label', String(code));
        if (cls) { b.className = cls; }
        b.addEventListener('click', function () { press(code); });
        return b;
    }
    function gap() { return document.createElement('span'); }

    [
        gap(),               cell('▲', K.UP),           gap(),
        cell('◀', K.LEFT), cell('OK', K.OK, 'ok'),      cell('▶', K.RIGHT),
        gap(),               cell('▼', K.DOWN),         gap(),
        cell('CH ▲', K.CH_UP, 'lbl'), cell('BACK', K.BACK, 'lbl'), cell('CH ▼', K.CH_DOWN, 'lbl')
    ].forEach(function (el) { pad.appendChild(el); });

    document.body.appendChild(pad);

    // fade in on use / on any screen touch, fade back after a few seconds idle
    var t;
    function wake() {
        pad.classList.add('awake');
        clearTimeout(t);
        t = setTimeout(function () { pad.classList.remove('awake'); }, 3500);
    }
    document.addEventListener('pointerdown', wake, { passive: true });
    wake();
})();
