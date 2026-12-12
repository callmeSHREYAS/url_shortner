import { runUrlWorkflow, thresholds } from './url-workflow.js';

const peakVus = Number(__ENV.K6_VUS || 10);
const duration = __ENV.K6_DURATION || '30s';

export const options = {
  stages: [
    { duration: '10s', target: peakVus },
    { duration, target: peakVus },
    { duration: '10s', target: 0 },
  ],
  thresholds,
};

export default function () {
  runUrlWorkflow();
}
