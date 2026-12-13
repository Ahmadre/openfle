import Link from 'next/link';

import { Article } from '@/components/Article';
import { CodeCopy } from '@/components/CodeCopy';
import { MediaPlayer } from '@/components/MediaPlayer';
import { Toc } from '@/components/Toc';
import { SITE, groupOf, neighbours, pageOf, pageUrl } from '@/lib/content';
import { Icon } from '@/lib/icons';
import { renderMarkdown } from '@/lib/markdown';
import { readPage } from '@/lib/source';

/** One documentation page: breadcrumb, article, previous/next, footer and the "on this page" rail. */
export async function DocPage({ slug }: { slug: string }) {
  const { file, source } = readPage(slug);
  const { html, headings } = await renderMarkdown(source, file);
  const { prev, next } = neighbours(slug);

  return (
    <main className="content">
      <article className="prose">
        <div className="breadcrumb">
          <Link href="/">{SITE.name}</Link>
          <span aria-hidden="true">/</span>
          <span>{groupOf(slug)?.label}</span>
        </div>
        <div className="page-actions">
          <a className="edit-link" href={`${SITE.repo}/blob/main/${file}`} target="_blank" rel="noopener">
            View this page on GitHub
          </a>
        </div>
        <Article html={html} />
        <nav className="page-nav" aria-label="Previous and next page">
          {prev ? (
            <Link className="page-nav-card prev" href={pageUrl(prev.slug)}>
              <Icon name="arrow-left" />
              <span>
                <em>Previous</em>
                <strong>{prev.title}</strong>
              </span>
            </Link>
          ) : (
            <span />
          )}
          {next ? (
            <Link className="page-nav-card next" href={pageUrl(next.slug)}>
              <span>
                <em>Next</em>
                <strong>{next.title}</strong>
              </span>
              <Icon name="arrow-right" />
            </Link>
          ) : null}
        </nav>
        <footer className="page-footer">
          <span>© {new Date().getFullYear()} Rebar Ahmad · MIT</span>
          <a href={SITE.repo} target="_blank" rel="noopener">
            GitHub
          </a>
        </footer>
      </article>
      <Toc headings={headings} title="On this page" />
      <CodeCopy deps={slug} copy="Copy" copied="Copied" />
      <MediaPlayer deps={slug} />
    </main>
  );
}

export async function docMetadata(slug: string) {
  const page = pageOf(slug)!;
  const { file, source } = readPage(slug);
  const { title } = await renderMarkdown(source, file);
  return {
    title: `${title || page.title} · OpenFLE`,
    description: SITE.description,
    alternates: { canonical: pageUrl(slug) },
    openGraph: { type: 'article' as const, siteName: 'OpenFLE', title: title || page.title, url: pageUrl(slug) },
  };
}
