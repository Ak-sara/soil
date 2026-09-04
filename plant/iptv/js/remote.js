/*
 * Virtual remote overlay — for phones / Soil, where there is no TV remote.
 * It dispatches the same keydown keyCodes the app already listens for, so no
 * other code needs to know about touch. Hidden on a real Samsung TV.
 */
(function () {
    'use strict';

    if (typeof webapis !== 'undefined' && webapis.avplay) { return; } // real remote present

    var K = { UP: 38, DOWN: 40, LEFT: 37, RIGHT: 39, OK: 13, BACK: 10009, CH_UP: 427, CH_DOWN: 428, PAUSE: 19 };

    function press(code) {
        var e = new KeyboardEvent('keydown', { bubbles: true, cancelable: true });
        // keyCode / which are read-only on the constructor — override the getters
        Object.defineProperty(e, 'keyCode', { get: function () { return code; } });
        Object.defineProperty(e, 'which', { get: function () { return code; } });
        document.dispatchEvent(e);
        wake();
    }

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
        gap(),               cell('▼', K.DOWN),         cell('CH ▲', K.CH_UP, 'lbl'),
         cell('BACK', K.BACK, 'lbl'), cell('⏸', K.PAUSE, 'lbl'), cell('CH ▼', K.CH_DOWN, 'lbl')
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
