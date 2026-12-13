import type { Metadata } from 'next';

import { Landing } from '@/components/Landing';
import { SITE } from '@/lib/content';
import { releasedVersion } from '@/lib/source';

export const metadata: Metadata = {
  alternates: { canonical: '/' },
  openGraph: { type: 'website', title: `${SITE.name}: ${SITE.tagline}`, description: SITE.description, url: '/' },
};

export default async function Home() {
  return <Landing version={releasedVersion()} />;
}
