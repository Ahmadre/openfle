import { DocPage, docMetadata } from '@/components/DocPage';
import { PAGES } from '@/lib/content';

export function generateStaticParams() {
  return PAGES.map((p) => ({ slug: p.slug }));
}

export const dynamicParams = false;

export async function generateMetadata({ params }: { params: Promise<{ slug: string }> }) {
  const { slug } = await params;
  return docMetadata(slug);
}

export default async function DocRoute({ params }: { params: Promise<{ slug: string }> }) {
  const { slug } = await params;
  return <DocPage slug={slug} />;
}
