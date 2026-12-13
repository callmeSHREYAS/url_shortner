import { runUrlWorkflow, setupLoadTest, thresholds } from './url-workflow.js';

export const options = {
  stages: [
    { duration: '30s', target: 10 },
    { duration: '10s', target: 100 },
    { duration: '1m', target: 100 },
    { duration: '10s', target: 10 },
    { duration: '30s', target: 10 },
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
