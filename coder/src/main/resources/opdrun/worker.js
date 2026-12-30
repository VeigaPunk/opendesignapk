// Runs one file of the project, Python or JavaScript, away from the page so that an endless loop can be stopped.
import { project, lines, exitCode, setOutput, changedFiles, deletedFiles } from '/.opd/node/project.js';

const PYODIDE = 'https://cdn.jsdelivr.net/pyodide/v314.0.8/full/';
const post = (type, value) => self.postMessage({ type, value });
const own = new RegExp(self.location.origin.replace(/[.]/g, '\\.') + '(/\\.opd/src)?/', 'g');
const clean = (text) => String(text).replace(own, '').split('\n').filter((line) => !/^\s+at .*\.opd\//.test(line)).join('\n');
setOutput((text) => post('out', text), (text) => post('err', text));

self.onmessage = async ({ data }) => {
  let code = 1;
  try {
    await project.load();
    lines.push(...(data.input ? data.input.replace(/\n$/, '').split('\n') : []));
    code = data.file.endsWith('.py') ? await python(data.file, data.args) : await javascript(data.file, data.args);
  } catch (error) {
    post('err', clean(error && error.stack || error) + '\n');
  }
  post('done', code);
};

async function python(file, args) {
  post('phase', 'Getting Python. The first time it is about 12 MB');
  const { loadPyodide } = await import(PYODIDE + 'pyodide.mjs').catch(() => {
    throw 'Python could not be downloaded. It comes from cdn.jsdelivr.net the first time a program runs, so check the connection and run it again.';
  });
  const py = await loadPyodide({ indexURL: PYODIDE, env: { HOME: '/project', MPLBACKEND: 'Agg' } });
  const writer = (type) => {
    const decoder = new TextDecoder();
    return { write: (bytes) => (post(type, decoder.decode(bytes, { stream: true })), bytes.length) };
  };
  py.setStdout(writer('out'));
  py.setStderr(writer('err'));
  py.setStdin({
    stdin() {
      if (!lines.length) return undefined;
      const line = lines.shift();
      post('out', line + '\n');
      return line;
    },
  });
  py.FS.mkdirTree('/project');
  for (const [path, bytes] of project.files) {
    const folder = path.split('/').slice(0, -1).join('/');
    if (folder) py.FS.mkdirTree('/project/' + folder);
    py.FS.writeFile('/project/' + path, bytes);
  }
  const sources = [...project.files.keys()].filter((path) => path.endsWith('.py')).map(project.text).join('\n');
  post('phase', 'Getting the packages the program uses');
  await py.loadPackagesFromImports(sources, { messageCallback: () => {}, errorCallback: (text) => post('err', text + '\n') });
  if (project.network && project.files.has('requirements.txt')) {
    await py.loadPackage('micropip', { messageCallback: () => {} });
    const wanted = project.text('requirements.txt').split('\n').map((line) => line.replace(/#.*/, '').trim()).filter(Boolean);
    try {
      await py.pyimport('micropip').install(wanted);
    } catch (error) {
      post('err', 'Some packages of requirements.txt cannot run here: ' + String(error.message).trim().split('\n').pop() + '\n');
    }
  }
  py.globals.set('_opd_file', file);
  py.globals.set('_opd_args', JSON.stringify(args));
  post('running');
  const code = await py.runPythonAsync(RUN_PYTHON);
  const made = JSON.parse(py.globals.get('_opd_made'));
  const removed = JSON.parse(py.globals.get('_opd_removed'));
  send(made.map((path) => [path, py.FS.readFile('/project/' + path)]), removed);
  return code;
}

const RUN_PYTHON = `
import json, os, runpy, sys, traceback, warnings
sys.dont_write_bytecode = True
os.chdir('/project')
sys.path[:0] = [os.path.join('/project', os.path.dirname(_opd_file)), '/project']
sys.argv = [_opd_file, *json.loads(_opd_args)]

def _opd_files():
    found = {}
    for folder, _, names in os.walk('/project'):
        for name in names:
            path = os.path.join(folder, name)
            state = os.stat(path)
            found[os.path.relpath(path, '/project')] = (state.st_mtime_ns, state.st_size)
    return found

def _opd_run():
    # The app shows every figure, so plt.show() has nothing to complain about.
    warnings.filterwarnings('ignore', message='.*non-interactive.*')
    try:
        runpy.run_path(_opd_file, run_name='__main__')
        return 0
    except SystemExit as stop:
        if stop.code is None or isinstance(stop.code, int):
            return stop.code or 0
        print(stop.code, file=sys.stderr)
        return 1
    except BaseException as error:
        trace = error.__traceback__
        while trace and trace.tb_frame.f_code.co_filename != _opd_file:
            trace = trace.tb_next
        traceback.print_exception(type(error), error, trace)
        return 1
    finally:
        if 'matplotlib.pyplot' in sys.modules:
            plot = sys.modules['matplotlib.pyplot']
            warnings.simplefilter('ignore')
            for number in plot.get_fignums():
                plot.figure(number).savefig(f'figure-{number}.png', dpi=150)
        sys.stdout.flush()
        sys.stderr.flush()

_opd_before = _opd_files()
_opd_code = _opd_run()
_opd_after = _opd_files()
_opd_made = json.dumps([path for path, state in _opd_after.items() if _opd_before.get(path) != state])
_opd_removed = json.dumps([path for path in _opd_before if path not in _opd_after])
_opd_code
`;

async function javascript(file, args) {
  const source = project.text(file);
  if (source === undefined) throw new Error('There is no file ' + file);
  // Only here: Python's loader would take the stand-in for a real Node.
  (await import('/.opd/node/process.js')).default.argv.splice(1, 1, file, ...args);
  let pending = 0, failed = 0;
  const wait = self.setTimeout.bind(self);
  countTimers((change) => { pending += change; });
  const fail = (error) => {
    if (error && error.opdExit) return;
    failed = 1;
    post('err', clean(error && error.stack || error) + '\n');
  };
  self.addEventListener('unhandledrejection', (event) => { event.preventDefault(); fail(event.reason); });
  self.addEventListener('error', (event) => { event.preventDefault(); fail(event.error || event.message); });
  const module = file.endsWith('.mjs') || /^\s*(import|export)\b/m.test(source) || /^(?:(?:const|let|var)\s.*=\s*)?await\b/m.test(source);
  try {
    if (module) {
      post('running');
      await import('/.opd/src/' + file.split('/').map(encodeURIComponent).join('/'));
    } else {
      const packages = await commonPackages();
      post('running');
      common(packages)(null, './' + file);
    }
  } catch (error) {
    fail(error);
  }
  // Timers and requests the program started still belong to it.
  for (let quiet = 0; quiet < 2 && exitCode.value === null && !failed;) {
    await new Promise((resolve) => wait(resolve, 15));
    quiet = pending > 0 ? 0 : quiet + 1;
  }
  send(changedFiles(), deletedFiles());
  return exitCode.value ?? failed;
}

function countTimers(change) {
  const open = new Set();
  const { setTimeout: later, clearTimeout: cancel, setInterval: every, clearInterval: stop, fetch: get } = self;
  const close = (id) => { if (open.delete(id)) change(-1); };
  self.setTimeout = (action, time, ...rest) => {
    const id = later(() => { try { action(...rest); } finally { close(id); } }, time);
    open.add(id);
    change(1);
    return id;
  };
  self.setInterval = (action, time, ...rest) => {
    const id = every(action, time, ...rest);
    open.add(id);
    change(1);
    return id;
  };
  self.clearTimeout = (id) => { close(id); cancel(id); };
  self.clearInterval = (id) => { close(id); stop(id); };
  self.setImmediate = (action, ...rest) => self.setTimeout(action, 0, ...rest);
  self.fetch = async (...request) => {
    change(1);
    try { return await get(...request); } finally { change(-1); }
  };
}

const LOCAL = new Set(['fs', 'fs/promises', 'process', 'readline', 'readline/promises']);

/** Everything require() may be asked for outside the project has to be there before the program starts. */
async function commonPackages() {
  const names = new Set();
  for (const path of project.files.keys()) {
    if (!/\.c?js$/.test(path)) continue;
    for (const [, name] of project.text(path).matchAll(/\brequire\(\s*['"]([^'"./][^'"]*)['"]\s*\)/g)) names.add(name);
  }
  const packages = new Map();
  for (const name of names) {
    const plain = name.replace(/^node:/, '');
    const module = await import(LOCAL.has(plain) ? '/.opd/node/' + plain.replace('/', '-') + '.js' : 'https://esm.sh/' + plain);
    packages.set(name, module.default ?? module);
  }
  return packages;
}

function common(packages) {
  const loaded = new Map();
  const load = (from, name) => {
    if (packages.has(name)) return packages.get(name);
    if (!/^[./]/.test(name)) throw new Error("Cannot find module '" + name + "'");
    const parts = name.startsWith('/') ? [] : (from ? from.split('/').slice(0, -1) : []);
    for (const part of name.split('/')) {
      if (part === '..') parts.pop();
      else if (part && part !== '.') parts.push(part);
    }
    const base = parts.join('/');
    const path = [base, base + '.js', base + '.cjs', base + '.json', base + '/index.js'].find((option) => project.files.has(option));
    if (!path) throw new Error("Cannot find module '" + name + "'" + (from ? ' from ' + from : ''));
    if (loaded.has(path)) return loaded.get(path).exports;
    const module = { exports: {}, id: path, filename: path };
    loaded.set(path, module);
    if (path.endsWith('.json')) {
      module.exports = JSON.parse(project.text(path));
    } else {
      const require = (wanted) => load(path, wanted);
      require.main = loaded.values().next().value;
      const source = project.text(path).replace(/^#!.*/, '');
      const run = (0, eval)('(function (exports, require, module, __filename, __dirname) {' + source + '\n})\n//# sourceURL=' + self.location.origin + '/' + path);
      run.call(module.exports, module.exports, require, module, path, path.split('/').slice(0, -1).join('/') || '.');
    }
    return module.exports;
  };
  return load;
}

/** Hands the files a program wrote to the app, as long as they fit, and the names it deleted. */
function send(files, removed = []) {
  let room = 3000000;
  const list = [];
  for (const [path, bytes] of files) {
    room -= bytes.length;
    if (room < 0) {
      post('err', 'The files this program wrote are too large to keep.\n');
      break;
    }
    let text = '';
    for (let start = 0; start < bytes.length; start += 32768) text += String.fromCharCode(...bytes.subarray(start, start + 32768));
    list.push({ path, base64: btoa(text) });
  }
  post('files', { files: list, removed });
}
