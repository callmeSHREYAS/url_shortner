import { runUrlWorkflow, setupLoadTest, thresholds } from './url-workflow.js';

const peakVus = Number(__ENV.LOAD_TEST_VUS || 10);
const duration = __ENV.LOAD_TEST_DURATION || '30s';

export const options = {
  stages: [
    { duration: '10s', target: peakVus },
    { duration, target: peakVus },
    { duration: '10s', target: 0 },
  ],
  thresholds,
};

export function setup() {
  return setupLoadTest();
}

export default function (session) {
  runUrlWorkflow(session);
}
