'use strict';
(() => {
  const LIMIT = 200000;
  const file = new URLSearchParams(location.search).get('file') || '';
  const find = (id) => document.getElementById(id);
  const button = find('go'), status = find('state'), out = find('out'), made = find('files');
  let worker = null, state = 'ready', text = '', length = 0, files = [], deleted = [], started = 0, urls = [];

  document.title = file;
  status.textContent = 'Ready';

  function say(message, bad) {
    status.textContent = message;
    status.classList.toggle('bad', Boolean(bad));
  }

  function print(part, error) {
    if (length >= LIMIT) return;
    let piece = part;
    if (length + piece.length > LIMIT) piece = piece.slice(0, LIMIT - length) + '\n[More output is not shown.]\n';
    length += part.length;
    text += piece;
    const main = out.parentElement;
    const follow = main.scrollHeight - main.scrollTop - main.clientHeight < 40;
    const last = out.lastElementChild;
    if (last && (last.className === 'err') === Boolean(error)) {
      last.append(piece);
    } else {
      const span = document.createElement('span');
      if (error) span.className = 'err';
      span.append(piece);
      out.append(span);
    }
    if (follow) main.scrollTop = main.scrollHeight;
  }

  function end(next, message, bad) {
    if (worker) worker.terminate();
    worker = null;
    state = next;
    button.textContent = 'Run again';
    say(message, bad);
  }

  function show(entry) {
    const type = { png: 'image/png', jpg: 'image/jpeg', jpeg: 'image/jpeg', gif: 'image/gif', webp: 'image/webp', svg: 'image/svg+xml' }[entry.path.split('.').pop().toLowerCase()];
    if (!type) {
      const line = document.createElement('p');
      line.textContent = 'Wrote ' + entry.path;
      made.append(line);
      return;
    }
    const url = URL.createObjectURL(new Blob([Uint8Array.from(atob(entry.base64), (c) => c.charCodeAt(0))], { type }));
    urls.push(url);
    const figure = document.createElement('figure'), image = document.createElement('img'), caption = document.createElement('figcaption');
    image.src = url;
    image.alt = entry.path;
    caption.textContent = entry.path;
    figure.append(image, caption);
    made.append(figure);
  }

  /** Splits a command line the way a shell does: spaces separate, quotes keep together. */
  function split(line) {
    return [...line.matchAll(/(?:"[^"]*"|'[^']*'|[^\s"'])+/g)].map(([part]) => part.replace(/"([^"]*)"|'([^']*)'/g, (_, double, single) => double ?? single));
  }

  function start(input, args) {
    if (worker) worker.terminate();
    urls.forEach((url) => URL.revokeObjectURL(url));
    urls = [];
    files = [];
    deleted = [];
    text = '';
    length = 0;
    out.textContent = '';
    made.textContent = '';
    state = 'loading';
    say('Starting');
    button.textContent = 'Stop';
    worker = new Worker('/.opd/worker.js', { type: 'module' });
    worker.onerror = (event) => {
      event.preventDefault();
      print((event.message || 'The program could not be started.') + '\n', true);
      end('failed', 'Stopped with an error', true);
    };
    worker.onmessage = ({ data }) => {
      if (data.type === 'out') print(data.value, false);
      else if (data.type === 'err') print(data.value, true);
      else if (data.type === 'phase') say(data.value);
      else if (data.type === 'running') {
        state = 'running';
        started = performance.now();
        say('Running');
      } else if (data.type === 'files') {
        files = data.value.files;
        deleted = data.value.removed || [];
        files.forEach(show);
      } else if (data.type === 'done') {
        const seconds = started ? ((performance.now() - started) / 1000).toFixed(1) : '0';
        if (!length) print(data.value === 0 ? 'The program finished without printing anything.\n' : '', false);
        if (data.value === 0) end('done', 'Finished in ' + seconds + ' s');
        else end('failed', data.value === 1 ? 'Stopped with an error' : 'Stopped with exit code ' + data.value, true);
      }
    };
    worker.postMessage({ file, input: input || '', args: split(args || '') });
  }

  button.addEventListener('click', () => {
    if (worker) end('stopped', 'Stopped');
    else start(find('input').value, find('args').value);
  });

  window.opd = {
    start,
    state: () => ({ state, output: text, message: status.textContent }),
    files: () => files,
    deleted: () => deleted,
  };
})();
