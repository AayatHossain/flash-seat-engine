// The flash-sale spike for the autoscaling experiment: buyers arrive within seconds of the sale opening,
// keep coming for two minutes, then stop. Each joins the queue and holds a seat; some of them pay.
// A smaller crowd keeps reloading the event page. Every run of the experiment uses exactly this shape.
import { sleep } from 'k6';
import { checkout, joinQueue, perStepMetrics, placeHold, randomSeat, summarize, viewEventPage } from './lib.js';

const EVENT_ID = __ENV.EVENT_ID;
const SEATS = Number(__ENV.SEATS);
const PEAK = Number(__ENV.PEAK || 300);
const BROWSE_PEAK = Number(__ENV.BROWSE_PEAK || 10);
const PAY_SHARE = Number(__ENV.PAY_SHARE || 0.2);
const HOLD_FOR = __ENV.HOLD_FOR || '120s';
// Unix time the sale opens; k6 may be started early and waits for it (run-aci.sh needs a minute to start).
const START_AT = Number(__ENV.START_AT || 0);

function spike(peak) {
    return [
        { target: peak, duration: '10s' },
        { target: peak, duration: HOLD_FOR },
        { target: 0, duration: '10s' },
    ];
}

export const options = {
    setupTimeout: '300s',
    summaryTrendStats: ['med', 'p(95)', 'p(99)', 'max'],
    scenarios: {
        buyers: {
            executor: 'ramping-arrival-rate',
            startRate: 0,
            timeUnit: '1s',
            stages: spike(PEAK),
            preAllocatedVUs: PEAK,
            maxVUs: PEAK * 3,
            exec: 'buyer',
        },
        crowd: {
            executor: 'ramping-arrival-rate',
            startRate: 0,
            timeUnit: '1s',
            stages: spike(BROWSE_PEAK),
            preAllocatedVUs: 20,
            maxVUs: 100,
            exec: 'browser',
        },
    },
    thresholds: {
        ...perStepMetrics(['queue join', 'event page', 'hold', 'order', 'pay', 'provider pay', 'webhook']),
        'http_req_failed': ['rate<0.01'],
    },
};

export function setup() {
    const wait = START_AT - Date.now() / 1000;
    if (wait > 0) {
        sleep(wait);
    }
}

export function buyer() {
    const userId = `spike-${EVENT_ID.slice(0, 8)}-${__VU}-${__ITER}`;
    const token = joinQueue(EVENT_ID, userId);
    if (!token) {
        return;
    }
    const res = placeHold(EVENT_ID, token, [randomSeat(SEATS)]);
    if (res.status === 201 && Math.random() < PAY_SHARE) {
        checkout(EVENT_ID, res.json().holdId, token, userId);
    }
}

export function browser() {
    viewEventPage(EVENT_ID);
}

export function handleSummary(data) {
    return summarize(data, `/results/${__ENV.RESULT_NAME || 'spike'}.json`);
}
