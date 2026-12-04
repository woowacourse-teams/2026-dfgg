// 사용자 PC 에서 기능이 실패했을 때, 원인을 알 수 있는 정보를 분석 이벤트에 담기 좋게 다듬는다.
// 이벤트 값은 짧은 문자열이어야 하고, 사용자 이름이 든 경로는 보내지 않는다.

const MAX_LEN = 300;

// C:\Users\홍길동\AppData\... → C:\Users\<user>\AppData\...
export function redactPaths(text: string) {
  return text.replace(/([A-Za-z]:[\\/]Users[\\/])[^\\/\s'"]+/gi, '$1<user>');
}

function clip(text: string, max: number) {
  const oneLine = redactPaths(text).replace(/\s+/g, ' ').trim();
  return oneLine.length > max ? `${oneLine.slice(0, max - 1)}…` : oneLine;
}

// 에러 메시지 한 줄 (경로 가림, 길이 제한)
export function toMessage(error: unknown, max = MAX_LEN) {
  const text = error instanceof Error ? error.message : String(error);
  return clip(text, max);
}

// Node 에러 코드 (EPERM, EBUSY, ECONNREFUSED 등). 없으면 undefined
export function errorCode(error: unknown): string | undefined {
  if (!(error instanceof Error)) return undefined;
  const code = (error as NodeJS.ErrnoException).code;
  return code === undefined ? undefined : String(code);
}

const ERROR_LINE = /error|fail|invalid|cannot|could not|unable|not supported|no such|denied/i;
const PROGRESS_LINE = /^frame=\s*\d+/;

// ffmpeg 로그 끝부분에서 원인이 적힌 줄만 골라 한 줄로 만든다.
// 에러로 보이는 줄이 없으면 진행 줄을 뺀 마지막 줄들을 쓴다.
export function ffmpegErrorTail(log: string, maxLines = 3, max = MAX_LEN) {
  const lines = log
    .split(/\r\n|\r|\n/)
    .map((line) => line.replace(/ @ 0x[0-9a-f]+/gi, '').trim()) // [h264_nvenc @ 0x1a2b] → [h264_nvenc]
    .filter((line) => line && !PROGRESS_LINE.test(line));

  const errors = lines.filter((line) => ERROR_LINE.test(line));
  const picked = (errors.length > 0 ? errors : lines).slice(-maxLines);
  return picked.length > 0 ? clip(picked.join(' | '), max) : undefined;
}

// execFile 로 돌린 ffmpeg 가 실패했을 때 원인 정리.
// error.message 에는 명령 전체(사용자 경로 포함)가 들어 있어서 stderr 를 우선 쓴다.
export function describeExecError(error: unknown) {
  const e = error as NodeJS.ErrnoException & {
    stderr?: string | Buffer;
    killed?: boolean;
    signal?: string | null;
  };
  const stderr = e?.stderr ? String(e.stderr) : '';
  return {
    code: e?.code === undefined || e?.code === null ? undefined : String(e.code),
    timeout: e?.killed === true, // timeout 옵션으로 강제 종료됐는지
    signal: e?.signal ?? undefined,
    error: ffmpegErrorTail(stderr) ?? toMessage(error),
  };
}

// 프로세스 stderr 의 마지막 부분만 메모리에 들고 있는다 (파일은 게임 후 지워진다).
export class TailBuffer {
  private text = '';
  constructor(private readonly max = 8000) {}

  push(chunk: Buffer | string) {
    this.text = (this.text + chunk.toString()).slice(-this.max);
  }

  toString() {
    return this.text;
  }
}

// 폴링·재시도에서 같은 실패가 반복돼도 실행당 한 번만 보내기 위한 체크
export function createOnce() {
  const seen = new Set<string>();
  return (key: string) => {
    if (seen.has(key)) return false;
    seen.add(key);
    return true;
  };
}
