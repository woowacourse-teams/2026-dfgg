import { describe, expect, it } from 'vitest';
import {
  TailBuffer,
  createOnce,
  describeExecError,
  ffmpegErrorTail,
  redactPaths,
  toMessage,
} from '../diagnostics';

describe('실패 진단 정보 다듬기', () => {
  it('경로 속 사용자 이름을 가린다', () => {
    expect(redactPaths("open 'C:\\Users\\홍길동\\AppData\\Roaming\\dfgg\\raw.mkv' failed")).toBe(
      "open 'C:\\Users\\<user>\\AppData\\Roaming\\dfgg\\raw.mkv' failed",
    );
    expect(redactPaths('c:/users/kim/x')).toBe('c:/users/<user>/x');
  });

  it('에러 메시지는 한 줄로, 길이 제한', () => {
    expect(toMessage(new Error('a\n  b'))).toBe('a b');
    expect(toMessage('x'.repeat(500), 10)).toHaveLength(10);
  });

  it('ffmpeg 로그에서 진행 줄을 빼고 에러 줄만 고른다', () => {
    const log = [
      'Input #0, lavfi, from gfxcapture',
      'frame=  100 fps= 30 dup=0 drop=0 speed=1.00x',
      '[h264_nvenc @ 0x1a2b3c] OpenEncodeSessionEx failed: unsupported device (2)',
      '[vost#0:0/h264_nvenc @ 0xdead] Error while opening encoder',
      'frame=  101 fps= 30 dup=0 drop=0 speed=1.00x',
    ].join('\r');

    expect(ffmpegErrorTail(log)).toBe(
      '[h264_nvenc] OpenEncodeSessionEx failed: unsupported device (2) | [vost#0:0/h264_nvenc] Error while opening encoder',
    );
  });

  it('에러 줄이 없으면 진행 줄을 뺀 마지막 줄, 아무것도 없으면 undefined', () => {
    expect(ffmpegErrorTail('frame=1 fps=30\nExiting normally, received signal 2.')).toBe(
      'Exiting normally, received signal 2.',
    );
    expect(ffmpegErrorTail('frame=1 fps=30\n')).toBeUndefined();
  });

  it('execFile 에러는 명령줄(사용자 경로) 대신 stderr 를 쓴다', () => {
    const error = Object.assign(new Error('Command failed: C:\\Users\\kim\\ffmpeg.exe -i ...'), {
      code: 1,
      killed: false,
      signal: null,
      stderr: '[h264_amf @ 0x1] DLL amfrt64.dll failed to open\n',
    });
    expect(describeExecError(error)).toEqual({
      code: '1',
      timeout: false,
      signal: undefined,
      error: '[h264_amf] DLL amfrt64.dll failed to open',
    });

    const timeout = Object.assign(new Error('Command failed'), { killed: true, signal: 'SIGTERM' });
    expect(describeExecError(timeout)).toMatchObject({ timeout: true, signal: 'SIGTERM' });
  });

  it('stderr 는 마지막 부분만 들고 있는다', () => {
    const tail = new TailBuffer(5);
    tail.push('abc');
    tail.push(Buffer.from('defg'));
    expect(tail.toString()).toBe('cdefg');
  });

  it('같은 실패는 한 번만 통과시킨다', () => {
    const once = createOnce();
    expect(once('a')).toBe(true);
    expect(once('a')).toBe(false);
    expect(once('b')).toBe(true);
  });
});
