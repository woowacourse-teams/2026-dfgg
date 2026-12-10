import { getLockfileContent } from './lockfile';
import { connectLcuSocket } from './socket';
import { getLcuState, setLcuPhase, setLcuStatus } from './state';
import { fetchGameflowPhase } from './service';
import { LCU_URI } from './events';
import type WebSocket from 'ws';
import { reportError } from '../sentry';
import { broadcastToAllWindows } from '../ipc/broadcast';
import { handleChampSelectSession } from '../champSelect/champSelect';
import { trackEvent } from '../analytics/umami';
import { createOnce, errorCode, toMessage } from '../analytics/diagnostics';

const WAIT_FOR_CLIENT_MS = 3000; // 롤이 꺼져 있을 때
const MIN_RETRY_MS = 1000; // 연결 실패 백오프 시작
const MAX_RETRY_MS = 10000; // 백오프 상한

let timer: NodeJS.Timeout | null = null;
let retryDelay = MIN_RETRY_MS;
let port: string | null = null;
let activeSocket: WebSocket | null = null;
let stopped: boolean = false;
let failStreak = 0; // 연속으로 연결에 실패한 횟수 (연결되면 0)

// 롤 클라이언트가 막 켜지는 중이면 몇 번 실패하다 붙는 게 정상이라, 이 횟수부터 실패로 본다.
const REPORT_AFTER_FAILS = 3;
// 끊긴 뒤 이 시간 뒤에도 같은 포트의 lockfile 이 있으면 클라이언트는 켜져 있는데 연결만 끊긴 것
const CLIENT_ALIVE_CHECK_MS = 3000;
const firstTime = createOnce();

type FailureInfo = {
  stage: 'handshake' | 'connected'; // 연결 전 실패인지, 연결됐다가 끊겼는지
  error: unknown;
  closeCode?: number;
  connectedSec?: number;
};

function reportConnectionFailure({ stage, error, closeCode, connectedSec }: FailureInfo) {
  const code = errorCode(error) ?? (closeCode === undefined ? undefined : `close-${closeCode}`);
  if (!firstTime(`${stage}:${code}`)) return;

  trackEvent('desktop-error', {
    type: 'lcu-connection',
    stage,
    code, // ECONNREFUSED, ECONNRESET, close-1006 등
    message: error === undefined ? undefined : toMessage(error), // 예) Unexpected server response: 403
    closeCode,
    connectedSec,
    failStreak,
  });
}

// 끊긴 소켓 하나에 대해 실패로 기록할지 판단한다.
function handleSocketFailure(failedPort: string, info: FailureInfo) {
  if (info.stage === 'handshake') {
    if (failStreak >= REPORT_AFTER_FAILS) reportConnectionFailure(info);
    return;
  }
  // 롤을 끄면 소켓도 끊기므로, 잠시 뒤에도 같은 클라이언트가 떠 있을 때만 실패로 본다.
  setTimeout(() => {
    if (stopped) return; // 앱 종료 중
    if (getLockfileContent()?.port === failedPort) reportConnectionFailure(info);
  }, CLIENT_ALIVE_CHECK_MS);
}

function scheduleRetry(interval: number) {
  if (stopped) return;
  if (timer !== null) return;

  console.log(`${interval}ms 뒤 재시도`);

  timer = setTimeout(() => {
    timer = null;
    connect();
  }, interval);
}

async function syncInitialPhase(ws: WebSocket, attemptsLeft = 3) {
  ws.on('open', async () => {
    if (ws !== activeSocket) return;

    retryDelay = MIN_RETRY_MS;
    failStreak = 0;
    setLcuStatus('connected');

    try {
      const phase = await fetchGameflowPhase();
      if (ws !== activeSocket) return;

      const state = getLcuState();
      if (phase && state.status === 'connected' && state.phase === null) setLcuPhase(phase);
    } catch (error) {
      if (attemptsLeft <= 1) {
        reportError('lcu-initial-phase', error);
        return console.debug('초기 phase 조회 포기', error);
      }
      setTimeout(() => syncInitialPhase(ws, attemptsLeft - 1), 1000);
    }
  });
}

function connect() {
  if (stopped) return;
  const lockfile = getLockfileContent();

  if (!lockfile) {
    setLcuStatus('disconnected');
    port = null;
    return scheduleRetry(WAIT_FOR_CLIENT_MS);
  }

  if (port !== lockfile.port) {
    retryDelay = MIN_RETRY_MS;
    port = lockfile.port;
  }

  setLcuStatus('connecting');

  const ws = connectLcuSocket(lockfile, (payload) => {
    if (ws !== activeSocket) return;
    if (payload.uri === LCU_URI.gameflowPhase) {
      setLcuPhase(payload.data);
    }
    // 클라이언트에서 프로필 아이콘이나 배경을 바꾸면 화면에도 바로 알린다. 다시 요청하지 않고 온 값을 그대로 넘긴다.
    if (payload.uri === LCU_URI.currentSummoner && payload.data) {
      broadcastToAllWindows('lcu:summoner', payload.data);
    }
    if (payload.uri === LCU_URI.summonerProfile && payload.data) {
      broadcastToAllWindows('lcu:profile-background', payload.data.backgroundSkinId ?? null);
    }
    if (payload.uri === LCU_URI.champSelectSession) {
      handleChampSelectSession(payload.data);
    }
  });
  activeSocket = ws;

  const socketPort = lockfile.port;
  let openedAt: number | null = null;
  let lastError: unknown;
  let closeCode: number | undefined;
  ws.once('open', () => (openedAt = Date.now()));

  let cleanedUp = false;
  const cleanup = () => {
    if (cleanedUp) return;
    cleanedUp = true;

    ws.removeAllListeners();
    ws.close();

    if (ws !== activeSocket) return;
    activeSocket = null;

    if (openedAt === null) failStreak++;
    handleSocketFailure(socketPort, {
      stage: openedAt === null ? 'handshake' : 'connected',
      error: lastError,
      closeCode,
      connectedSec: openedAt === null ? undefined : Math.round((Date.now() - openedAt) / 1000),
    });

    setLcuStatus('disconnected');
    scheduleRetry(retryDelay);
    retryDelay = Math.min(retryDelay * 2, MAX_RETRY_MS);
  };

  syncInitialPhase(ws);

  ws.on('error', (error) => {
    lastError = error;
    cleanup();
  });
  ws.on('close', (code) => {
    closeCode = code;
    cleanup();
  });
}

// lcu 연결 시작 함수
export function startLcuConnection() {
  connect();
}

export function stopLcuConnection() {
  stopped = true;

  if (timer !== null) {
    clearTimeout(timer);
    timer = null;
  }

  if (activeSocket === null) return;

  activeSocket.removeAllListeners();
  // 연결 중 닫으면 ws가 error를 내는데, 예외 무시하기
  activeSocket.on('error', () => {});
  activeSocket.close();
  activeSocket = null;
}
