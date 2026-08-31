/*
 * EPG: loads programme data and answers "what's on now / next" per channel.
 *
 * Accepted formats (auto-detected):
 *  - XMLTV (.xml): <programme start="20260708123000 +0000" channel="France24.fr">
 *  - slim JSON: { "France24.fr": [{ "start": <epoch|ISO>, "stop": ..., "title": "..." }] }
 *
 * Only programmes for channels present in the playlist are kept in memory.
 */
var EPG = (function () {
    'use strict';

    var data = {};      // channelId -> [{start, stop, title}] (ms epoch, sorted)
    var loaded = false;

    function parseXmltvTime(s) {
        // "20260708123000 +0700" (offset optional)
        var m = /^(\d{4})(\d{2})(\d{2})(\d{2})(\d{2})(\d{2})(?:\s*([+-])(\d{2})(\d{2}))?/.exec(s);
        if (!m) { return NaN; }
        var t = Date.UTC(+m[1], +m[2] - 1, +m[3], +m[4], +m[5], +m[6]);
        if (m[7]) {
            var off = ((+m[8]) * 60 + (+m[9])) * 60000;
            t += (m[7] === '+') ? -off : off;
        }
        return t;
    }

    function normalizeTime(v) {
        if (typeof v === 'number') { return v < 1e12 ? v * 1000 : v; } // seconds vs ms
        if (typeof v === 'string') { return Date.parse(v); }
        return NaN;
    }

    function sortAll(map) {
        for (var id in map) {
            map[id].sort(function (a, b) { return a.start - b.start; });
        }
        return map;
    }

    function parseXmltv(text, wanted) {
        var doc = new DOMParser().parseFromString(text, 'text/xml');
        var progs = doc.getElementsByTagName('programme');
        var out = {};
        for (var i = 0; i < progs.length; i++) {
            var p = progs[i];
            var ch = p.getAttribute('channel');
            if (!ch || (wanted && !wanted[ch])) { continue; }
            var start = parseXmltvTime(p.getAttribute('start') || '');
            var stop = parseXmltvTime(p.getAttribute('stop') || '');
            if (isNaN(start)) { continue; }
            var titleEl = p.getElementsByTagName('title')[0];
            if (!out[ch]) { out[ch] = []; }
            out[ch].push({
                start: start,
                stop: isNaN(stop) ? start : stop,
                title: titleEl ? titleEl.textContent : ''
            });
        }
        return sortAll(out);
    }

    function parseJson(text, wanted) {
        var src = JSON.parse(text);
        var out = {};
        for (var id in src) {
            if (wanted && !wanted[id]) { continue; }
            var list = src[id];
            if (!list || !list.length) { continue; }
            out[id] = [];
            for (var i = 0; i < list.length; i++) {
                var start = normalizeTime(list[i].start);
                var stop = normalizeTime(list[i].stop);
                if (isNaN(start)) { continue; }
                out[id].push({
                    start: start,
                    stop: isNaN(stop) ? start : stop,
                    title: list[i].title || ''
                });
            }
        }
        return sortAll(out);
    }

    function load(url, channelIds, onDone, onError) {
        var wanted = null;
        if (channelIds && channelIds.length) {
            wanted = {};
            for (var i = 0; i < channelIds.length; i++) {
                if (channelIds[i]) { wanted[channelIds[i]] = true; }
            }
        }
        var xhr = new XMLHttpRequest();
        xhr.open('GET', url, true);
        xhr.timeout = 60000; // guide files can be big
        xhr.onload = function () {
            if (xhr.status !== 200 && xhr.status !== 0) {
                onError('EPG HTTP ' + xhr.status);
                return;
            }
            try {
                var text = xhr.responseText;
                var head = text.substring(0, 100).replace(/^\s+/, '');
                data = (head.charAt(0) === '{' || head.charAt(0) === '[')
                    ? parseJson(text, wanted)
                    : parseXmltv(text, wanted);
                loaded = true;
                var count = 0;
                for (var id in data) { count++; }
                onDone(count);
            } catch (e) {
                onError('EPG parse error: ' + (e.message || e));
            }
        };
        xhr.onerror = function () { onError('EPG network error'); };
        xhr.ontimeout = function () { onError('EPG request timed out'); };
        xhr.send();
    }

    /* Current and following programme for a channel, or null if unknown. */
    function nowNext(channelId) {
        var list = data[channelId];
        if (!list || !list.length) { return null; }
        var t = Date.now();
        for (var i = 0; i < list.length; i++) {
            if (list[i].start <= t && t < list[i].stop) {
                return { now: list[i], next: list[i + 1] || null };
            }
            if (list[i].start > t) {
                return { now: null, next: list[i] };
            }
        }
        return null; // all programmes are in the past
    }

    /* Current + upcoming programmes for the schedule panel (past ones dropped). */
    function schedule(channelId) {
        var list = data[channelId];
        if (!list || !list.length) { return []; }
        var t = Date.now();
        var out = [];
        for (var i = 0; i < list.length; i++) {
            if (list[i].stop > t) { out.push(list[i]); }
        }
        return out;
    }

    function fmtTime(ms) {
        var d = new Date(ms);
        var hh = d.getHours();
        var mm = d.getMinutes();
        return (hh < 10 ? '0' : '') + hh + ':' + (mm < 10 ? '0' : '') + mm;
    }

    function isLoaded() { return loaded; }

    function hasData(channelId) {
        return !!(data[channelId] && data[channelId].length);
    }

    return {
        load: load, nowNext: nowNext, schedule: schedule,
        fmtTime: fmtTime, isLoaded: isLoaded, hasData: hasData
    };
})();
