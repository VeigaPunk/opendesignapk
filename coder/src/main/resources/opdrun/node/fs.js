import { project, lines } from '/.opd/node/project.js';

const place = (path) => {
  const parts = [];
  for (const part of String(path instanceof URL ? decodeURIComponent(path.pathname) : path).replace(/^(\/project|\/\.opd\/src)(?=\/|$)/, '').split('/')) {
    if (part === '..') parts.pop();
    else if (part && part !== '.') parts.push(part);
  }
  return parts.join('/');
};
const missing = (action, path) => Object.assign(new Error('ENOENT: no such file or directory, ' + action + " '" + path + "'"), { code: 'ENOENT', path });
const under = (path) => [...project.files.keys()].filter((name) => !path || name.startsWith(path + '/'));
const folders = new Set();
const encodingOf = (options) => (typeof options === 'string' ? options : options && options.encoding);

export function readFileSync(path, options) {
  if (path === 0 || path === '/dev/stdin') return lines.splice(0).join('\n');
  const bytes = project.files.get(place(path));
  if (!bytes) throw missing('open', path);
  return encodingOf(options) ? new TextDecoder().decode(bytes) : Object.assign(bytes.slice(), { toString: () => new TextDecoder().decode(bytes) });
}
export const writeFileSync = (path, data) => project.write(place(path), data);
export function appendFileSync(path, data) {
  const old = project.files.get(place(path)) || new Uint8Array();
  const more = typeof data === 'string' ? new TextEncoder().encode(data) : data;
  const all = new Uint8Array(old.length + more.length);
  all.set(old);
  all.set(more, old.length);
  project.write(place(path), all);
}
export const existsSync = (path) => project.files.has(place(path)) || folders.has(place(path)) || place(path) === '' || under(place(path)).length > 0;
export const mkdirSync = (path) => { folders.add(place(path)); };
export function readdirSync(path) {
  const folder = place(path);
  if (!existsSync(path)) throw missing('scandir', path);
  return [...new Set(under(folder).map((name) => name.slice(folder ? folder.length + 1 : 0).split('/')[0]))].sort();
}
export function unlinkSync(path) {
  if (!project.remove(place(path))) throw missing('unlink', path);
}
export function rmSync(path) {
  const target = place(path);
  folders.delete(target);
  project.remove(target);
  under(target).forEach((name) => project.remove(name));
}
export function renameSync(from, to) {
  if (place(from) === place(to)) return;
  const bytes = readFileSync(from);
  project.write(place(to), bytes);
  unlinkSync(from);
}
export const copyFileSync = (from, to) => project.write(place(to), readFileSync(from));
export function statSync(path) {
  const bytes = project.files.get(place(path));
  if (!bytes && !existsSync(path)) throw missing('stat', path);
  return { size: bytes ? bytes.length : 0, isFile: () => Boolean(bytes), isDirectory: () => !bytes, mtime: new Date(), mtimeMs: Date.now() };
}

const later = (action) => async (...values) => action(...values);
export const promises = {
  readFile: later(readFileSync), writeFile: later(writeFileSync), appendFile: later(appendFileSync), mkdir: later(mkdirSync), readdir: later(readdirSync),
  unlink: later(unlinkSync), rm: later(rmSync), rename: later(renameSync), copyFile: later(copyFileSync), stat: later(statSync),
  access: later((path) => { if (!existsSync(path)) throw missing('access', path); }),
};
const called = (action) => (...values) => {
  const done = values.pop();
  promises[action](...values).then((value) => done(null, value), done);
};
export const readFile = called('readFile'), writeFile = called('writeFile'), appendFile = called('appendFile'), mkdir = called('mkdir'), readdir = called('readdir');
export const unlink = called('unlink'), stat = called('stat'), access = called('access');
export default {
  readFileSync, writeFileSync, appendFileSync, existsSync, mkdirSync, readdirSync, unlinkSync, rmSync, renameSync, copyFileSync, statSync,
  promises, readFile, writeFile, appendFile, mkdir, readdir, unlink, stat, access,
};
