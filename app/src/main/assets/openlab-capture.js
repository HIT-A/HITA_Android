// Read only the active center's timetable response and visible directory/card fields.
(() => {
    'use strict';
    if (self !== top || Object.hasOwn(window, 'hitaOpenLab')) return;

    const CAPTURE_FIELDS = ['scheduleId', 'subjectName', 'classDate', 'startTime', 'endTime',
        'labName', 'labAddress', 'tableNo', 'eduWeek'];
    const MAX_ROWS = 300;
    const MAX_BYTES = 1_000_000;
    const route = () => location.pathname.split('/').filter(Boolean);
    const center = () => {
        const [code, page, tail] = route();
        return !tail && page === 'booking' && /^[a-z][a-z0-9_]{1,19}$/.test(code) ? code : null;
    };
    const inSchedule = () => center() !== null && /^#\/lesson(?:\?|$)/.test(location.hash);
    const inDirectory = () => ['', '/index'].includes(location.pathname.replace(/\/$/, ''));
    let latest;

    function isEndpoint(url, code) {
        if (!code || !url) return false;
        try {
            const address = new URL(url, document.baseURI);
            return address.origin === location.origin && address.pathname === `/${code}/StuApi/view/lesson/ckkb`;
        } catch {
            return false;
        }
    }

    function publicSchedule(input) {
        let data = input;
        try {
            if (typeof input === 'string' && input.length <= MAX_BYTES) data = JSON.parse(input);
        } catch {
            return {status: 'invalid'};
        }
        if (data?.code == null || !['string', 'number'].includes(typeof data.code)) return {status: 'invalid'};
        if (String(data.code) === '1003') return {status: 'auth'};
        if (String(data.code) !== '0') return {status: 'server'};
        if (!Array.isArray(data.result) || data.result.length > MAX_ROWS) return {status: 'invalid'};
        const rows = [];
        for (const item of data.result) {
            if (item === null || typeof item !== 'object' || Array.isArray(item)) return {status: 'invalid'};
            const row = {};
            for (const key of CAPTURE_FIELDS) {
                if (typeof item[key] === 'string') row[key] = item[key].substring(0, 240);
                else if (Number.isFinite(item[key])) row[key] = item[key];
            }
            rows.push(row);
        }
        return {status: 'ok', rows};
    }

    function responseStatus(url, code, status, redirected = false) {
        if (status === 401 || status === 403) return 'auth';
        if (url) {
            try {
                const end = new URL(url);
                if (end.origin === location.origin && end.pathname.replace(/\/$/, '').endsWith('/login')) return 'auth';
                if (end.origin === 'https://ids.hit.edu.cn' && end.pathname === '/authserver/login') return 'auth';
            } catch { return 'network'; }
        }
        if (redirected || status < 200 || status >= 300 || !isEndpoint(url, code)) return 'network';
        return null;
    }

    function watch(address, method) {
        const code = center();
        if (String(method).toUpperCase() !== 'POST' || !inSchedule() || !isEndpoint(address, code)) return null;
        const record = {code, url: location.href, result: null, at: 0};
        latest = record;
        return record;
    }

    function active(record) { return latest === record && record.url === location.href; }
    function store(record, result) {
        if (!active(record)) return;
        record.result = result;
        record.at = Date.now();
    }

    addEventListener('hashchange', () => {
        if (latest && !active(latest)) latest = null;
    });
    const meta = new WeakMap();
    const nativeOpen = XMLHttpRequest.prototype.open;
    const nativeSend = XMLHttpRequest.prototype.send;
    XMLHttpRequest.prototype.open = function(method, address) {
        const value = nativeOpen.apply(this, arguments);
        meta.set(this, {address, method});
        return value;
    };
    XMLHttpRequest.prototype.send = function() {
        const request = meta.get(this);
        const record = request && watch(request.address, request.method);
        if (record) this.addEventListener('loadend', () => {
            if (meta.get(this) !== request || !active(record)) return;
            const failed = responseStatus(this.responseURL, record.code, this.status);
            if (failed) {
                store(record, {status: failed});
                return;
            }
            const body = this.responseType === '' || this.responseType === 'text' ? this.responseText :
                this.responseType === 'json' ? this.response : null;
            store(record, publicSchedule(body));
        }, {once: true});
        return nativeSend.apply(this, arguments);
    };

    async function bodyText(reply, record) {
        const reader = reply.clone().body?.getReader();
        if (!reader) return null;
        const utf8 = new TextDecoder();
        let bytes = 0;
        let text = '';
        for (;;) {
            const chunk = await reader.read();
            if (chunk.done) return text + utf8.decode();
            bytes += chunk.value.length;
            if (bytes > MAX_BYTES || !active(record)) {
                reader.cancel().catch(() => {});
                return null;
            }
            text += utf8.decode(chunk.value, {stream: true});
        }
    }
    const nativeFetch = window.fetch;
    window.fetch = function(resource, options) {
        const response = nativeFetch.apply(this, arguments);
        const record = watch(resource?.url ?? resource, options?.method ?? resource?.method);
        if (record) response.then(async reply => {
            if (!active(record)) return;
            const failed = responseStatus(reply.url, record.code, reply.status, reply.redirected);
            store(record, failed ? {status: failed} : publicSchedule(await bodyText(reply, record)));
        }).catch(() => store(record, {status: 'network'}));
        return response;
    };

    function visibleEntries(visitor) {
        const nodes = document.querySelectorAll('button, a, li, p, div, span, h1, h2, h3, h4');
        // A leaf is a more precise click target than its wrapping container.
        for (let i = Math.min(nodes.length, 2500); i-- > 0;) {
            const node = nodes[i];
            const caption = node.textContent?.replace(/\s/g, '') ?? '';
            if (caption.length > 1 && caption.length <= 36 && node.getClientRects().length && visitor(node, caption)) return true;
        }
        return false;
    }

    function names() {
        const found = new Set();
        const suffix = '点击进入';
        visibleEntries((_, caption) => {
            if (!caption.endsWith(suffix)) return false;
            const name = caption.slice(0, -suffix.length);
            if (!name.includes(suffix) && /^[\p{Script=Han}A-Za-z0-9（）()·-]{2,32}$/u.test(name)) found.add(name);
            return found.size === 32;
        });
        return Array.from(found).reverse();
    }

    function clickEntry(title, allowSuffix) {
        return visibleEntries((node, caption) => {
            if (caption !== title && (!allowSuffix || caption !== `${title}点击进入`)) return false;
            node.click();
            return true;
        });
    }

    function scheduleCards(content) {
        const pieces = content.split(/(实验名称|上课时间|实验室名称|实验室地址|座位号)\s*[:：]?\s*/);
        const cards = [];
        let row;
        for (let i = 1; i + 1 < pieces.length; i += 2) {
            const value = pieces[i + 1].replace(/\s+/g, ' ').trim();
            switch (pieces[i]) {
                case '实验名称':
                    if (cards.length === MAX_ROWS) return null;
                    row = {subjectName: value.slice(0, 240)};
                    cards.push(row);
                    break;
                case '上课时间': {
                    const match = /^(\d{4}-\d{2}-\d{2})\s*(\d{2}:\d{2}(?::\d{2})?)(?![\d:])/.exec(value);
                    if (!row || !match) return null;
                    row.classDate = match[1];
                    row.startTime = match[2];
                    row.eduWeek = /第\s*(\d{1,2})\s*周/.exec(value)?.[1];
                    break;
                }
                case '实验室名称': if (row) row.labName = value.slice(0, 240); break;
                case '实验室地址': if (row) row.labAddress = value.slice(0, 240); break;
                case '座位号': if (row) row.tableNo = /^\d{0,32}/.exec(value)[0]; break;
            }
        }
        return cards.length > 0 && cards.every(row => row.classDate && row.labAddress !== undefined && row.tableNo !== undefined)
            ? {status: 'ok_page', rows: cards} : null;
    }

    window.hitaOpenLab = (action, label, lastRead) => {
        switch (action) {
            case 'list': return inDirectory() ? names() : [];
            case 'center': return inDirectory() && clickEntry(label, true);
            case 'lessons': return center() !== null && !inSchedule() && !location.hash.startsWith('#/login') && clickEntry('查看课表', false);
            case 'read': {
                if (!inSchedule()) break;
                const record = latest && active(latest) ? latest : null;
                const result = record?.result;
                if (result?.status === 'auth' || result?.rows?.length > 0) return result;
                const raw = document.body?.innerText ?? '';
                const content = raw.length <= 250000 ? raw : '';
                if (/登录证书失效[，,.。\s]*请重新登录/.test(content)) return {status: 'auth'};
                if (lastRead || result && Date.now() - record.at >= 700) return scheduleCards(content) ?? result ?? {status: 'invalid'};
                break;
            }
        }
        return {status: 'pending'};
    };
})();
