import { app } from 'electron';
import { getTestEnv } from '../testEnv';

// 백엔드 ALB 도메인. ALB가 prod 서버 두 대로 나눠 보낸다.
const BE_PROD = 'https://api.dfgg.pro';
// const BE_DEV = 'http://3.36.100.9:8080';

export function getApiBaseUrl() {
  if (app.isPackaged) return BE_PROD;
  return getTestEnv()?.apiUrl ?? process.env.API_TARGET ?? BE_PROD;
}
