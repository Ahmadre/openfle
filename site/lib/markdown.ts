import fs from 'node:fs';
import path from 'node:path';

import rehypeAutolinkHeadings from 'rehype-autolink-headings';
import rehypeRaw from 'rehype-raw';
import rehypeSlug from 'rehype-slug';
import rehypeStringify from 'rehype-stringify';
import remarkGfm from 'remark-gfm';
import remarkParse from 'remark-parse';
import remarkRehype from 'remark-rehype';
import { createHighlighter, type Highlighter } from 'shiki';
import { unified } from 'unified';
import { SKIP, visit } from 'unist-util-visit';
import type { Element, ElementContent, Root as HastRoot, Text as HastText } from 'hast';

import { BASE, SITE, pageForFile } from './content';
import { IMAGE_MANIFEST } from './images';
import { REPO_ROOT } from './source';

export interface Heading {
  id: string;
  text: string;
  depth: number;
}

export interface RenderedPage {
  html: string;
  title: string;
  headings: Heading[];
}

// ── links ───────────────────────────────────────────────────────────────────
//
// The pages are the repository's own Markdown, so their links are relative paths between repository files:
// `key-management.md`, `../samples/boot-app`, `docs/threat-model.md`. A file the site shows becomes its page;
// anything else (code, the test vectors, the licence) goes to the file on GitHub.

