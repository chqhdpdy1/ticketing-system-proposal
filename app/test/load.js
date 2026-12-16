import http from 'k6/http';
import { check, sleep } from 'k6';
import { Counter, Trend } from 'k6/metrics';
import exec from 'k6/execution';

const base = __ENV.BASE_URL || 'http://127.0.0.1:8080';
const primary = {
    base,
    slug: __ENV.SITE_SLUG || 'cinema',
    event: __ENV.EVENT_ID || '10000000-0000-0000-0000-000000000001',
    item: __ENV.ITEM_ID || '20000000-0000-0000-0000-000000000001',
    quantity: Number(__ENV.QUANTITY || 1)
};
const secondary = __ENV.PROBE_SLUG ? {
    base: __ENV.PROBE_BASE_URL, slug: __ENV.PROBE_SLUG, event: __ENV.PROBE_EVENT_ID,
    item: __ENV.PROBE_ITEM_ID, quantity: Number(__ENV.PROBE_QUANTITY || 1)
} : null;
if (secondary && (!secondary.base || !secondary.event || !secondary.item || secondary.base === primary.base))
    throw new Error('A probe requires its own PROBE_BASE_URL, PROBE_EVENT_ID, and PROBE_ITEM_ID.');
const vus = Number(__ENV.VUS || 20);
if (secondary && vus < 2) throw new Error('Set VUS to at least 2 to measure both independent sites.');
const queueP95 = Number(__ENV.QUEUE_P95_MS || 2000);
if (!(queueP95 > 0 && Number.isFinite(queueP95))) throw new Error('QUEUE_P95_MS must be positive.');
const flow = __ENV.FLOW || 'hold';
if (!['hold', 'checkout'].includes(flow)) throw new Error('FLOW must be hold or checkout.');
const checkoutP95 = Number(__ENV.CHECKOUT_P95_MS || 5000);
if (!(checkoutP95 > 0 && Number.isFinite(checkoutP95))) throw new Error('CHECKOUT_P95_MS must be positive.');
const latency = new Trend('hold_latency_ms', true);
const queueDelay = new Trend('queue_delay_ms', true);
const checkoutLatency = new Trend('order_to_fulfillment_ms', true);
const issued = new Counter('issued_orders');
const success = new Counter('hold_success');
const expected = new Counter('hold_business_rejection');
const errors = new Counter('unexpected_responses');

const thresholds = {
    hold_latency_ms: ['p(95)<500'],
    hold_success: ['count>0'],
    unexpected_responses: ['count==0']
};
for (const target of [primary, secondary]) {
    if (!target?.slug) continue;
    thresholds['hold_latency_ms{site:' + target.slug + '}'] = ['p(95)<500'];
    thresholds['queue_delay_ms{site:' + target.slug + '}'] = ['p(95)<' + queueP95];
    thresholds['hold_success{site:' + target.slug + '}'] = ['count>0'];
    thresholds['unexpected_responses{site:' + target.slug + '}'] = ['count==0'];
    if (flow === 'checkout') {
        thresholds['order_to_fulfillment_ms{site:' + target.slug + '}'] = ['p(95)<' + checkoutP95];
        thresholds['issued_orders{site:' + target.slug + '}'] = ['count>0'];
    }
}

export const options = {
    noCookiesReset: true,
    scenarios: {
        load: {
            executor: 'constant-vus',
            vus,
            duration: __ENV.DURATION || '180s',
            gracefulStop: '10s'
        }
    },
    thresholds
};

let csrf;
let lease;
let leaseExpires;
function login(target) {
    let me = http.get(target.base + '/api/me').json();
    const credentials = {
        username: 'buyer' + (__ENV.FIRST_BUYER ? Number(__ENV.FIRST_BUYER) + exec.vu.idInTest - 1 : exec.vu.idInTest),
        password: __ENV.DEMO_PASSWORD || 'ticketing-demo'
    };
    if (__ENV.REGISTER_BUYERS === 'true') {
        const registered = http.post(target.base + '/api/sites/' + target.slug + '/accounts', JSON.stringify(credentials), {
            headers: { 'Content-Type': 'application/json', [me.csrfHeader]: me.csrfToken }
        });
        if (![201, 409].includes(registered.status)) return false;
    }
    const response = http.post(target.base + '/login', credentials, { headers: { [me.csrfHeader]: me.csrfToken } });
    if (response.status !== 204) return false;
    me = http.get(target.base + '/api/me').json();
    csrf = { [me.csrfHeader]: me.csrfToken };
    return true;
}

