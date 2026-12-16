'use strict';
const $ = id => document.getElementById(id);
const paths = {
    logo: 'M3 6h18v4a2 2 0 0 0 0 4v4H3v-4a2 2 0 0 0 0-4z M14 6v2m0 3v2m0 3v2',
    grid: 'M3 3h7v7H3z M14 3h7v7h-7z M3 14h7v7H3z M14 14h7v7h-7z',
    plus: 'M5 12h14 M12 5v14', right:'m9 6 6 6-6 6', close:'m6 6 12 12M18 6 6 18',
    refresh: 'M21 10a9 9 0 0 0-16-4L3 9 M3 4v5h5 M3 14a9 9 0 0 0 16 4l2-3 M21 20v-5h-5',
    logout: 'M10 4H4v16h6 M10 12h11m-5-5 5 5-5 5',
    lock: 'M5 10h14v11H5z M8 10V7a4 4 0 0 1 8 0v3 M12 14v3',
    shield: 'M12 2 3.5 6v5c0 5 4 9 8.5 11 4.5-2 8.5-6 8.5-11V6z M8.5 12l2.5 2.5 5-5',
    external: 'M11 5H4v15h15v-7 M14 4h6v6 M20 4l-9 9',
    globe: 'M21 12a9 9 0 1 1-18 0 9 9 0 1 1 18 0 M3 12h18 M12 3c-5 4-5 14 0 18 5-4 5-14 0-18',
    server: 'M3 4h18v6H3z M3 14h18v6H3z M7 7h.5M7 17h.5',
    database: 'M4 6c0-4.5 16-4.5 16 0s-16 4.5-16 0v12c0 4.5 16 4.5 16 0V6 M4 12c0 4.5 16 4.5 16 0',
    layers: 'M2 7l10-5 10 5-10 5z M2 12l10 5 10-5 M2 17l10 5 10-5',
    info: 'M21 12a9 9 0 1 1-18 0 9 9 0 1 1 18 0 M12 11v5m0-9v.6',
    play: 'M6 4v16l13-8z', stop: 'M5 5h14v14H5z',
    cinema: 'M3 5h18v13H3z M9 21h6m-3-3v3 M10 9l4 2.5-4 2.5z',
    goods: 'M5 8h14l2 13H3z M8 10V7a4 4 0 1 1 8 0v3'
};
function icon(name) {
    const i = document.createElement('i');
    i.setAttribute('aria-hidden', 'true');
    // Paths are static. All values returned by the manager go through textContent.
    i.innerHTML = '<svg viewBox="0 0 24 24"><path d="' + paths[name] + '"/></svg>';
    return i;
}
document.querySelectorAll('[data-icon]').forEach(el => el.replaceWith(icon(el.dataset.icon)));
function element(tag, value, cls) {
    const el = document.createElement(tag);
    if (value != null) el.textContent = value;
    if (cls) el.className = cls;
    return el;
}

const labels = { healthy: '정상', stopped: '중지', unhealthy: '응답 실패', unknown: '확인 불가',
    missing: '미설치', starting: '시작 중', checking: '확인 중', partial: '점검 필요' };
const services = { app: ['앱 서버','server'], db: ['PostgreSQL','database'], redis: ['Redis','layers'] };
const names = Object.keys(services);
const formatTime = date => new Date(date).toLocaleTimeString('ko-KR', { hourCycle: 'h23', hour:'2-digit', minute:'2-digit', second:'2-digit' });
function size(bytes) {
    if (bytes == null) return '—';
    const unit = Math.min(4, Math.floor(Math.log(Math.max(1, bytes))/Math.log(1024)));
    return (bytes / 1024 ** unit).toLocaleString('ko-KR', { maximumFractionDigits: 2 }) + ' ' + ['B','KB','MB','GB','TB'][unit];
}
function duration(data) {
    if (!data.running || !data.startedAt) return '—';
    const minutes = Math.max(0, Math.floor((Date.now() - Date.parse(data.startedAt)) / 60000));
    if (minutes < 1) return '1분 미만';
    if (minutes < 60) return minutes + '분';
    if (minutes < 1440) return Math.floor(minutes/60) + '시간 ' + minutes%60 + '분';
    return Math.floor(minutes/1440) + '일 ' + Math.floor(minutes/60)%24 + '시간';
}

let token = sessionStorage.getItem('consoleSession');
let active = null;
let sites = [];
let listBusy = false;
let operating = false;
let timer;
const samples = new Map();
const events = new Map();
const fetching = new Set();
const grant = location.hash.slice(1);
if (grant) history.replaceState(null, '', '/');

