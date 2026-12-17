// A whole flash sale: far more buyers than seats rush in at once while a crowd keeps refreshing the
// event page. Each buyer tries a few seats; winners mostly pay, the rest give their seat back.
// Afterwards check-consistency.sh proves no seat was sold twice and every sale got its ticket.
import { Counter } from 'k6/metrics';
import { checkout, joinQueue, perStepMetrics, placeHold, randomSeat, releaseHold, summarize, viewEventPage } from './lib.js';

const EVENT_ID = __ENV.EVENT_ID;
const SEATS = Number(__ENV.SEATS);
const BUYERS = Number(__ENV.BUYERS || 10 * SEATS);
const PAY_SHARE = Number(__ENV.PAY_SHARE || 0.8);
const ATTEMPTS_PER_BUYER = 3;

const holdsWon = new Counter('holds_won');
const holdsLost = new Counter('holds_lost');
const checkoutsCompleted = new Counter('checkouts_completed');
const buyersWithoutSeat = new Counter('buyers_without_seat');

export const options = {
    summaryTrendStats: ['med', 'p(95)', 'p(99)', 'max'],
    scenarios: {
        buyers: {
            executor: 'shared-iterations',
            iterations: BUYERS,
            vus: Number(__ENV.VUS || 200),
            maxDuration: '10m',
            exec: 'buyer',
        },
        crowd: {
            executor: 'constant-arrival-rate',
            rate: Number(__ENV.BROWSE_RATE || 300),
            timeUnit: '1s',
            duration: __ENV.BROWSE_DURATION || '60s',
            preAllocatedVUs: 50,
            maxVUs: 400,
            exec: 'browser',
        },
    },
    thresholds: {
        ...perStepMetrics(['queue join', 'event page', 'hold', 'release', 'order', 'pay', 'provider pay', 'webhook']),
        'http_req_failed': ['rate<0.01'],
    },
};

export function buyer() {
    const userId = `buyer-${EVENT_ID.slice(0, 8)}-${__VU}-${__ITER}`;
    const token = joinQueue(EVENT_ID, userId);
    if (!token) {
        buyersWithoutSeat.add(1);
        return;
    }
    for (let attempt = 0; attempt < ATTEMPTS_PER_BUYER; attempt++) {
        const res = placeHold(EVENT_ID, token, [randomSeat(SEATS)]);
        if (res.status === 409) {
            holdsLost.add(1);
            continue;
        }
        if (res.status !== 201) {
            break;
        }
        holdsWon.add(1);
        const holdId = res.json().holdId;
        if (Math.random() < PAY_SHARE) {
            if (checkout(EVENT_ID, holdId, token, userId)) {
                checkoutsCompleted.add(1);
            }
        } else {
            releaseHold(EVENT_ID, token, holdId);
        }
        return;
    }
    buyersWithoutSeat.add(1);
}

export function browser() {
    viewEventPage(EVENT_ID);
}

export function handleSummary(data) {
    return summarize(data, `/results/${__ENV.RESULT_NAME || 'flash-sale'}.json`);
}
