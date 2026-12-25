import { promises } from '/.opd/node/fs.js';

export default promises;
export const { readFile, writeFile, appendFile, mkdir, readdir, unlink, rm, rename, copyFile, stat, access } = promises;