function lock(message) {
    clearTimeout(timer);
    token = null;
    sessionStorage.removeItem('consoleSession');
    document.querySelectorAll('dialog[open]').forEach(dialog => dialog.close());
    $('console').hidden = true;
    $('loading').hidden = true;
    $('locked').hidden = false;
    if (message) $('lockMessage').textContent = message;
    for (const id of ['sites', 'services', 'events']) $(id).replaceChildren();
    samples.clear();
    events.clear();
}
async function api(path, body, key = token) {
    const response = await fetch('/api/' + path, {
        headers: { Authorization: 'Bearer ' + key, 'Content-Type': 'application/json' },
        method: body ? 'POST' : 'GET', body: body ? JSON.stringify(body) : undefined,
        credentials: 'omit', cache: 'no-store', signal: AbortSignal.timeout(30000)
    });
    if (response.status === 401) {
        lock();
        throw new Error('접속이 만료되었습니다. 관리자로 실행.cmd를 다시 열어 주세요.');
    }
    if (!response.headers.get('Content-Type')?.includes('application/json')) throw new Error('관리 서버를 확인하세요.');
    const data = await response.json();
    if (!response.ok) throw new Error(data.error || '요청을 처리할 수 없습니다.');
    return data;
}
function displayError(error, target = 'error') {
    $(target).hidden = !error;
    $(target).textContent = !error ? '' : (error instanceof TypeError || error.name === 'TimeoutError')
        ? '관리 서버와 연결할 수 없습니다. 관리자로 실행.cmd를 다시 열어 주세요.' : error.message;
}
function summarize(sample) {
    if (!sample) return 'checking';
    const states = names.map(name => sample[name].state);
    if (states.every(state => state === states[0])) return states[0];
    return states.includes('starting') ? 'starting' : 'partial';
}
function badge(el, state, overall) {
    el.dataset.state = state;
    el.textContent = overall && state === 'healthy' ? '전체 정상' : labels[state];
}
function service(key, sample, site) {
    const data = sample?.[key] ?? { state: 'checking', detail: '응답을 기다리고 있습니다.' };
    const card = element('article', null, 'service box');
    card.dataset.service = key;
    card.dataset.state = data.state;
    const head = element('div', null, 'service-head');
    const symbol = element('span', null, 'symbol');
    symbol.append(icon(services[key][1]));
    const status = element('span', null, 'badge');
    badge(status, data.state);
    head.append(symbol, element('h3', services[key][0]), status);
    const metrics = element('dl');
    const add = (term, value) => {
        const row = element('div');
        row.append(element('dt',term), element('dd',value));
        metrics.append(row);
    };
    if (key === 'app') {
        add('가동 시간', duration(data));
        add('컨테이너', data.running ? '실행 중' : data.state === 'stopped' ? '중지' : '—');
        add('호스트 포트', site.port);
    } else if (key === 'db') {
        add('현재 연결 / 최대', data.connections == null ? '—' : data.connections + ' / ' + data.maxConnections);
        add('DB 크기', size(data.sizeBytes));
        add('버전', data.version ?? '—');
    } else {
        add('사용 메모리', size(data.memoryBytes));
        add('저장된 키', data.keys == null ? '—' : data.keys.toLocaleString('ko-KR') + '개');
        add('가동 시간', duration(data));
    }
    add('점검 시간', data.latencyMs == null ? '—' : data.latencyMs + ' ms');
    card.append(head, element('p', data.detail, 'detail'), metrics);
    return card;
}
function record(slug, sample) {
    const old = samples.get(slug);
    const entries = events.get(slug) ?? [];
    if (!old) {
        const state = summarize(sample);
        entries.unshift({ at: sample.checkedAt, text: '첫 점검 · ' + names.map(k => services[k][0] + ' ' + labels[sample[k].state]).join('  /  '), state });
    } else {
        for (const key of names) {
            const before = old[key].state, state = sample[key].state;
            if (before !== state) entries.unshift({at: sample.checkedAt, state,
                text: services[key][0] + '　' + labels[before] + ' → ' + labels[state]});
        }
    }
    events.set(slug, entries.slice(0, 8));
    samples.set(slug, sample);
}
function statusText(element, site) {
    const job = site.job;
    const progress = job?.action === 'update' ? '업데이트 중' : job?.action === 'stop' ? '중지 중' : '시작 중';
    const state = job?.status === 'running' ? 'starting' : summarize(samples.get(site.slug));
    element.dataset.state = state;
    element.textContent = site.slug + ' · ' + (job?.status === 'running' ? progress : labels[state]);
}
function listSites() {
    $('count').textContent = sites.length;
    $('sites').replaceChildren(...sites.map(site => {
        const item = element('button');
        item.setAttribute('aria-pressed', String(active === site.slug));
        const text = element('span', site.name);
        const sub = element('small');
        statusText(sub, site);
        text.append(sub);
        item.dataset.slug = site.slug;
        item.append(icon(site.template), text, icon('right'));
        item.onclick = () => {
            active = site.slug;
            listSites();
            render();
            check(active);
        };
        return item;
    }));
}
function render() {
    const site = sites.find(entry => entry.slug === active);
    $('refresh').disabled = listBusy || fetching.has(active);
    if (!site) return;
    const sample = samples.get(active);
    const state = summarize(sample);
    $('stamp').textContent = sample ? '마지막 점검 ' + formatTime(sample.checkedAt) : '점검 중…';
    $('siteName').textContent = site.name;
    $('url').textContent = site.url;
    $('slug').textContent = site.slug;
    $('template').textContent = site.template === 'cinema' ? '좌석형' : '수량형';
    $('context').textContent = site.context === 'default' ? '이 PC · default' : site.context;
    $('binding').textContent = site.bind + ':' + site.port;
    $('version').textContent = site.version ? site.version.slice(0, 12) : '기록 전';
    $('visitorAddress').textContent = sample?.visitorAddress ?? '미확인';
    $('adminLink').href = site.url + '/admin';
    $('publicLink').href = site.url + '/';
    const job = site.job;
    const running = job?.status === 'running';
    const stopping = running && job.action === 'stop';
    const updating = running && job.action === 'update';
    badge($('total'), running ? 'starting' : state, true);
    if (stopping) $('total').textContent = '중지 중';
    if (updating) $('total').textContent = '업데이트 중';
    $('update').disabled = operating || running || state === 'checking';
    $('services').replaceChildren(...names.map(name => service(name, sample, site)));
    $('start').disabled = operating || running || state === 'checking' || state === 'healthy';
    $('stop').disabled = operating || running || ['checking','stopped','missing'].includes(state);
    $('operation').hidden = !running && job?.status !== 'error';
    $('operation').classList.toggle('info', running);
    $('operation').textContent = running ? (updating ? '최신 버전을 반영하고 있습니다.' :
        stopping ? '사이트를 중지하고 있습니다.' : '앱 서버와 전용 저장소를 준비하고 있습니다.')
        : job?.message ?? '';
    $('jobMessage').textContent = job?.status === 'done' ? formatTime(job.at) + '　' + job.message : '이 사이트의 앱 서버, DB, Redis를 함께 제어합니다.';
    $('events').replaceChildren(...(events.get(active) ?? []).map(entry => {
        const item = element('li');
        item.dataset.state = entry.state;
        item.append(element('span', entry.text), element('time', formatTime(entry.at)));
        return item;
    }));
}

