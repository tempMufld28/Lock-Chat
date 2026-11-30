(function () {
    'use strict';

    const ALLOWED_APK_PREFIX = 'https://github.com/tempMufld28/Lock-Chat/releases/';
    const RELEASE_JSON_URL = './release.json';
    const GITHUB_API_LATEST = 'https://api.github.com/repos/tempMufld28/Lock-Chat/releases/latest';
    const CACHE_KEY = 'lockchat_latest_release_v1';
    const CACHE_TTL_MS = 15 * 60 * 1000;
    const FETCH_TIMEOUT_MS = 5000;

    const STATUS_CLASSES = ['is-ble', 'is-lora', 'is-failover'];

    const TELEMETRY_SCENARIOS = {
        ble: {
            statusClass: 'is-ble',
            statusLabel: 'ONLINE · BLE',
            channel: 'BLE_DIRECT (GATT 5.0)',
            latency: '18 ms',
            range: '~35 m directo',
            crypto: 'E2E Local + GATT ACK',
            signalValue: 92,
            signalLabel: '-48 dBm · 92% (Óptimo)',
            logs: [
                '[00:01] ble_transport: GATT server + scanner activos (LC_node_9f4a)',
                '[00:02] peer_bind: @koda_nodo verificado por CHAR_INFO · RSSI -48 dBm',
                '[00:03] tx_queue: msg #a84c entregado con ACK en 18 ms'
            ]
        },
        lora: {
            statusClass: 'is-lora',
            statusLabel: 'ONLINE · LoRa',
            channel: 'LORA_USB (ESP32 + SX1262)',
            latency: '420 ms',
            range: '3.8 km línea de vista',
            crypto: '915 MHz · OTG Serial',
            signalValue: 78,
            signalLabel: '-84 dBm · SNR +7.5 dB · 78%',
            logs: [
                '[00:01] usb_host: Heltec V3 (CP2102) enumerado vía OTG sin root',
                '[00:02] lora_radio: banda 915 MHz · SF9 · enlace estable con @vega_lora',
                '[00:03] tx_serial: trama LoRa confirmada · SNR +7.5 dB · 0 pérdidas'
            ]
        },
        failover: {
            statusClass: 'is-failover',
            statusLabel: 'FAILOVER · BLE',
            channel: 'USB_DETACH -> BLE_DIRECT',
            latency: '26 ms',
            range: 'Cercanía BLE activa',
            crypto: 'Cola preservada · 0 pérdidas',
            signalValue: 68,
            signalLabel: '-64 dBm · 68% (Conmutado)',
            logs: [
                '[00:01] usb_event: ACTION_USB_DEVICE_DETACHED recibido en puerto serial',
                '[00:02] transport_mgr: conmutando transporte activo LORA_USB -> BLE_DIRECT',
                '[00:03] tx_queue: sesión intacta · msg #b109 reenviado por GATT con ACK'
            ]
        }
    };

    let toastTimerId = null;

    function isAllowedReleaseUrl(rawUrl) {
        if (typeof rawUrl !== 'string' || rawUrl.trim() === '') {
            return false;
        }
        try {
            const parsed = new URL(rawUrl);
            return (
                parsed.protocol === 'https:' &&
                parsed.hostname === 'github.com' &&
                parsed.href.startsWith(ALLOWED_APK_PREFIX)
            );
        } catch (_err) {
            return false;
        }
    }

    function sanitizePlainText(value, maxLength) {
        if (typeof value !== 'string') {
            return '';
        }
        const cleaned = value.replace(/[\u0000-\u001F\u007F]+/g, ' ').replace(/\s+/g, ' ').trim();
        if (typeof maxLength === 'number' && cleaned.length > maxLength) {
            return cleaned.slice(0, maxLength - 1) + '…';
        }
        return cleaned;
    }

    function extractSha256FromRelease(release) {
        if (!release || typeof release !== 'object') {
            return '';
        }
        const assets = Array.isArray(release.assets) ? release.assets : [];
        for (let i = 0; i < assets.length; i += 1) {
            const asset = assets[i];
            if (asset && typeof asset.digest === 'string') {
                const match = /^sha256:([0-9a-fA-F]{64})$/.exec(asset.digest.trim());
                if (match) {
                    return match[1].toLowerCase();
                }
            }
        }
        if (typeof release.body === 'string') {
            const bodyMatch = /SHA-?256[^0-9a-fA-F]*([0-9a-fA-F]{64})/i.exec(release.body);
            if (bodyMatch) {
                return bodyMatch[1].toLowerCase();
            }
        }
        return '';
    }

    function pickApkUrl(assets) {
        if (!Array.isArray(assets)) {
            return '';
        }
        let fallbackApk = '';
        for (let i = 0; i < assets.length; i += 1) {
            const asset = assets[i];
            if (!asset || typeof asset.name !== 'string' || typeof asset.browser_download_url !== 'string') {
                continue;
            }
            const lowerName = asset.name.toLowerCase();
            if (!lowerName.endsWith('.apk')) {
                continue;
            }
            if (!isAllowedReleaseUrl(asset.browser_download_url)) {
                continue;
            }
            if (lowerName === 'lock-chat.apk') {
                return asset.browser_download_url;
            }
            if (!fallbackApk) {
                fallbackApk = asset.browser_download_url;
            }
        }
        return fallbackApk;
    }

    function applyReleaseToDom(data) {
        if (!data || typeof data !== 'object') {
            return;
        }

        const navBadge = document.getElementById('navVersionBadge');
        const versionMeta = document.getElementById('versionMeta');
        const releaseNotes = document.getElementById('releaseNotes');
        const sha256Value = document.getElementById('sha256Value');
        const downloadBtn = document.getElementById('downloadBtn');
        const releasesHistoryLink = document.getElementById('releasesHistoryLink');

        const tag = sanitizePlainText(data.tag, 32);
        const publishedAt = sanitizePlainText(data.publishedAt, 20);
        const sizeLabel = sanitizePlainText(data.sizeLabel, 64);
        const notes = sanitizePlainText(data.notes, 240);
        const sha256 = sanitizePlainText(data.sha256, 96);

        if (tag && navBadge) {
            navBadge.textContent = tag;
            if (document.body) {
                document.body.dataset.version = tag.replace(/^v/i, '');
            }
        }

        if (versionMeta && (tag || publishedAt || sizeLabel)) {
            const parts = [];
            if (tag) parts.push(tag);
            if (publishedAt) parts.push(publishedAt);
            if (sizeLabel) parts.push(sizeLabel);
            versionMeta.textContent = parts.join(' · ');
        }

        if (notes && releaseNotes) {
            releaseNotes.textContent = notes;
        }

        if (sha256 && sha256Value) {
            sha256Value.textContent = sha256;
        }

        if (downloadBtn && isAllowedReleaseUrl(data.apkUrl)) {
            downloadBtn.setAttribute('href', data.apkUrl);
        }

        if (releasesHistoryLink && isAllowedReleaseUrl(data.releasesUrl)) {
            releasesHistoryLink.setAttribute('href', data.releasesUrl);
        }
    }

    function readCachedRelease() {
        try {
            if (typeof sessionStorage === 'undefined') {
                return null;
            }
            const raw = sessionStorage.getItem(CACHE_KEY);
            if (!raw) {
                return null;
            }
            const parsed = JSON.parse(raw);
            if (!parsed || typeof parsed.fetchedAt !== 'number' || !parsed.payload) {
                return null;
            }
            if (Date.now() - parsed.fetchedAt > CACHE_TTL_MS) {
                return null;
            }
            return parsed.payload;
        } catch (_err) {
            return null;
        }
    }

    function writeCachedRelease(payload) {
        try {
            if (typeof sessionStorage === 'undefined') {
                return;
            }
            sessionStorage.setItem(CACHE_KEY, JSON.stringify({
                fetchedAt: Date.now(),
                payload: payload
            }));
        } catch (_err) {
            // sessionStorage puede estar deshabilitado en modo privado
        }
    }

    async function fetchJsonWithTimeout(url, headers) {
        const controller = typeof AbortController !== 'undefined' ? new AbortController() : null;
        const timer = controller ? setTimeout(() => controller.abort(), FETCH_TIMEOUT_MS) : null;
        try {
            const response = await fetch(url, {
                method: 'GET',
                headers: headers || {},
                signal: controller ? controller.signal : undefined
            });
            if (!response.ok) {
                throw new Error('HTTP ' + response.status);
            }
            return await response.json();
        } finally {
            if (timer !== null) {
                clearTimeout(timer);
            }
        }
    }

    async function hydrateReleaseInfo() {
        let baseData = {};
        try {
            const localRelease = await fetchJsonWithTimeout(RELEASE_JSON_URL, {
                Accept: 'application/json'
            });
            if (localRelease && typeof localRelease === 'object') {
                baseData = localRelease;
                applyReleaseToDom(baseData);
            }
        } catch (_err) {
            // Mantener valores estáticos de respaldo en HTML
        }

        const cached = readCachedRelease();
        if (cached) {
            applyReleaseToDom(Object.assign({}, baseData, cached));
            return;
        }

        try {
            const ghRelease = await fetchJsonWithTimeout(GITHUB_API_LATEST, {
                Accept: 'application/vnd.github+json'
            });
            if (!ghRelease || typeof ghRelease !== 'object') {
                return;
            }

            const apkUrl = pickApkUrl(ghRelease.assets);
            const sha256 = extractSha256FromRelease(ghRelease);
            const publishedDate = typeof ghRelease.published_at === 'string'
                ? ghRelease.published_at.slice(0, 10)
                : '';

            const merged = {
                tag: sanitizePlainText(ghRelease.tag_name, 32) || baseData.tag || '',
                publishedAt: publishedDate || baseData.publishedAt || '',
                sizeLabel: baseData.sizeLabel || 'Debug/Release APK · Android 8.0+',
                apkUrl: apkUrl || baseData.apkUrl || '',
                releasesUrl: isAllowedReleaseUrl(ghRelease.html_url)
                    ? ghRelease.html_url
                    : (baseData.releasesUrl || ''),
                sha256: sha256 || baseData.sha256 || '',
                notes: sanitizePlainText(ghRelease.body, 220) || baseData.notes || ''
            };

            writeCachedRelease(merged);
            applyReleaseToDom(merged);
        } catch (_err) {
            // Silencioso si está offline o limitado por rate-limit de GitHub
        }
    }

    function initAriaTabs() {
        const tablists = document.querySelectorAll('[role="tablist"]');
        tablists.forEach((tablist) => {
            const tabs = Array.from(tablist.querySelectorAll('[role="tab"]'));
            if (tabs.length === 0) {
                return;
            }

            function activateTab(targetTab, moveFocus) {
                tabs.forEach((tab) => {
                    const isSelected = tab === targetTab;
                    tab.setAttribute('aria-selected', isSelected ? 'true' : 'false');
                    tab.tabIndex = isSelected ? 0 : -1;

                    const panelId = tab.getAttribute('aria-controls');
                    if (panelId) {
                        const panel = document.getElementById(panelId);
                        if (panel) {
                            panel.hidden = !isSelected;
                        }
                    }
                });

                if (moveFocus) {
                    targetTab.focus();
                }
            }

            tabs.forEach((tab) => {
                tab.addEventListener('click', () => {
                    activateTab(tab, false);
                });
            });

            tablist.addEventListener('keydown', (event) => {
                const currentIndex = tabs.indexOf(document.activeElement);
                if (currentIndex === -1) {
                    return;
                }

                let nextIndex = null;
                if (event.key === 'ArrowRight' || event.key === 'ArrowDown') {
                    nextIndex = (currentIndex + 1) % tabs.length;
                } else if (event.key === 'ArrowLeft' || event.key === 'ArrowUp') {
                    nextIndex = (currentIndex - 1 + tabs.length) % tabs.length;
                } else if (event.key === 'Home') {
                    nextIndex = 0;
                } else if (event.key === 'End') {
                    nextIndex = tabs.length - 1;
                }

                if (nextIndex !== null) {
                    event.preventDefault();
                    activateTab(tabs[nextIndex], true);
                }
            });
        });
    }

    function swapStatusClass(element, nextClass) {
        if (!element) {
            return;
        }
        STATUS_CLASSES.forEach((cls) => element.classList.remove(cls));
        element.classList.add(nextClass);
    }

    function initTelemetrySimulator() {
        const buttons = Array.from(document.querySelectorAll('.telemetry-btn[data-scenario]'));
        if (buttons.length === 0) {
            return;
        }

        const statusPill = document.getElementById('telemetryStatusPill');
        const channelEl = document.getElementById('telemetryChannel');
        const latencyEl = document.getElementById('telemetryLatency');
        const rangeEl = document.getElementById('telemetryRange');
        const cryptoEl = document.getElementById('telemetryCrypto');
        const signalBar = document.getElementById('telemetrySignalBar');
        const signalFill = document.getElementById('telemetrySignalFill');
        const signalLabel = document.getElementById('telemetrySignalLabel');
        const logEls = [
            document.getElementById('telemetryLog1'),
            document.getElementById('telemetryLog2'),
            document.getElementById('telemetryLog3')
        ];

        function applyScenario(key) {
            const scenario = TELEMETRY_SCENARIOS[key];
            if (!scenario) {
                return;
            }

            buttons.forEach((btn) => {
                const active = btn.getAttribute('data-scenario') === key;
                btn.setAttribute('aria-pressed', active ? 'true' : 'false');
            });

            if (statusPill) {
                statusPill.textContent = scenario.statusLabel;
                swapStatusClass(statusPill, scenario.statusClass);
            }
            if (channelEl) channelEl.textContent = scenario.channel;
            if (latencyEl) latencyEl.textContent = scenario.latency;
            if (rangeEl) rangeEl.textContent = scenario.range;
            if (cryptoEl) cryptoEl.textContent = scenario.crypto;
            if (signalLabel) signalLabel.textContent = scenario.signalLabel;
            if (signalBar) {
                signalBar.setAttribute('aria-valuenow', String(scenario.signalValue));
            }
            swapStatusClass(signalFill, scenario.statusClass);

            for (let i = 0; i < logEls.length; i += 1) {
                if (logEls[i] && typeof scenario.logs[i] === 'string') {
                    logEls[i].textContent = scenario.logs[i];
                }
            }
        }

        buttons.forEach((btn) => {
            btn.addEventListener('click', () => {
                applyScenario(btn.getAttribute('data-scenario'));
            });
        });
    }

    function showToast(message) {
        const toast = document.getElementById('toast');
        if (!toast) {
            return;
        }

        toast.textContent = message;
        toast.classList.add('show');

        if (toastTimerId !== null) {
            clearTimeout(toastTimerId);
        }
        toastTimerId = setTimeout(() => {
            toast.classList.remove('show');
            toastTimerId = null;
        }, 4000);
    }

    async function copyText(text) {
        if (navigator.clipboard && typeof navigator.clipboard.writeText === 'function') {
            await navigator.clipboard.writeText(text);
            return;
        }
        const tempInput = document.createElement('textarea');
        tempInput.value = text;
        tempInput.setAttribute('readonly', '');
        tempInput.className = 'skip-link';
        document.body.appendChild(tempInput);
        tempInput.select();
        const copied = document.execCommand('copy');
        document.body.removeChild(tempInput);
        if (!copied) {
            throw new Error('Copy failed');
        }
    }

    function initActions() {
        const downloadBtn = document.getElementById('downloadBtn');
        const copyShaBtn = document.getElementById('copyShaBtn');
        const sha256Value = document.getElementById('sha256Value');

        if (downloadBtn) {
            downloadBtn.addEventListener('click', () => {
                showToast('> Descarga iniciada. Verifica la suma SHA-256 antes de instalar.');
            });
        }

        if (copyShaBtn && sha256Value) {
            copyShaBtn.addEventListener('click', async () => {
                const value = (sha256Value.textContent || '').trim();
                if (!value) {
                    return;
                }
                try {
                    await copyText(value);
                    showToast('> SHA-256 copiado al portapapeles.');
                } catch (_err) {
                    showToast('> No se pudo copiar automáticamente; selecciona el hash manualmente.');
                }
            });
        }
    }

    function init() {
        initAriaTabs();
        initTelemetrySimulator();
        initActions();
        hydrateReleaseInfo();
    }

    if (typeof document !== 'undefined') {
        if (document.readyState === 'loading') {
            document.addEventListener('DOMContentLoaded', init);
        } else {
            init();
        }
    }

    if (typeof module !== 'undefined' && module.exports) {
        module.exports = {
            ALLOWED_APK_PREFIX,
            isAllowedReleaseUrl,
            extractSha256FromRelease,
            pickApkUrl,
            sanitizePlainText,
            init
        };
    }
})();