function enter(path, tags) {
    const started = Date.now();
    let response = http.post(path + '/queue', null, { headers: csrf });
    while (Date.now() - started < Math.max(5000, queueP95 * 2) && response.status === 200) {
        const state = response.json();
        if (state.leaseToken) {
            lease = state.leaseToken;
            leaseExpires = Date.parse(state.expiresAt);
            if (measuring()) queueDelay.add(Date.now() - started, tags);
            return true;
        }
        sleep(0.2);
        response = http.get(path + '/queue/me');
    }
    return false;
}

function measuring() { return exec.instance.currentTestRunDuration >= Number(__ENV.WARMUP_MS || 60000); }

function checkout(prefix, holdId, tags, measure) {
    const started = Date.now();
    const jsonHeaders = { ...csrf, 'Content-Type': 'application/json', 'Idempotency-Key': 'load-' + holdId };
    const order = http.post(prefix + '/orders', JSON.stringify({ holdId }), { headers: jsonHeaders });
    if (order.status !== 201) return false;
    const orderUrl = prefix + '/orders/' + order.json('orderId');
    const payment = http.post(orderUrl + '/pay', JSON.stringify({ mockResult: 'APPROVED' }), { headers: jsonHeaders });
    if (payment.status !== 200 || payment.json('status') !== 'PAID') return false;
    while (Date.now() - started < Math.max(10000, checkoutP95 * 2)) {
        const result = http.get(orderUrl + '/fulfillment');
        if (result.status === 200 && result.json('code')) {
            if (measure) {
                checkoutLatency.add(Date.now() - started, tags);
                issued.add(1, tags);
            }
            return true;
        }
        if (result.status !== 202) return false;
        sleep(0.2);
    }
    return false;
}

export default function () {
    const target = secondary && exec.vu.idInTest === vus ? secondary : primary;
    const prefix = target.base + '/api/sites/' + target.slug;
    const path = prefix + '/events/' + target.event;
    const tags = { site: target.slug };
    if (!csrf && !login(target)) { if (measuring()) errors.add(1, tags); sleep(1); return; }
    if ((!lease || Date.now() + 500 >= leaseExpires) && !enter(path, tags)) {
        if (measuring()) errors.add(1, tags);
        sleep(1);
        return;
    }
    const hold = http.post(path + '/holds', JSON.stringify({ saleItemId: target.item, quantity: target.quantity }), {
        headers: {
            ...csrf, 'Content-Type': 'application/json', 'X-Queue-Token': lease,
            'Idempotency-Key': 'load-' + exec.vu.idInTest + '-' + exec.vu.iterationInInstance + '-' + Date.now()
        }
    });
    const measure = measuring();
    if (measure) latency.add(hold.timings.duration, tags);
    if (hold.status === 201) {
        const holdId = hold.json('holdId');
        const completed = flow === 'checkout' ? checkout(prefix, holdId, tags, measure)
            : http.del(prefix + '/holds/' + holdId, null, { headers: csrf }).status === 200;
        if (measure) {
            success.add(1, tags);
            errors.add(completed ? 0 : 1, tags);
            check(completed, { 'sale flow completed': ok => ok });
        }
    } else if (hold.status === 409 && ['OUT_OF_STOCK', 'INVALID_LEASE'].includes(hold.json('code'))) {
        if (hold.json('code') === 'INVALID_LEASE') lease = null;
        if (measure) { expected.add(1, tags); errors.add(0, tags); }
    } else if (measure) errors.add(1, tags);
    sleep(0.5);
}
