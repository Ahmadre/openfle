import { DocsChrome } from '@/components/DocsChrome';
import { releasedVersion } from '@/lib/source';

export default function DocsLayout({ children }: { children: React.ReactNode }) {
  return <DocsChrome version={releasedVersion()}>{children}</DocsChrome>;
}
