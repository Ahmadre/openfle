import type { MetadataRoute } from 'next';

import { PAGES, SITE, pageUrl } from '@/lib/content';

export const dynamic = 'force-static';

export default function sitemap(): MetadataRoute.Sitemap {
  const now = new Date();
  return [
    { url: `${SITE.baseUrl}/`, lastModified: now },
    ...PAGES.map((p) => ({ url: `${SITE.baseUrl}${pageUrl(p.slug)}`, lastModified: now })),
  ];
}
