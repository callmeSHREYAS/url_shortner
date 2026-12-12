import { runUrlWorkflow, thresholds } from './url-workflow.js';

export const options = {
  vus: 1,
  duration: '30s',
  thresholds,
};

export default function () {
  runUrlWorkflow();
}
