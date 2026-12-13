import { runUrlWorkflow, setupLoadTest, thresholds } from './url-workflow.js';

const duration = __ENV.SOAK_DURATION || '1h';

export const options = {
  stages: [
    { duration: '1m', target: 10 },
    { duration: '1m', target: 20 },
    { duration, target: 20 },
    { duration: '1m', target: 0 },
  ],
  thresholds,
};

export function setup() {
  return setupLoadTest();
}

export default function (session) {
  runUrlWorkflow(session);
}
