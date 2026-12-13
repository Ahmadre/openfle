'use client';

import { useRouter } from 'next/navigation';

import { BASE } from '@/lib/content';

/** The rendered page body, with its links to other pages routed client-side.
 *
 * The body is HTML from the Markdown pipeline, so its links are plain anchors that already carry the base
 * path. One delegated click handler turns the ones into this site into the same client transition the
 * sidebar makes; modified clicks, new tabs and external links stay with the browser.
 */
export function Article({ html }: { html: string }) {
  const router = useRouter();
  return (
    <div
      onClick={(e) => {
        if (e.defaultPrevented || e.button !== 0) return;
        if (e.metaKey || e.ctrlKey || e.shiftKey || e.altKey) return;
        const a = (e.target as HTMLElement).closest('a');
        if (!a || a.target === '_blank' || a.hasAttribute('download')) return;
        const href = a.getAttribute('href');
        if (!href?.startsWith(`${BASE}/`)) return;
        e.preventDefault();
        router.push(href.slice(BASE.length));
      }}
      dangerouslySetInnerHTML={{ __html: html }}
    />
  );
}
