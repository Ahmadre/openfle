// Fills public/, which is generated and git-ignored: the optimized pictures and videos from assets/, the
// logo from docs/images/logo, and the .nojekyll GitHub Pages needs so it serves the _next/ folder.
// A mirror, not a copy: whatever is gone from the sources is gone from public/ too.
import fs from 'node:fs';
import path from 'node:path';

const site = process.cwd();
const pub = path.join(site, 'public');

fs.rmSync(pub, { recursive: true, force: true });
fs.mkdirSync(pub, { recursive: true });
fs.cpSync(path.join(site, 'assets'), path.join(pub, 'assets'), {
  recursive: true,
  filter: (src) => !src.endsWith('manifest.json'),
});
fs.cpSync(path.join(site, '..', 'docs', 'images', 'logo'), path.join(pub, 'logo'), { recursive: true });
fs.writeFileSync(path.join(pub, '.nojekyll'), '');

const count = (dir) =>
  fs.readdirSync(dir, { withFileTypes: true }).reduce((n, e) => n + (e.isDirectory() ? count(path.join(dir, e.name)) : 1), 0);
console.log(`public/: ${count(pub)} files`);
