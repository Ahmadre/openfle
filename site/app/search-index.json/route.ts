import { NAV, pageUrl } from '@/lib/content';
import { renderMarkdown } from '@/lib/markdown';
import { readPage } from '@/lib/source';

/** The ⌘K index: one entry per page, built through the same pipeline as the pages, so it matches what a
 *  reader sees. `force-static` makes the export write it to out/search-index.json. */
export const dynamic = 'force-static';

const ENTITIES: Record<string, string> = { amp: '&', lt: '<', gt: '>', quot: '"', apos: "'", nbsp: ' ' };

function plainText(html: string): string {
  return html
    .replace(/<a[^>]*class="[^"]*headerlink[^"]*"[^>]*>.*?<\/a>/g, '')
    .replace(/<[^>]+>/g, ' ')
    .replace(/&(?:#(\d+)|#[xX]([0-9a-fA-F]+)|([a-zA-Z]+));/g, (m, dec, hex, name) => {
      if (dec) return String.fromCodePoint(Number(dec));
      if (hex) return String.fromCodePoint(parseInt(hex, 16));
      return ENTITIES[name!] ?? m;
    })
    .replace(/\s+/g, ' ')
    .trim();
}

export async function GET() {
  const index: Array<Record<string, string>> = [];
  for (const group of NAV) {
    for (const page of group.pages) {
      const { file, source } = readPage(page.slug);
      const { html, title } = await renderMarkdown(source, file);
      const text = plainText(html);
      index.push({
        title: title || page.title,
        group: group.label,
        url: pageUrl(page.slug),
        text: text.slice(0, 4000),
        desc: text.slice(0, 200),
      });
    }
  }
  return Response.json(index);
}
