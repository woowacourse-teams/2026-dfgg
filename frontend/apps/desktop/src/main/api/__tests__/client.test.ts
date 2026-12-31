import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { apiGet, apiPost } from '../client';

vi.mock('electron', () => ({ app: { getVersion: () => '1.4.2' } }));
vi.mock('../config', () => ({ getApiBaseUrl: () => 'http://api.test' }));
vi.mock('../../locale', () => ({ mainLocale: () => 'ko' }));
vi.mock('../../sentry', () => ({ reportError: vi.fn() }));
vi.mock('../../analytics/installId', () => ({
  installId: () => '3f2a9c1e-7b4d-4e2a-9c1e-5d6f7a8b9c0d',
}));

const fetchMock = vi.fn();

function sentHeaders() {
  const init = fetchMock.mock.calls[0][1] as RequestInit;
  return init.headers as Record<string, string>;
}

describe('api client', () => {
  beforeEach(() => {
    fetchMock.mockResolvedValue(new Response('{}', { status: 200 }));
    vi.stubGlobal('fetch', fetchMock);
  });

  afterEach(() => {
    fetchMock.mockReset();
    vi.unstubAllGlobals();
  });

  it('POST 요청에 설치 id와 앱 버전을 담아 서버 로그에서 같은 기기의 요청을 묶게 한다', async () => {
    await apiPost('/api/counters', {});

    expect(sentHeaders()).toMatchObject({
      'X-Install-Id': '3f2a9c1e-7b4d-4e2a-9c1e-5d6f7a8b9c0d',
      'X-Client-Version': '1.4.2',
    });
  });

  it('GET 요청에도 설치 id와 앱 버전을 담는다', async () => {
    await apiGet('/api/aram-mayhem/augments');

    expect(sentHeaders()).toMatchObject({
      'X-Install-Id': '3f2a9c1e-7b4d-4e2a-9c1e-5d6f7a8b9c0d',
      'X-Client-Version': '1.4.2',
    });
  });
});
