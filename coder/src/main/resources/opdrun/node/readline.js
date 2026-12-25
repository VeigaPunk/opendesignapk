import { lines, writeOut } from '/.opd/node/project.js';

/** The answers come from the lines the person or the model prepared; when they run out the input ends. */
export function createInterface() {
  const heard = { line: [], close: [] };
  let closed = false;
  const face = {
    question(text, options, answer = options) {
      writeOut(text);
      if (!lines.length) return face.close();
      const line = lines.shift();
      writeOut(line + '\n');
      setTimeout(() => answer(line), 0);
    },
    on(event, action) {
      if (heard[event]) heard[event].push(action);
      if (event === 'line') setTimeout(function next() {
        if (closed) return;
        if (!lines.length) return face.close();
        const line = lines.shift();
        heard.line.forEach((listener) => listener(line));
        setTimeout(next, 0);
      }, 0);
      return face;
    },
    once: (event, action) => face.on(event, action),
    close() {
      if (closed) return;
      closed = true;
      heard.close.forEach((listener) => listener());
    },
    setPrompt(text) { face.text = text; },
    prompt: () => writeOut(face.text ?? '> '),
    async *[Symbol.asyncIterator]() { while (!closed && lines.length) yield lines.shift(); },
  };
  return face;
}
export const promises = {
  createInterface() {
    const face = createInterface();
    const ask = face.question;
    face.question = (text) => (lines.length ? new Promise((resolve) => ask(text, resolve)) : Promise.reject(new Error('The program asked for more input than it was given')));
    return face;
  },
};
export default { createInterface, promises };