async function check(slug) {
    if (!slug || fetching.has(slug)) return;
    fetching.add(slug);
    if (slug === active) render();
    try {
        const sample = await api('health/' + encodeURIComponent(slug));
        if (token) record(slug, sample);
    } catch (failure) {
        samples.delete(slug);
        if (slug === active) displayError(failure);
    } finally {
        fetching.delete(slug);
        const site = sites.find(item => item.slug === slug);
        const sub = $('sites').querySelector('[data-slug="' + CSS.escape(slug) + '"] small');
        if (token && site && sub) statusText(sub, site);
        if (token && slug === active) render();
    }
}
function schedule() {
    clearTimeout(timer);
    const busy = sites.some(site => site.job?.status === 'running') || $('empty').dataset.busy === 'true';
    if (token && (busy || $('auto').checked)) timer = setTimeout(refresh, busy ? 1800 : 10000);
}
async function refresh() {
    if (listBusy || !token) return;
    listBusy = true;
    $('refresh').disabled = true;
    try {
        const result = await api('sites');
        if (!token) return;
        displayError(null);
        sites = result.sites;
        if (!sites.some(site => site.slug === active)) active = sites[0]?.slug;
        listSites();
        $('locked').hidden = $('loading').hidden = true;
        $('console').hidden = false;
        $('dashboard').hidden = !active;
        $('empty').hidden = Boolean(active);
        const demo = result.demo;
        $('empty').dataset.busy = String(demo?.status === 'running');
        $('emptyHeading').textContent = !demo ? '등록된 사이트가 없습니다' : demo.status === 'running'
            ? '기본 영화관 준비 중' : '기본 영화관을 시작할 수 없습니다';
        $('emptyMessage').textContent = demo?.message ?? '사이트가 등록되면 서버와 데이터베이스 상태가 표시됩니다.';
        $('retry').hidden = demo?.status !== 'error';
        if (active) {
            // Check the selected site first. A slow remote site must not delay it.
            const selected = check(active);
            for (const site of sites) if (site.slug !== active) check(site.slug);
            await selected;
        }
    } catch (failure) {
        if ($('console').hidden) lock(failure.message);
        else {
            samples.clear();
            displayError(failure);
        }
    } finally {
        listBusy = false;
        if (token) { render(); schedule(); }
    }
}

