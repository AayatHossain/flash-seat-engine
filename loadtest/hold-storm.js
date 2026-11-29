// Throughput of the hot path: buyers arrive at a fixed rate, each joins the queue and holds one random seat.
// The event has far more seats than the test can take, so this measures holding, not selling out.
import { Counter } from 'k6/metrics';
import { joinQueue, perStepMetrics, placeHold, randomSeat, summarize } from './lib.js';

const EVENT_ID = __ENV.EVENT_ID;
const SEATS = Number(__ENV.SEATS);
const RATE = Number(__ENV.RATE || 200);
const DURATION = __ENV.DURATION || '60s';

const holdsWon = new Counter('holds_won');
const holdsLost = new Counter('holds_lost');

export const options = {
    summaryTrendStats: ['med', 'p(95)', 'p(99)', 'max'],
    scenarios: {
        buyers: {
            executor: 'constant-arrival-rate',
            rate: RATE,
            timeUnit: '1s',
            duration: DURATION,
            preAllocatedVUs: Math.max(50, RATE),
            maxVUs: RATE * 4,
        },
    },
    // The SLO: 99% of holds answered within 200 ms, and almost no server errors.
    thresholds: {
        ...perStepMetrics(['queue join']),
        'http_req_duration{name:hold}': ['p(99)<200'],
        'http_reqs{name:hold}': ['count>=0'],
        'http_req_failed': ['rate<0.01'],
    },
};

export default function () {
    const userId = `storm-${__VU}-${__ITER}`;
    const token = joinQueue(EVENT_ID, userId);
    if (!token) {
        return;
    }
    const res = placeHold(EVENT_ID, token, [randomSeat(SEATS)]);
    if (res.status === 201) {
        holdsWon.add(1);
    } else if (res.status === 409) {
        holdsLost.add(1);
    }
}

export function handleSummary(data) {
    return summarize(data, `/results/${__ENV.RESULT_NAME || 'hold-storm'}.json`);
}
