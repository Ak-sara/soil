/* M3U playlist loading and parsing. */
var Playlist = (function () {
    'use strict';

    function parse(text) {
        var lines = text.split(/\r?\n/);
        var channels = [];
        var epgUrl = '';
        var pending = null;

        for (var i = 0; i < lines.length; i++) {
            var line = lines[i].trim();
            if (!line) { continue; }

            if (line.indexOf('#EXTM3U') === 0) {
                // common convention: #EXTM3U url-tvg="https://.../guide.xml"
                var tvg = line.match(/(?:url-tvg|x-tvg-url)="([^"]+)"/);
                if (tvg) { epgUrl = tvg[1]; }
            } else if (line.indexOf('#EXTINF') === 0) {
                var idMatch = line.match(/tvg-id="([^"]*)"/);
                var comma = line.lastIndexOf(',');
                pending = {
                    id: idMatch ? idMatch[1] : '',
                    name: comma >= 0 ? line.substring(comma + 1).trim() : 'Unknown',
                    userAgent: '',
                    referrer: ''
                };
            } else if (line.indexOf('#EXTVLCOPT:') === 0 && pending) {
                // VLC convention: per-channel HTTP options
                var opt = line.substring(11);
                if (opt.indexOf('http-user-agent=') === 0) {
                    pending.userAgent = opt.substring(16);
                } else if (opt.indexOf('http-referrer=') === 0) {
                    pending.referrer = opt.substring(14);
                }
            } else if (line.charAt(0) !== '#' && pending) {
                // Kodi-style suffix: url|User-Agent=xxx&Referer=yyy
                var pipe = line.indexOf('|');
                if (pipe > -1) {
                    var params = line.substring(pipe + 1).split('&');
                    for (var p = 0; p < params.length; p++) {
                        var eq = params[p].indexOf('=');
                        if (eq < 0) { continue; }
                        var key = params[p].substring(0, eq).toLowerCase();
                        var val = params[p].substring(eq + 1);
                        if (key === 'user-agent') { pending.userAgent = val; }
                        else if (key === 'referer' || key === 'referrer') { pending.referrer = val; }
                    }
                    line = line.substring(0, pipe);
                }
                pending.url = line;
                channels.push(pending);
                pending = null;
            }
        }
        return { channels: channels, epgUrl: epgUrl };
    }

    function load(url, onDone, onError) {
        var xhr = new XMLHttpRequest();
        xhr.open('GET', url, true);
        xhr.timeout = 15000;
        xhr.onload = function () {
            if (xhr.status === 200 || xhr.status === 0) {
                var result = parse(xhr.responseText);
                if (result.channels.length) {
                    onDone(result.channels, result.epgUrl);
                } else {
                    onError('Playlist is empty or invalid');
                }
            } else {
                onError('Playlist HTTP ' + xhr.status);
            }
        };
        xhr.onerror = function () { onError('Playlist network error'); };
        xhr.ontimeout = function () { onError('Playlist request timed out'); };
        xhr.send();
    }

    return { load: load, parse: parse };
})();
