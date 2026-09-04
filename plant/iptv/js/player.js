/*
 * Player wrapper: uses Samsung AVPlay on the TV, falls back to an HTML5
 * <video> element when running in a desktop browser (UI development).
 *
 * Display modes (the "stretch" feature):
 *   Original  -> PLAYER_DISPLAY_MODE_AUTO_ASPECT_RATIO
 *   Stretch   -> PLAYER_DISPLAY_MODE_FULL_SCREEN (fills 16:9, ignores source AR)
 *   Letterbox -> PLAYER_DISPLAY_MODE_LETTER_BOX
 */
var Player = (function () {
    'use strict';

    /*
     * "Wide 4:3" is for streams whose black pillarbox bars are encoded into
     * the 16:9 picture itself (e.g. Rossiya Kultura): no display method can
     * remove them, so we over-scale the width by 4/3 to push them off screen.
     */
    var DISPLAY_MODES = [
        { avplay: 'PLAYER_DISPLAY_MODE_AUTO_ASPECT_RATIO', css: 'contain', label: 'Original' },
        { avplay: 'PLAYER_DISPLAY_MODE_FULL_SCREEN',       css: 'fill',    label: 'Stretch' },
        { avplay: 'PLAYER_DISPLAY_MODE_LETTER_BOX',        css: 'contain', label: 'Letterbox' },
        { avplay: 'PLAYER_DISPLAY_MODE_FULL_SCREEN',       css: 'contain', label: 'Wide 4:3', xScale: 4 / 3 }
    ];

    var hasAvplay = (typeof webapis !== 'undefined') && webapis.avplay;

    /* Inside the Soil app, page is https://localhost/ — http streams (mixed
       content) and CORS-less HLS segments are blocked. Route them through Soil's
       server-side proxy, which is same-origin and CORS-open. Elsewhere (Apache,
       the TV) pass the URL through untouched. */
    function proxied(u) {
        return window.Soil ? '/_api/proxy?url=' + encodeURIComponent(u) : u;
    }

    var modeIndex = 0;
    var videoEl = null;
    var statusCb = function () {};
    var hlsInstance = null;   // hls.js, browser dev only
    var hlsJsLoading = null;

    function init(onStatus) {
        statusCb = onStatus || statusCb;
        if (!hasAvplay) {
            videoEl = document.getElementById('html5-player');
            videoEl.style.display = 'block';
            document.getElementById('av-player').style.display = 'none';
        }
    }

    function applyDisplayMode() {
        var mode = DISPLAY_MODES[modeIndex];
        if (hasAvplay) {
            var w = window.innerWidth;
            var h = window.innerHeight;
            var rw = mode.xScale ? Math.round(w * mode.xScale) : w;
            try {
                webapis.avplay.setDisplayMethod(mode.avplay);
                // rect wider than the screen crops the sides (zoom); some
                // models reject off-screen rects, hence the try/catch
                webapis.avplay.setDisplayRect(Math.round((w - rw) / 2), 0, rw, h);
            } catch (e) {
                try { webapis.avplay.setDisplayRect(0, 0, w, h); } catch (e2) {}
            }
        } else if (videoEl) {
            videoEl.style.objectFit = mode.css;
            videoEl.style.transform = mode.xScale ? 'scaleX(' + mode.xScale + ')' : '';
        }
        return mode.label;
    }

    function cycleDisplayMode(dir) {
        var n = DISPLAY_MODES.length;
        modeIndex = (modeIndex + (dir || 1) + n) % n;
        return applyDisplayMode();
    }

    function currentModeLabel() {
        return DISPLAY_MODES[modeIndex].label;
    }

    function stop() {
        if (hasAvplay) {
            try { webapis.avplay.stop(); } catch (e) {}
            try { webapis.avplay.close(); } catch (e) {}
        } else if (videoEl) {
            if (hlsInstance) {
                hlsInstance.destroy();
                hlsInstance = null;
            }
            videoEl.pause();
            videoEl.removeAttribute('src');
            videoEl.load();
        }
    }

    function play(url, opts) {
        stop();
        if (hasAvplay) {
            playAvplay(url, opts || {});
        } else {
            // browsers cannot spoof User-Agent; UA-restricted streams are TV-only
            playHtml5(url);
        }
    }

    function playAvplay(url, opts) {
        try {
            webapis.avplay.open(url);
            if (opts.userAgent) {
                // must be set while the player is IDLE (before prepare)
                try { webapis.avplay.setStreamingProperty('USER_AGENT', opts.userAgent); } catch (e) {}
            }
            if (opts.cookie) {
                try { webapis.avplay.setStreamingProperty('COOKIE', opts.cookie); } catch (e) {}
            }
            webapis.avplay.setDisplayRect(0, 0, window.innerWidth, window.innerHeight);
            webapis.avplay.setListener({
                onbufferingstart: function () { statusCb('buffering'); },
                onbufferingcomplete: function () { statusCb('playing'); },
                onstreamcompleted: function () {
                    try { webapis.avplay.stop(); } catch (e) {}
                    statusCb('ended');
                },
                onerror: function (type) { statusCb('error', type); }
            });
            webapis.avplay.prepareAsync(function () {
                applyDisplayMode();
                webapis.avplay.play();
                statusCb('playing');
            }, function (err) {
                statusCb('error', err);
            });
        } catch (e) {
            statusCb('error', e.message || String(e));
        }
    }

    function playHtml5(url) {
        statusCb('buffering');
        applyDisplayMode();
        videoEl.onplaying = function () { statusCb('playing'); };
        videoEl.onpause = function () { statusCb('paused'); };
        videoEl.onended = function () { statusCb('ended'); };

        var isHls = /\.m3u8(\?|$)/i.test(url) || url.indexOf('playlist.m3u8') !== -1;
        var nativeHls = videoEl.canPlayType('application/vnd.apple.mpegurl') !== '';

        if (isHls && !nativeHls) {
            // Chrome/Firefox: no native HLS, use hls.js (CORS still blocks
            // streams without CORS headers — Safari or the TV plays more)
            withHlsJs(function (Hls) {
                if (!Hls || !Hls.isSupported()) {
                    statusCb('error', 'No HLS support in this browser — try Safari');
                    return;
                }
                hlsInstance = new Hls();
                hlsInstance.loadSource(proxied(url));
                hlsInstance.attachMedia(videoEl);
                hlsInstance.on(Hls.Events.ERROR, function (ev, data) {
                    if (data.fatal) {
                        statusCb('error', data.type + ' (likely CORS — this stream may still work on the TV)');
                    }
                });
                tryPlay();
            });
        } else {
            videoEl.onerror = function () {
                statusCb('error', 'HTML5 video error — test on Safari or the TV');
            };
            videoEl.src = proxied(url);
            tryPlay();
        }
    }

    /* Browser autoplay policy: play() rejects until the user interacts once.
       On rejection, resume on the first click/keypress. Never fires on the TV. */
    function tryPlay() {
        var p = videoEl.play();
        if (p && p.catch) {
            p.catch(function (err) {
                if (err && err.name === 'NotAllowedError') {
                    statusCb('blocked');
                    var resume = function () {
                        document.removeEventListener('click', resume);
                        document.removeEventListener('keydown', resume);
                        videoEl.play();
                    };
                    document.addEventListener('click', resume);
                    document.addEventListener('keydown', resume);
                }
            });
        }
    }

    /* Load hls.js from CDN on demand — only ever runs in desktop browsers. */
    function withHlsJs(cb) {
        if (window.Hls) { cb(window.Hls); return; }
        if (!hlsJsLoading) {
            hlsJsLoading = new Promise(function (resolve) {
                var s = document.createElement('script');
                s.src = 'https://cdn.jsdelivr.net/npm/hls.js@1';
                s.onload = function () { resolve(window.Hls); };
                s.onerror = function () { resolve(null); };
                document.head.appendChild(s);
            });
        }
        hlsJsLoading.then(cb);
    }

    /* App lifecycle: release the decoder when hidden, resume when shown. */
    function suspend() {
        if (hasAvplay) { try { webapis.avplay.suspend(); } catch (e) {} }
    }
    function restore() {
        if (hasAvplay) { try { webapis.avplay.restore(); } catch (e) {} }
    }

    /* Toggle play/pause on the live stream. Returns true if now paused. */
    function togglePause() {
        if (hasAvplay) {
            try {
                var s = webapis.avplay.getState();
                if (s === 'PLAYING') { webapis.avplay.pause(); return true; }
                webapis.avplay.play(); return false;
            } catch (e) { return false; }
        }
        if (!videoEl) { return false; }
        if (videoEl.paused) { videoEl.play(); return false; }
        videoEl.pause(); return true;
    }

    return {
        init: init,
        play: play,
        stop: stop,
        togglePause: togglePause,
        cycleDisplayMode: cycleDisplayMode,
        currentModeLabel: currentModeLabel,
        suspend: suspend,
        restore: restore
    };
})();