function rewriteHref(from: string, href: string): string {
  if (/^([a-z][a-z0-9+.-]*:|#|\/)/i.test(href)) return href;
  const [target = '', hash] = href.split('#');
  const file = path.posix.normalize(path.posix.join(path.posix.dirname(from), target));
  const page = pageForFile(file);
  if (page) return `${BASE}/${page.slug}/${hash ? `#${hash}` : ''}`;
  const full = path.join(REPO_ROOT, file);
  const kind = fs.existsSync(full) && fs.statSync(full).isDirectory() ? 'tree' : 'blob';
  return `${SITE.repo}/${kind}/main/${file}${hash ? `#${hash}` : ''}`;
}

function rehypeLinks(from: string) {
  return (tree: HastRoot) => {
    visit(tree, 'element', (node: Element) => {
      if (node.tagName !== 'a') return;
      const href = String(node.properties?.href ?? '');
      const next = rewriteHref(from, href);
      node.properties!.href = next;
      if (next.startsWith('http')) {
        node.properties!.target = '_blank';
        node.properties!.rel = ['noopener'];
      }
    });
  };
}

// ── diagrams ────────────────────────────────────────────────────────────────
//
// On GitHub every diagram is a <picture> around a GIF, with the static PNG for readers who asked for less
// motion. The site does better on both counts: the still picture comes as AVIF or WebP in the width the
// screen needs, with a 48-pixel placeholder from the manifest painted in the first frame, and the
// animation is a short video that only loads once the picture scrolls into view, can be paused, and
// does not start at all with reduced motion. Both themes are in the page; the stylesheet shows one.
//
// The markup is complete without JavaScript (a still picture with its alt text); components/MediaPlayer
// adds the video and the pause button.

const SIZES = '(max-width: 820px) 100vw, 780px';

function el(tagName: string, properties: Element['properties'], children: ElementContent[] = []): Element {
  return { type: 'element', tagName, properties, children };
}

function variant(name: string, theme: 'light' | 'dark', alt: string, eager: boolean): Element | null {
  const file = `${name}-${theme}.png`;
  const entry = IMAGE_MANIFEST[file];
  if (!entry) return null;
  const stem = `${BASE}/assets/img/${name}-${theme}`;
  const srcset = (ext: string) => entry.widths.map((w) => `${stem}-${w}.${ext} ${w}w`).join(', ');
  const video = `${BASE}/assets/video/${name}-${theme}`;
  return el(
    'div',
    {
      className: ['media-variant', `media-${theme}`],
      style: `aspect-ratio:${entry.w}/${entry.h};background-image:url(${entry.lqip})`,
    },
    [
      el('picture', {}, [
        el('source', { type: 'image/avif', srcSet: srcset('avif'), sizes: SIZES }),
        el('source', { type: 'image/webp', srcSet: srcset('webp'), sizes: SIZES }),
        el('img', {
          src: `${stem}-${Math.min(...entry.widths)}.webp`,
          alt,
          width: entry.w,
          height: entry.h,
          decoding: 'async',
          ...(eager ? { fetchPriority: 'high' } : { loading: 'lazy' }),
        }),
      ]),
      el('video', {
        className: ['media-video'],
        muted: true,
        loop: true,
        playsInline: true,
        preload: 'none',
        ariaHidden: 'true',
        tabIndex: -1,
        dataMp4: `${video}.mp4`,
      }),
    ],
  );
}

export function diagramFigure(name: string, alt: string, eager: boolean): Element | null {
  const light = variant(name, 'light', alt, eager);
  const dark = variant(name, 'dark', alt, false);
  if (!light || !dark) return null;
  return el('figure', { className: ['media'], dataMedia: name }, [
    light,
    dark,
    el('button', { type: 'button', className: ['media-toggle'], hidden: true }, []),
  ]);
}

const GIF = /(?:^|\/)images\/([a-z0-9-]+)\.gif$/;

function rehypeDiagrams() {
  return (tree: HastRoot) => {
    let seen = 0;
    visit(tree, 'element', (node: Element, index, parent) => {
      if (!parent || typeof index !== 'number') return;
      // <p align="center"><picture>…<img src="images/x.gif" alt="…"></picture></p>
      if (node.tagName !== 'p' && node.tagName !== 'picture') return;
      let img: Element | undefined;
      visit(node, 'element', (child: Element) => {
        if (child.tagName === 'img' && GIF.test(String(child.properties?.src ?? ''))) img ??= child;
      });
      if (!img) return;
      const name = GIF.exec(String(img.properties!.src))![1]!;
      const figure = diagramFigure(name, String(img.properties?.alt ?? ''), seen++ === 0);
      if (!figure) return;
      parent.children[index] = figure;
      return SKIP;
    });
  };
}

// ── code ────────────────────────────────────────────────────────────────────
//
// Shiki at build time, both themes at once: every token carries a light and a dark colour as CSS
// variables, so switching the theme needs no second copy of a snippet. Nothing about it reaches the browser.

let highlighter: Highlighter | undefined;
const LANGS = ['java', 'kotlin', 'xml', 'properties', 'sh', 'bash', 'json', 'yaml', 'python', 'hcl'];

async function getHighlighter(): Promise<Highlighter> {
  highlighter ??= await createHighlighter({ themes: ['github-light', 'github-dark'], langs: LANGS });
  return highlighter;
}

function rehypeShiki(hl: Highlighter) {
  return (tree: HastRoot) => {
    visit(tree, 'element', (node: Element, index, parent) => {
      if (node.tagName !== 'pre' || !parent || typeof index !== 'number') return;
      const code = node.children[0];
      if (code?.type !== 'element' || code.tagName !== 'code') return;
      const className = (code.properties?.className ?? []) as string[];
      const lang = className.map((c) => c.replace(/^language-/, '')).find((c) => LANGS.includes(c));
      const text = (code.children[0] as HastText | undefined)?.value ?? '';
      const html = hl.codeToHtml(text.replace(/\n$/, ''), {
        lang: lang ?? 'text',
        themes: { light: 'github-light', dark: 'github-dark' },
        defaultColor: false,
      });
      parent.children[index] = { type: 'raw', value: html } as unknown as Element;
    });
  };
}

// ── headings ────────────────────────────────────────────────────────────────

function collect(tree: HastRoot, headings: Heading[], title: { value: string }) {
  visit(tree, 'element', (node: Element) => {
    if (!/^h[123]$/.test(node.tagName)) return;
    let text = '';
    visit(node, 'text', (t: HastText) => {
      text += t.value;
    });
    text = text.replace(/#$/, '').trim();
    if (node.tagName === 'h1') {
      title.value ||= text;
      return;
    }
    const id = String(node.properties?.id ?? '');
    if (id) headings.push({ id, text, depth: Number(node.tagName.slice(1)) });
  });
}

/** Renders a page. `from` is the repository file it came from, for resolving its relative links. */
export async function renderMarkdown(source: string, from: string): Promise<RenderedPage> {
  const headings: Heading[] = [];
  const title = { value: '' };
  const hl = await getHighlighter();
  const file = await unified()
    .use(remarkParse)
    .use(remarkGfm)
    .use(remarkRehype, { allowDangerousHtml: true })
    .use(rehypeRaw)
    .use(rehypeSlug)
    .use(rehypeAutolinkHeadings, {
      behavior: 'append',
      properties: { className: ['headerlink'], ariaHidden: 'true', tabIndex: -1 },
      content: { type: 'text', value: '#' },
    })
    .use(() => rehypeLinks(from))
    .use(rehypeDiagrams)
    .use(() => (tree: HastRoot) => rehypeShiki(hl)(tree))
    .use(() => (tree: HastRoot) => collect(tree, headings, title))
    .use(rehypeStringify, { allowDangerousHtml: true })
    .process(source);
  return { html: String(file), title: title.value, headings };
}
