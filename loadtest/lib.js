// Calls shared by the load-test scripts. Every request is tagged with a name, so results are reported per step.
import http from 'k6/http';
import crypto from 'k6/crypto';
import { Counter } from 'k6/metrics';
import { sleep } from 'k6';

export const BASE_URL = __ENV.BASE_URL || 'http://nginx';
// Same development secret as the order service, so the fake payment provider's webhooks are accepted.
const WEBHOOK_SECRET = __ENV.WEBHOOK_SECRET || 'whsec_local_development_only';
const JSON_HEADERS = { 'Content-Type': 'application/json' };

// A seat that is already taken (409) is a correct, expected answer in a flash sale, not an error.
// So is 503 from a replica at capacity: it is load shedding working, and is counted separately.
http.setResponseCallback(http.expectedStatuses(200, 201, 204, 409, 503));
const requestsShed = new Counter('requests_shed');

function counted(res) {
    if (res.status === 503) {
        requestsShed.add(1);
    }
    return res;
}

export function joinQueue(eventId, userId) {
    const res = counted(http.post(`${BASE_URL}/events/${eventId}/queue`, null, {
        headers: { 'User-Id': userId },
        tags: { name: 'queue join' },
    }));
    if (res.status !== 200) {
        return null;
    }
    const status = res.json();
    return status.admitted ? status.admissionToken : null;
}

export function viewEventPage(eventId) {
    return counted(http.get(`${BASE_URL}/events/${eventId}`, { tags: { name: 'event page' } }));
}

export function placeHold(eventId, token, seatIds) {
    return counted(http.post(`${BASE_URL}/events/${eventId}/holds`, JSON.stringify({ seatIds }), {
        headers: { ...JSON_HEADERS, 'Admission-Token': token },
        tags: { name: 'hold' },
    }));
}

export function releaseHold(eventId, token, holdId) {
    return http.del(`${BASE_URL}/events/${eventId}/holds/${holdId}`, null, {
        headers: { 'Admission-Token': token },
        tags: { name: 'release' },
    });
}

/** Order, payment and the provider's "payment succeeded" webhook. Returns true when every step was accepted. */
export function checkout(eventId, holdId, token, userId) {
    const order = http.post(`${BASE_URL}/orders`, JSON.stringify({ eventId, holdId }), {
        headers: { ...JSON_HEADERS, 'Admission-Token': token, 'Idempotency-Key': `${userId}-checkout` },
        tags: { name: 'order' },
    });
    if (order.status !== 201) {
        return false;
    }
    const orderId = order.json().orderId;

    const payment = http.post(`${BASE_URL}/orders/${orderId}/pay`, null, {
        headers: { 'Admission-Token': token },
        tags: { name: 'pay' },
    });
    if (payment.status !== 200) {
        return false;
    }
    const paymentIntentId = payment.json().paymentIntentId;

    // The buyer pays at the provider, which then tells us through a webhook (and answers the reconciler).
    const paid = http.post(`${BASE_URL}/payments/fake-provider/${paymentIntentId}/pay`, null, {
        tags: { name: 'provider pay' },
    });
    if (paid.status !== 200) {
        return false;
    }

    const body = JSON.stringify({
        id: `evt_${userId}`,
        type: 'payment_intent.succeeded',
        data: { object: { id: paymentIntentId } },
    });
    const delivered = deliverWebhook(body);
    if (__ENV.DUPLICATE_WEBHOOKS === 'true') {
        // Providers deliver at least once; the same event arriving twice must change nothing.
        deliverWebhook(body);
    }
    return delivered;
}

/** Like a payment provider: a webhook that is not answered with 200 is sent again, a few times. */
function deliverWebhook(body) {
    for (let attempt = 1; attempt <= 3; attempt++) {
        const timestamp = Math.floor(Date.now() / 1000);
        const signature = crypto.hmac('sha256', WEBHOOK_SECRET, `${timestamp}.${body}`, 'hex');
        const webhook = http.post(`${BASE_URL}/payments/webhook`, body, {
            headers: { ...JSON_HEADERS, 'Stripe-Signature': `t=${timestamp},v1=${signature}` },
            tags: { name: 'webhook' },
        });
        if (webhook.status === 200) {
            return true;
        }
        sleep(attempt);
    }
    return false;
}

export function seatId(number) {
    return `S-${String(number).padStart(6, '0')}`;
}

export function randomSeat(seatCount) {
    return seatId(1 + Math.floor(Math.random() * seatCount));
}

/**
 * k6 only keeps per-step numbers for metrics that a threshold mentions, so each step gets a threshold
 * that always passes. Merge the result into the script's own thresholds.
 */
export function perStepMetrics(steps) {
    const thresholds = {};
    for (const step of steps) {
        thresholds[`http_req_duration{name:${step}}`] = ['p(99)>=0'];
        thresholds[`http_reqs{name:${step}}`] = ['count>=0'];
        thresholds[`http_req_failed{name:${step}}`] = ['rate>=0'];
    }
    return thresholds;
}

/** A short, readable summary per request name, plus the full k6 data as JSON for the results folder. */
export function summarize(data, resultFile) {
    const lines = [];
    for (const [name, metric] of Object.entries(data.metrics)) {
        const match = name.match(/^http_req_duration\{name:(.+)\}$/);
        if (!match || !metric.values || metric.values.med === undefined) {
            continue;
        }
        const v = metric.values;
        const count = data.metrics[`http_reqs{name:${match[1]}}`].values.count;
        const failures = data.metrics[`http_req_failed{name:${match[1]}}`];
        const errors = failures ? `  errors=${failures.values.passes}` : '';
        lines.push(`${match[1].padEnd(12)} count=${count}  p50=${v.med.toFixed(1)}ms  p95=${v['p(95)'].toFixed(1)}ms  p99=${v['p(99)'].toFixed(1)}ms${errors}`);
    }
    const failed = data.metrics.http_req_failed ? data.metrics.http_req_failed.values.rate : 0;
    const reqs = data.metrics.http_reqs.values;
    lines.push(`requests     total=${reqs.count}  rate=${reqs.rate.toFixed(1)}/s  unexpected errors=${(failed * 100).toFixed(2)}%`);
    for (const name of ['holds_won', 'holds_lost', 'requests_shed', 'checkouts_completed', 'buyers_without_seat']) {
        if (data.metrics[name]) {
            lines.push(`${name.padEnd(20)} ${data.metrics[name].values.count}`);
        }
    }
    return { stdout: lines.join('\n') + '\n', [resultFile]: JSON.stringify(data, null, 2) };
}
