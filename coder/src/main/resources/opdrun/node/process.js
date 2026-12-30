import { exitCode, lines, writeErr, writeOut } from '/.opd/node/project.js';

const started = performance.now();
const process = {
  argv: ['node', 'program'], env: {}, platform: 'browser', pid: 1, version: 'v22.0.0', versions: { node: '22.0.0' },
  get exitCode() { return exitCode.value ?? undefined; },
  set exitCode(value) { exitCode.value = Number(value) || 0; },
  cwd: () => '/project',
  exit(code = process.exitCode ?? 0) {
    exitCode.value = Number(code) || 0;
    throw Object.assign(new Error('The program ended'), { opdExit: true });
  },
  nextTick: (action, ...rest) => queueMicrotask(() => action(...rest)),
  uptime: () => (performance.now() - started) / 1000,
  memoryUsage: () => ({ rss: 0, heapTotal: 0, heapUsed: 0 }),
  hrtime: Object.assign(() => {
    const now = performance.now();
    return [Math.floor(now / 1000), Math.floor((now % 1000) * 1e6)];
  }, { bigint: () => BigInt(Math.round(performance.now() * 1e6)) }),
  on: () => process, once: () => process, off: () => process,
  stdout: { write: (text) => (writeOut(text), true), isTTY: false, columns: 80 },
  stderr: { write: (text) => (writeErr(text), true), isTTY: false },
  stdin: {
    setEncoding() { return this; }, resume() { return this; }, pause() { return this; },
    on(event, action) {
      if (event === 'data' && lines.length) setTimeout(() => action(lines.splice(0).join('\n') + '\n'), 0);
      if (event === 'end') setTimeout(action, 1);
      return this;
    },
    async *[Symbol.asyncIterator]() { while (lines.length) yield lines.shift() + '\n'; },
  },
};
self.process = process;
self.global = self;
export default process;
export const { argv, env, platform, version, versions, cwd, exit, nextTick, uptime, hrtime, stdout, stderr, stdin } = process;
