/* Aksara IPTV - app entry: playlist load, channel list UI, EPG, remote keys. */
(function () {
    'use strict';

    /*
     * No playlist ships with the app. Sources, in priority order:
     *   playlist: URL saved in Settings (localStorage) — first run opens Settings
     *   EPG:      EPG URL saved in Settings, else url-tvg="" from the playlist header
     */
    var PLAYLIST_KEY = 'aksara-iptv.playlistUrl';
    var EPG_KEY = 'aksara-iptv.epgUrl';

    var KEY = {
        LEFT: 37, UP: 38, RIGHT: 39, DOWN: 40,
        ENTER: 13, RETURN: 10009,
        CH_UP: 427, CH_DOWN: 428,
        RED: 403,
        PAUSE: 19,         // Pause/Break — and the vremote ⏸ button
        // desktop-browser aliases for TV-only remote buttons
        ESC: 27,           // -> RETURN (back)
        PAGE_UP: 33,       // -> CH_UP
        PAGE_DOWN: 34,     // -> CH_DOWN
        R: 82,             // -> RED (aspect/stretch)
        SPACE: 32          // -> PAUSE (play/pause)
    };

    /* UI layers: 'video' (nothing open), 'list', 'epg', 'settings', 'exit' */
    var uiState = 'video';

    var EPG_REFRESH_MS = 6 * 3600 * 1000; // re-download guide data every 6h

    var channels = [];
    var headerEpgUrl = '';      // url-tvg from the playlist, EPG fallback source
    var playingIndex = -1;
    var focusedIndex = 0;
    var epgFocusIndex = 0;      // selection in the schedule panel
    var epgItems = [];          // programmes currently shown in the panel
    var infoTimer = null;
    var toastTimer = null;

    var $list = document.getElementById('channel-list');
    var $items = document.getElementById('channel-items');
    var $infoBar = document.getElementById('info-bar');
    var $infoName = document.getElementById('info-name');
    var $infoMode = document.getElementById('info-mode');
    var $epgNow = document.getElementById('epg-now');
    var $epgNext = document.getElementById('epg-next');
    var $epgPanel = document.getElementById('epg-panel');
    var $epgTitle = document.getElementById('epg-panel-title');
    var $epgItems = document.getElementById('epg-panel-items');
    var $toast = document.getElementById('toast');

    var $settings = document.getElementById('settings');
    var $settingUrl = document.getElementById('setting-url');
    var $settingEpg = document.getElementById('setting-epg');
    var $settingSave = document.getElementById('setting-save');
    var $settingCancel = document.getElementById('setting-cancel');
    var settingsFocusables = [$settingUrl, $settingEpg, $settingSave, $settingCancel];
    var settingsFocus = 0;

    var $exit = document.getElementById('exit-confirm');
    var $exitYes = document.getElementById('exit-yes');
    var $exitNo = document.getElementById('exit-no');
    var exitChoiceYes = true;

    function getStored(key) {
        try { return window.localStorage.getItem(key) || ''; } catch (e) { return ''; }
    }

    function setStored(key, value) {
        try {
            if (value) { window.localStorage.setItem(key, value); }
            else { window.localStorage.removeItem(key); }
        } catch (e) {}
    }

    /* ---------- toast: transient status messages only ---------- */

    function toast(msg, sticky) {
        $toast.textContent = msg;
        $toast.classList.remove('hidden');
        clearTimeout(toastTimer);
        if (!sticky) {
            toastTimer = setTimeout(function () {
                $toast.classList.add('hidden');
            }, 3000);
        }
    }

    /* ---------- info bar: channel + EPG now/next ---------- */

    function renderInfoBar() {
        if (playingIndex < 0) { return; }
        var ch = channels[playingIndex];
        $infoName.textContent = ch.name;
        $infoMode.textContent = Player.currentModeLabel();

        var nn = ch.id ? EPG.nowNext(ch.id) : null;
        if (nn && nn.now) {
            $epgNow.textContent = 'Now   ' + EPG.fmtTime(nn.now.start) + '–' +
                EPG.fmtTime(nn.now.stop) + '   ' + nn.now.title;
        } else if (EPG.isLoaded()) {
            $epgNow.textContent = 'No programme data for this channel';
        } else {
            $epgNow.textContent = 'No EPG — set an EPG URL in Settings';
        }
        $epgNext.textContent = (nn && nn.next)
            ? 'Next  ' + EPG.fmtTime(nn.next.start) + '   ' + nn.next.title
            : '';
    }

    function showInfo() {
        if (playingIndex < 0 || uiState === 'epg') { return; }
        renderInfoBar();
        $infoBar.classList.remove('hidden');
        clearTimeout(infoTimer);
        infoTimer = setTimeout(hideInfo, 5000);
    }

    function hideInfo() {
        clearTimeout(infoTimer);
        $infoBar.classList.add('hidden');
    }

    /* ---------- EPG schedule panel (scrollable) ---------- */

    function renderEpgPanel() {
        var ch = channels[playingIndex];
        $epgTitle.textContent = 'Programme — ' + ch.name;
        epgItems = ch.id ? EPG.schedule(ch.id) : [];
        $epgItems.innerHTML = '';

        if (!epgItems.length) {
            var empty = document.createElement('li');
            empty.textContent = EPG.isLoaded()
                ? 'No programme data for this channel'
                : 'No EPG loaded — set an EPG URL in Settings';
            $epgItems.appendChild(empty);
            return;
        }

        var now = Date.now();
        for (var i = 0; i < epgItems.length; i++) {
            var p = epgItems[i];
            var li = document.createElement('li');
            var time = document.createElement('span');
            time.className = 'epg-time';
            time.textContent = EPG.fmtTime(p.start) + '–' + EPG.fmtTime(p.stop);
            li.appendChild(time);
            li.appendChild(document.createTextNode(p.title));
            if (p.start <= now && now < p.stop) { li.className = 'now'; }
            $epgItems.appendChild(li);
        }
        updateEpgPanelClasses();
    }

    function updateEpgPanelClasses() {
        var lis = $epgItems.children;
        for (var i = 0; i < lis.length; i++) {
            lis[i].classList.remove('focused');
        }
        var focused = lis[epgFocusIndex];
        if (focused) {
            focused.classList.add('focused');
            var top = focused.offsetTop - $epgItems.offsetTop;
            var viewH = $epgItems.clientHeight;
            if (top < $epgItems.scrollTop || top + focused.offsetHeight > $epgItems.scrollTop + viewH) {
                $epgItems.scrollTop = top - viewH / 2;
            }
        }
    }

    function showEpgPanel() {
        if (playingIndex < 0) { return; }
        uiState = 'epg';
        epgFocusIndex = 0;
        hideInfo();
        renderEpgPanel();
        $epgPanel.classList.remove('hidden');
    }

    function hideEpgPanel() {
        uiState = 'video';
        $epgPanel.classList.add('hidden');
    }

    /* ---------- channel list ---------- */

    function renderList() {
        $items.innerHTML = '';
        for (var i = 0; i < channels.length; i++) {
            var li = document.createElement('li');
            if (channels[i].id && EPG.hasData(channels[i].id)) {
                var badge = document.createElement('span');
                badge.className = 'epg-badge';
                badge.textContent = 'EPG';
                li.appendChild(badge); // floats right; must precede the text
            }
            li.appendChild(document.createTextNode(channels[i].name));
            $items.appendChild(li);
        }
        updateListClasses();
    }

    function updateListClasses() {
        var lis = $items.children;
        for (var i = 0; i < lis.length; i++) {
            lis[i].className = '';
            if (i === focusedIndex) { lis[i].className = 'focused'; }
            if (i === playingIndex) { lis[i].className += ' playing'; }
        }
        // keep focused item scrolled into view
        var focused = lis[focusedIndex];
        if (focused) {
            var top = focused.offsetTop - $items.offsetTop;
            var viewH = $items.clientHeight;
            if (top < $items.scrollTop || top + focused.offsetHeight > $items.scrollTop + viewH) {
                $items.scrollTop = top - viewH / 2;
            }
        }
    }

    function showList() {
        if (!channels.length) { showSettings(); return; }
        uiState = 'list';
        focusedIndex = playingIndex >= 0 ? playingIndex : 0;
        updateListClasses();
        $list.classList.remove('hidden');
    }

    function hideList() {
        uiState = 'video';
        $list.classList.add('hidden');
    }

    /* ---------- settings panel ---------- */

    function showSettings() {
        uiState = 'settings';
        // keep whatever is already in the field (e.g. the HTML default) when nothing is stored
        $settingUrl.value = getStored(PLAYLIST_KEY) || $settingUrl.value;
        $settingEpg.value = getStored(EPG_KEY) || $settingEpg.value;
        $settings.classList.remove('hidden');
        setSettingsFocus(0);
    }

    function hideSettings() {
        uiState = 'video';
        $settings.classList.add('hidden');
        $settingUrl.blur();
        $settingEpg.blur();
    }

    function setSettingsFocus(i) {
        settingsFocus = Math.max(0, Math.min(settingsFocusables.length - 1, i));
        settingsFocusables[settingsFocus].focus();
    }

    function saveSettings() {
        setStored(PLAYLIST_KEY, $settingUrl.value.trim());
        setStored(EPG_KEY, $settingEpg.value.trim());
        hideSettings();
        loadPlaylist();
    }

    /* ---------- exit confirm dialog ---------- */

    function showExit() {
        uiState = 'exit';
        exitChoiceYes = true;
        updateExitChoice();
        $exit.classList.remove('hidden');
    }

    function hideExit() {
        uiState = 'video';
        $exit.classList.add('hidden');
    }

    function updateExitChoice() {
        $exitYes.className = exitChoiceYes ? 'focused' : '';
        $exitNo.className = exitChoiceYes ? '' : 'focused';
    }

    function exitApp() {
        if (typeof tizen !== 'undefined' && tizen.application) {
            tizen.application.getCurrentApplication().exit();
        } else if (window.Soil) {
            Player.stop();
            window.close(); // Soil maps this to popping the window back to the launcher
        } else {
            // browsers cannot close a tab they did not open
            Player.stop();
            toast('Exited — close the browser tab', true);
        }
    }

    /* ---------- playback ---------- */

    function playChannel(index) {
        if (!channels.length) { return; }
        playingIndex = (index + channels.length) % channels.length;
        var ch = channels[playingIndex];
        toast('Loading ' + ch.name + '…', true);
        Player.play(ch.url, { userAgent: ch.userAgent });
        if (uiState === 'epg') {
            epgFocusIndex = 0;
            renderEpgPanel(); // zapping while the schedule is open updates it
        } else {
            showInfo();
        }
        updateListClasses();
    }

    function onPlayerStatus(state, detail) {
        if (state === 'playing') {
            toast('Playing');
        } else if (state === 'buffering') {
            toast('Buffering…', true);
        } else if (state === 'blocked') {
            toast('Autoplay blocked — click or press any key to start', true);
        } else if (state === 'ended') {
            toast('Stream ended');
        } else if (state === 'error') {
            toast('Stream failed: ' + (detail || 'unknown') + ' — CH+/- for another channel');
        }
    }

    /* ---------- remote keys ---------- */

    function registerTvKeys() {
        if (typeof tizen === 'undefined' || !tizen.tvinputdevice) { return; }
        var names = ['ChannelUp', 'ChannelDown', 'ColorF0Red'];
        for (var i = 0; i < names.length; i++) {
            try { tizen.tvinputdevice.registerKey(names[i]); } catch (e) {}
        }
    }

    function onKeyDown(e) {
        if (uiState === 'exit') { onExitKeys(e); return; }
        if (uiState === 'settings') { onSettingsKeys(e); return; }
        if (uiState === 'epg') { onEpgKeys(e); return; }

        switch (e.keyCode) {
            case KEY.UP:
                if (uiState === 'list') {
                    focusedIndex = Math.max(0, focusedIndex - 1);
                    updateListClasses();
                } else { showList(); }
                break;
            case KEY.DOWN:
                if (uiState === 'list') {
                    focusedIndex = Math.min(channels.length - 1, focusedIndex + 1);
                    updateListClasses();
                } else { showEpgPanel(); }
                break;
            case KEY.LEFT:
            case KEY.RED:
            case KEY.R:
                if (uiState === 'list') {
                    hideList();
                } else {
                    toast('Aspect: ' + Player.cycleDisplayMode(1));
                    showInfo();
                }
                break;
            case KEY.RIGHT:
                if (uiState === 'list') { hideList(); }
                else { showSettings(); }
                break;
            case KEY.ENTER:
                if (uiState === 'list') {
                    hideList();
                    playChannel(focusedIndex);
                } else { showList(); }
                break;
            case KEY.RETURN:
            case KEY.ESC:
                if (uiState === 'list') { hideList(); }
                else { showExit(); }
                e.preventDefault();
                break;
            case KEY.CH_UP:
            case KEY.PAGE_UP:
                playChannel(playingIndex + 1);
                break;
            case KEY.CH_DOWN:
            case KEY.PAGE_DOWN:
                playChannel(playingIndex - 1);
                break;
            case KEY.PAUSE:
            case KEY.SPACE:
                toast(Player.togglePause() ? 'Paused' : 'Playing');
                e.preventDefault();
                break;
        }
    }

    function onSettingsKeys(e) {
        switch (e.keyCode) {
            case KEY.UP:
                setSettingsFocus(settingsFocus - 1);
                e.preventDefault();
                break;
            case KEY.DOWN:
                setSettingsFocus(settingsFocus + 1);
                e.preventDefault();
                break;
            case KEY.ENTER:
                var el = settingsFocusables[settingsFocus];
                if (el === $settingSave) { saveSettings(); }
                else if (el === $settingCancel) { hideSettings(); }
                else { setSettingsFocus(settingsFocus + 1); } // done typing -> next field
                e.preventDefault();
                break;
            case KEY.RETURN:
            case KEY.ESC:
                hideSettings();
                e.preventDefault();
                break;
            // every other key falls through to the focused input (typing)
        }
    }

    function onEpgKeys(e) {
        switch (e.keyCode) {
            case KEY.UP:
                epgFocusIndex = Math.max(0, epgFocusIndex - 1);
                updateEpgPanelClasses();
                break;
            case KEY.DOWN:
                epgFocusIndex = Math.min(Math.max(0, epgItems.length - 1), epgFocusIndex + 1);
                updateEpgPanelClasses();
                break;
            case KEY.CH_UP:
            case KEY.PAGE_UP:
                playChannel(playingIndex + 1);
                break;
            case KEY.CH_DOWN:
            case KEY.PAGE_DOWN:
                playChannel(playingIndex - 1);
                break;
            case KEY.RETURN:
            case KEY.ESC:
                hideEpgPanel();
                break;
        }
        e.preventDefault();
    }

    function onExitKeys(e) {
        switch (e.keyCode) {
            case KEY.LEFT:
            case KEY.RIGHT:
                exitChoiceYes = !exitChoiceYes;
                updateExitChoice();
                break;
            case KEY.ENTER:
                hideExit();
                if (exitChoiceYes) { exitApp(); }
                break;
            case KEY.RETURN:
            case KEY.ESC:
                hideExit();
                break;
        }
        e.preventDefault();
    }

    /* ---------- boot ---------- */

    function start(list, epgUrl) {
        channels = list;
        headerEpgUrl = epgUrl || '';
        renderList();
        playChannel(0);
        loadEpg();
    }

    function loadEpg() {
        var url = getStored(EPG_KEY) || headerEpgUrl;
        if (!url) { return; }
        var ids = [];
        for (var i = 0; i < channels.length; i++) {
            if (channels[i].id) { ids.push(channels[i].id); }
        }
        EPG.load(url, ids, function (count) {
            toast('EPG loaded (' + count + ' channels)');
            renderList(); // adds the EPG badges
            if (!$infoBar.classList.contains('hidden')) { renderInfoBar(); }
            if (uiState === 'epg') { renderEpgPanel(); }
        }, function (err) {
            toast(err);
        });
    }

    function loadPlaylist() {
        var url = getStored(PLAYLIST_KEY);
        if (!url) {
            toast('Welcome — set your playlist URL to start', true);
            showSettings();
            return;
        }
        toast('Loading playlist…', true);
        Playlist.load(url, start, function (err) {
            toast(err + ' — check the URL in Settings', true);
            showSettings();
        });
    }

    /* Touch fallback: on a phone (Soil) there is no remote, so wire the on-screen
       controls to click. The TV keeps using the arrow/OK key handlers above. */
    function wireTouch() {
        $settingSave.addEventListener('click', saveSettings);
        $settingCancel.addEventListener('click', hideSettings);
        $exitYes.addEventListener('click', function () { hideExit(); exitApp(); });
        $exitNo.addEventListener('click', hideExit);

        $items.addEventListener('click', function (e) {
            var li = e.target.closest('li');
            if (!li) { return; }
            var idx = Array.prototype.indexOf.call($items.children, li);
            if (idx >= 0) { hideList(); playChannel(idx); }
        });
        $epgItems.addEventListener('click', function () { hideEpgPanel(); });
    }

    function boot() {
        Player.init(onPlayerStatus);
        registerTvKeys();
        wireTouch();
        document.addEventListener('keydown', onKeyDown);
        document.addEventListener('visibilitychange', function () {
            if (document.hidden) { Player.suspend(); } else { Player.restore(); }
        });
        // in-app "cron": re-download the guide so old days fall away and
        // new days appear while the TV stays on
        setInterval(loadEpg, EPG_REFRESH_MS);
        loadPlaylist();
    }

    window.addEventListener('load', boot);
})();
