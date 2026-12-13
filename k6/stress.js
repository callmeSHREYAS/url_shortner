import { runUrlWorkflow, setupLoadTest, thresholds } from './url-workflow.js';

const stageDuration = __ENV.K6_STAGE_DURATION || '2m';

export const options = {
  stages: [
    { duration: stageDuration, target: 20 },
    { duration: stageDuration, target: 50 },
    { duration: stageDuration, target: 100 },
    { duration: stageDuration, target: 200 },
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
