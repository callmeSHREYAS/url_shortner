import { runUrlWorkflow, setupLoadTest, thresholds } from './url-workflow.js';

export const options = {
  vus: 1,
  duration: '30s',
  thresholds,
};

export function setup() {
  return setupLoadTest();
}

export default function (session) {
  runUrlWorkflow(session);
}