async function operate(payload) {
    if (operating) return;
    operating = true;
    const creating = payload.action === 'create';
    const form = $('create');
    const target = creating ? 'creationError' : 'error';
    displayError(null, target);
    form.querySelector('button[type=submit]').disabled = true;
    render();
    try {
        const result = await api('action', payload);
        if (creating) $('newSite').close();
        active = result.slug;
        samples.delete(active);
        clearTimeout(timer);
        if (listBusy) {
            while (listBusy && token) await new Promise(resolve => setTimeout(resolve, 120));
        }
        await refresh();
    } catch (failure) {
        displayError(failure, target);
    } finally {
        operating = false;
        form.querySelector('button[type=submit]').disabled = false;
        if (token) render();
    }
}

function updatePasswordHint() {
    const { context, bind, url, password } = $('create').elements;
    let local = (!context.value || context.value === 'default') && (!bind.value || bind.value === '127.0.0.1');
    if (local && url.value) {
        try {
            local = ['127.0.0.1', 'localhost', '[::1]'].includes(new URL(url.value).hostname);
        } catch {
            local = false;
        }
    }
    if (password.required === local || !$('passwordHint').textContent) {
        $('passwordLabel').textContent = '운영자 초기 비밀번호' + (local ? ' (선택)' : ' (필수)');
        $('passwordHint').textContent = local
            ? '비워 두면 이 PC에서 사용할 기본 계정(admin / admin)이 만들어집니다.'
            : '운영자 아이디는 admin입니다. 외부 접속 시 비밀번호를 지정하세요.';
        password.placeholder = local ? '직접 설정하려면 8자 이상 입력' : '8자 이상 입력';
        password.required = !local;
    }
    const value = password.value;
    const short = value && [...value].length < 8 && !(local && value === 'admin');
    password.setCustomValidity(short ? '비밀번호를 8자 이상 입력하세요.' : '');
}
$('create').oninput = updatePasswordHint;
$('add').onclick = () => {
    updatePasswordHint();
    displayError(null, 'creationError');
    $('newSite').showModal();
};
$('newSite').onclose = () => {
    $('create').reset();
    $('create').querySelector('details').open = false;
};
$('create').onsubmit = event => {
    event.preventDefault();
    operate({action: 'create', ...Object.fromEntries(new FormData(event.currentTarget))});
};
for (const button of document.querySelectorAll('[data-close]')) button.onclick = () => button.closest('dialog').close();
$('start').onclick = () => operate({action: 'start', slug: active});
$('update').onclick = () => {
    $('updateName').textContent = $('siteName').textContent;
    $('confirmUpdate').dataset.slug = active;
    $('updateDialog').showModal();
};
$('confirmUpdate').onclick = event => {
    $('updateDialog').close();
    operate({action: 'update', slug: event.currentTarget.dataset.slug});
};
$('retry').onclick = () => operate({action: 'demo'});
$('stop').onclick = () => {
    $('stopName').textContent = $('siteName').textContent;
    $('confirmStop').dataset.slug = active;
    $('confirm').showModal();
};
$('confirmStop').onclick = event => {
    $('confirm').close();
    operate({action:'stop', slug:event.currentTarget.dataset.slug});
};
$('refresh').onclick = refresh;
$('auto').onchange = schedule;
$('logout').onclick = async () => {
    try { await api('logout', {}); } finally { lock(); }
};
async function init() {
    try {
        if (grant) {
            token = (await api('session', {}, grant)).token;
            sessionStorage.setItem('consoleSession', token);
        }
        if (token) await refresh();
        else lock();
    } catch (failure) { lock(failure.message); }
}
init();
