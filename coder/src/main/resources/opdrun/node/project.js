// The project's files as the running program sees them, and what the stand-ins for Node's own modules share.
const LARGEST = 30000000;
const encoder = new TextEncoder(), decoder = new TextDecoder();
const changed = new Set();
const removed = new Set();

export const lines = [];
export const exitCode = { value: null };

export const project = {
  files: new Map(),
  network: false,
  async load() {
    const { files, network } = await (await fetch('/.opd/files.json')).json();
    project.network = network;
    let room = LARGEST;
    await Promise.all(files.filter(({ size }) => (room -= size) >= 0).map(async ({ path }) => {
      const answer = await fetch('/.opd/raw/' + path.split('/').map(encodeURIComponent).join('/'));
      project.files.set(path, new Uint8Array(await answer.arrayBuffer()));
    }));
  },
  text: (path) => (project.files.has(path) ? decoder.decode(project.files.get(path)) : undefined),
  write(path, data) {
    project.files.set(path, typeof data === 'string' ? encoder.encode(data) : new Uint8Array(data));
    removed.delete(path);
    changed.add(path);
  },
  remove(path) {
    changed.delete(path);
    removed.add(path);
    return project.files.delete(path);
  },
};

export const changedFiles = () => [...changed].map((path) => [path, project.files.get(path)]);
export const deletedFiles = () => [...removed];

let out = () => {}, err = () => {};
export function setOutput(toOut, toErr) {
  out = toOut;
  err = toErr;
}
export const writeOut = (text) => out(String(text));
export const writeErr = (text) => err(String(text));

function show(value, depth = 0, seen = new Set()) {
  if (typeof value === 'string') return depth ? JSON.stringify(value) : value;
  if (typeof value === 'function') return '[Function ' + (value.name || 'anonymous') + ']';
  if (typeof value === 'bigint') return value + 'n';
  if (value === null || typeof value !== 'object') return Object.is(value, -0) ? '-0' : String(value);
  if (value instanceof Error) return (value.stack || String(value)).replaceAll(self.location.origin + '/.opd/src/', '').replaceAll(self.location.origin + '/', '');
  if (value instanceof Date) return Number.isNaN(value.getTime()) ? 'Invalid Date' : value.toISOString();
  if (value instanceof RegExp) return String(value);
  if (value instanceof Promise) return 'Promise {}';
  if (seen.has(value)) return '[Circular]';
  if (depth > 4) return Array.isArray(value) ? '[Array]' : '[Object]';
  seen.add(value);
  const inner = (item) => show(item, depth + 1, seen);
  let open = '{', shut = '}', items;
  if (Array.isArray(value) || ArrayBuffer.isView(value)) {
    [open, shut] = ['[', ']'];
    if (!Array.isArray(value)) open = value.constructor.name + '(' + value.length + ') [';
    items = Array.from(value.length > 200 ? value.slice(0, 200) : value, inner);
    if (value.length > 200) items.push('... ' + (value.length - 200) + ' more');
  } else if (value instanceof Map) {
    open = 'Map(' + value.size + ') {';
    items = [...value].map(([key, item]) => inner(key) + ' => ' + inner(item));
  } else if (value instanceof Set) {
    open = 'Set(' + value.size + ') {';
    items = [...value].map(inner);
  } else {
    const name = value.constructor && value.constructor !== Object ? value.constructor.name + ' ' : '';
    open = name + '{';
    items = Object.entries(value).map(([key, item]) => (/^[A-Za-z_$][\w$]*$/.test(key) ? key : JSON.stringify(key)) + ': ' + inner(item));
  }
  seen.delete(value);
  if (!items.length) return open + shut;
  const line = items.join(', ');
  const pad = '  '.repeat(depth + 1);
  const space = open.endsWith('[') ? '' : ' ';
  return line.length < 72 && !line.includes('\n') ? open + space + line + space + shut : open + '\n' + pad + items.join(',\n' + pad) + '\n' + '  '.repeat(depth) + shut;
}

function format(values) {
  const rest = [...values];
  let first = '';
  if (typeof rest[0] === 'string' && /%[sdifjoO%]/.test(rest[0]) && rest.length > 1) {
    first = rest.shift().replace(/%([sdifjoO%])/g, (mark, kind) => {
      if (kind === '%') return '%';
      if (!rest.length) return mark;
      const value = rest.shift();
      if (kind === 'd' || kind === 'f') return String(Number(value));
      if (kind === 'i') return String(Math.trunc(Number(value)));
      return kind === 'j' ? JSON.stringify(value) : show(value, kind === 's' ? 0 : 1);
    });
    return [first, ...rest.map((value) => show(value))].join(' ');
  }
  return rest.map((value) => show(value)).join(' ');
}

let indent = '';
const counts = new Map(), clocks = new Map();
const line = (write, values) => write(indent + format(values).replaceAll('\n', '\n' + indent) + '\n');
Object.assign(self.console, {
  log: (...values) => line(writeOut, values), info: (...values) => line(writeOut, values), debug: (...values) => line(writeOut, values),
  dir: (value) => line(writeOut, [value]), warn: (...values) => line(writeErr, values), error: (...values) => line(writeErr, values),
  trace: (...values) => line(writeErr, ['Trace:', ...values]),
  assert: (fine, ...values) => { if (!fine) line(writeErr, ['Assertion failed', ...values]); },
  group: (...values) => { if (values.length) line(writeOut, values); indent += '  '; },
  groupEnd: () => { indent = indent.slice(2); },
  count: (name = 'default') => { counts.set(name, (counts.get(name) || 0) + 1); line(writeOut, [name + ': ' + counts.get(name)]); },
  time: (name = 'default') => { clocks.set(name, performance.now()); },
  timeLog: (name = 'default') => line(writeOut, [name + ': ' + (performance.now() - clocks.get(name)).toFixed(2) + 'ms']),
  timeEnd: (name = 'default') => { self.console.timeLog(name); clocks.delete(name); },
  table: (rows) => table(rows),
});

function table(rows) {
  if (rows === null || typeof rows !== 'object') return self.console.log(rows);
  const entries = Object.entries(rows);
  const columns = [...new Set(entries.flatMap(([, row]) => (row && typeof row === 'object' ? Object.keys(row) : ['Values'])))];
  const cells = [['', ...columns], ...entries.map(([key, row]) => [key, ...columns.map((column) => {
    const value = row && typeof row === 'object' ? row[column] : row;
    return value === undefined ? '' : show(value, 1);
  })])];
  const widths = cells[0].map((_, index) => Math.max(...cells.map((row) => row[index].length)));
  writeOut(cells.map((row) => row.map((cell, index) => cell.padEnd(widths[index])).join('  ').trimEnd()).join('\n') + '\n');
}

self.prompt = (question = '') => {
  if (question) writeOut(question + ' ');
  const answer = lines.length ? lines.shift() : null;
  if (answer !== null) writeOut(answer + '\n');
  return answer;
};
