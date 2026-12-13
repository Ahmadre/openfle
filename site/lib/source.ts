import fs from 'node:fs';
import path from 'node:path';

import { pageOf } from './content';

/** The repository root: the site lives in site/, its pages are the repository's own Markdown. */
export const REPO_ROOT = path.join(process.cwd(), '..');

export function readRepoFile(file: string): string {
  return fs.readFileSync(path.join(REPO_ROOT, file), 'utf8');
}

/** The Markdown of a page, as the site shows it.
 *
 * Every page is a repository file read as it is, so the documentation exists once and reads the same on
 * GitHub. The README is the exception: it opens with the logo, the badges and an install section that the
 * site has elsewhere, so those come off and it gets a title of its own.
 */
export function readPage(slug: string): { file: string; source: string } {
  const page = pageOf(slug);
  if (!page) throw new Error(`no page ${slug}`);
  const text = readRepoFile(page.file);
  return { file: page.file, source: page.file === 'README.md' ? introduction(text) : text };
}

function introduction(readme: string): string {
  const body = readme.slice(readme.indexOf('\n', readme.indexOf('\n# ')+ 1) + 1);
  const sections = body.split(/\n(?=## )/);
  const skip = ['## Getting started', '## Documentation'];
  const kept = sections
    .map((s, i) => (i === 0 ? s.replace(/^\s*(\[!\[[^\n]*\n)+/, '') : s))
    .filter((s) => !skip.some((h) => s.startsWith(h)));
  return `# What is OpenFLE?\n\n${kept.join('\n').trim()}\n`;
}

/** The released version, from the install line in the README: one place to change it, and the site can
 *  never show a version the README does not. */
export function releasedVersion(): string {
  const m = /openfle-spring-boot-starter:([0-9A-Za-z.-]+)"/.exec(readRepoFile('README.md'));
  if (!m) throw new Error('README.md has no starter version');
  return m[1]!;
}
