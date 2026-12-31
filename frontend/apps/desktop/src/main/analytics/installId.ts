import { randomUUID } from 'node:crypto';
import { readStore, updateStore } from './store';

// 소환사를 알기 전(앱 실행 직후)에도 같은 기기로 묶이게 설치 단위 id 를 둔다.
export function installId() {
  const saved = readStore().installId;
  if (saved) return saved;
  const id = randomUUID();
  updateStore({ installId: id });
  return id;
}
