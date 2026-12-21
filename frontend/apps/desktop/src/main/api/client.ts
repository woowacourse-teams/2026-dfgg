import { app } from 'electron';
import { getApiBaseUrl } from './config';
import { installId } from '../analytics/installId';
import { mainLocale } from '../locale';
import { reportError } from '../sentry';

const API_TIMEOUT_MS = 5000;

/** 응답은 받았지만 실패한 요청. 상태 코드로 원인(요청 형식 / 서버)을 나눈다. */
export class ApiError extends Error {
  constructor(
    readonly status: number,
    message: string,
  ) {
    super(message);
    this.name = 'ApiError';
  }
}

export type ApiErrorKind = 'timeout' | '4xx' | '5xx' | 'network';

/** 실패 원인을 분석용으로 나눈다. */
export function apiErrorKind(error: unknown): ApiErrorKind {
  if (error instanceof ApiError) return error.status >= 500 ? '5xx' : '4xx';
  if (error instanceof Error && error.name === 'TimeoutError') return 'timeout';
  return 'network';
}

// 서버 로그에서 같은 기기의 요청을 묶고, 앱 버전별 오류를 가르는 데 쓴다.
function clientHeaders() {
  return {
    // UI 언어와 같은 기준으로 보내 추천 내용과 화면 언어가 어긋나지 않게 한다.
    'Accept-Language': mainLocale(),
    'X-Install-Id': installId(),
    'X-Client-Version': app.getVersion(),
  };
}

export async function apiPost<T>(
  path: string,
  body: unknown,
  timeoutMs = API_TIMEOUT_MS,
): Promise<T> {
  const baseUrl = getApiBaseUrl();

  try {
    const response = await fetch(`${baseUrl}${path}`, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        ...clientHeaders(),
      },
      body: JSON.stringify(body),
      signal: AbortSignal.timeout(timeoutMs),
    });
    if (!response.ok) {
      const text = await response.text();
      throw new ApiError(response.status, `... ${response.status}: ${text.slice(0, 200)}`);
    }
    const result = (await response.json()) as T;
    return result;
  } catch (error) {
    console.error(`POST ${path} 실패`, error);
    reportError(`api-post ${path}`, error);
    throw error;
  }
}

export async function apiGet<T>(path: string): Promise<T> {
  const baseUrl = getApiBaseUrl();

  try {
    const response = await fetch(`${baseUrl}${path}`, {
      headers: clientHeaders(),
      signal: AbortSignal.timeout(API_TIMEOUT_MS),
    });
    if (!response.ok) {
      const text = await response.text();
      throw new ApiError(response.status, `GET ${path} ${response.status}: ${text.slice(0, 200)}`);
    }
    const result = (await response.json()) as T;
    return result;
  } catch (error) {
    console.error(`GET ${path} 실패`, error);
    reportError(`api-get ${path}`, error);
    throw error;
  }
}
