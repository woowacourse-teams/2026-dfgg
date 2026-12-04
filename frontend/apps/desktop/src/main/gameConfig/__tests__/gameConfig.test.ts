import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ensureBorderlessMode } from '../gameConfig';

const trackEvent = vi.fn();
let installDir: string;
let userData: string;

vi.mock('electron', () => ({ app: { getPath: () => userData } }));
vi.mock('../../analytics/umami', () => ({
  trackEvent: (...args: unknown[]) => trackEvent(...args),
}));
vi.mock('../../sentry', () => ({ reportError: vi.fn() }));
vi.mock('../../lcu/state', () => ({ getLcuState: () => ({ phase: 'Lobby' }) }));
vi.mock('../../lcu/credentials', () => ({
  readInstallDirFromMetadata: () => installDir,
  fallbackDirs: () => [],
}));

// 같은 실패는 실행당 한 번만 보내므로, 테스트마다 서로 다른 실패를 쓴다.
describe('화면 모드 자동 전환 실패 기록 (ensureBorderlessMode)', () => {
  beforeEach(() => {
    trackEvent.mockClear();
    installDir = fs.mkdtempSync(path.join(os.tmpdir(), 'lol-'));
    userData = fs.mkdtempSync(path.join(os.tmpdir(), 'dfgg-'));
  });

  afterEach(() => {
    fs.rmSync(installDir, { recursive: true, force: true });
    fs.rmSync(userData, { recursive: true, force: true });
  });

  const writeCfg = (text: string) => {
    fs.mkdirSync(path.join(installDir, 'Config'), { recursive: true });
    const file = path.join(installDir, 'Config', 'game.cfg');
    fs.writeFileSync(file, text);
    return file;
  };

  it('전체 화면이면 테두리 없음으로 바꾸고 아무것도 보내지 않는다', () => {
    const file = writeCfg('[General]\nWindowMode=0\n');

    ensureBorderlessMode();

    expect(fs.readFileSync(file, 'utf8')).toContain('WindowMode=2');
    expect(trackEvent).not.toHaveBeenCalled();
  });

  it('설정 파일을 못 찾으면 이유를 한 번만 보낸다', () => {
    ensureBorderlessMode();
    ensureBorderlessMode();

    expect(trackEvent).toHaveBeenCalledTimes(1);
    expect(trackEvent).toHaveBeenCalledWith('desktop-error', {
      type: 'borderless-skip',
      reason: 'no-config',
    });
  });

  it('WindowMode 줄이 없으면 no-window-mode', () => {
    writeCfg('[General]\nHeight=1080\n');

    ensureBorderlessMode();

    expect(trackEvent).toHaveBeenCalledWith('desktop-error', {
      type: 'borderless-skip',
      reason: 'no-window-mode',
    });
  });

  it('쓰기에 실패하면 단계와 에러 코드를 보낸다', () => {
    writeCfg('[General]\nWindowMode=0\n');
    const realWrite = fs.writeFileSync;
    const spy = vi.spyOn(fs, 'writeFileSync').mockImplementation((file, ...rest) => {
      if (String(file).endsWith('game.cfg')) {
        throw Object.assign(new Error('EPERM: operation not permitted'), { code: 'EPERM' });
      }
      return realWrite(file, ...(rest as [string]));
    });

    ensureBorderlessMode();
    spy.mockRestore();

    expect(trackEvent).toHaveBeenCalledWith(
      'desktop-error',
      expect.objectContaining({
        type: 'borderless',
        step: 'write',
        code: 'EPERM',
        windowMode: 0,
        phase: 'Lobby',
      }),
    );
  });
});
