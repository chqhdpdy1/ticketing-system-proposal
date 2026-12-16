// HTTP demos on the local network may lack crypto.randomUUID.
export function requestKey() {
    return crypto.randomUUID?.() ??
        Array.from(crypto.getRandomValues(new Uint8Array(16)), n => n.toString(16).padStart(2, '0')).join('');
}

export async function request(path, { method = 'GET', body, csrf, key, lease, form, version } = {}) {
    const headers = new Headers();
    if (csrf) headers.set(csrf.csrfHeader, csrf.csrfToken);
    if (key) headers.set('Idempotency-Key', key);
    if (lease) headers.set('X-Queue-Token', lease);
    if (version !== undefined) headers.set('If-Match', '"' + version + '"');
    if (body !== undefined) headers.set('Content-Type', 'application/json');
    const response = await fetch(path, {
        method, headers,
        body: form ?? (body === undefined ? undefined : JSON.stringify(body))
    });
    const data = response.status === 204 ? null : await response.json();
    if (!response.ok) throw Object.assign(new Error(data.message ?? '요청 실패'), { code: data.code, status: response.status });
    return data;
}

export function siteSales(slug) {
    const base = slug ? '/api/sites/' + encodeURIComponent(slug) : '/api';
    return {
        me: () => request('/api/me'),
        holds: () => request(base + '/holds'),
        account: () => request(base + '/me'),
        login: (username, password, csrf) =>
            request('/login', { method: 'POST', form: new URLSearchParams({ username, password }), csrf }),
        logout: csrf => request('/logout', { method: 'POST', csrf }),
        register: async (username, password, csrf) =>
            request(base + '/accounts', { method: 'POST', csrf, body: { username, password } }),
        items: event => request(base + '/events/' + event + '/items'),
        queue: (event, csrf) => request(base + '/events/' + event + '/queue', { method: 'POST', csrf }),
        queueStatus: event => request(base + '/events/' + event + '/queue/me'),
        hold: (event, item, quantity, csrf, lease, key) =>
            request(base + '/events/' + event + '/holds', { method: 'POST', body: { saleItemId: item, quantity }, csrf, lease, key }),
        release: (hold, csrf) => request(base + '/holds/' + hold, { method: 'DELETE', csrf }),
        order: (holdId, csrf, key) => request(base + '/orders', { method: 'POST', body: { holdId }, csrf, key }),
        pay: (order, paymentMethod, csrf, key) =>
            request(base + '/orders/' + order + '/pay', { method: 'POST', body: { mockResult: 'APPROVED', paymentMethod }, csrf, key }),
        fulfillment: order => request(base + '/orders/' + order + '/fulfillment')
    };
}

export const sales = siteSales();
