/** The site's structure. Shared by server and client components, so nothing here touches the filesystem
 *  (that is lib/source.ts). */

/** Next adds the base path to its own links; HTML from the Markdown pipeline and fetches need it written out. */
export const BASE = '/openfle';

export const SITE = {
  name: 'OpenFLE',
  tagline: 'Field-level encryption for Spring Data MongoDB',
  description:
    'OpenFLE encrypts single fields of your documents before Spring Data MongoDB writes them and decrypts them when it reads. Two key levels, rotation while the application runs, XAES-256-GCM, any MongoDB edition.',
  baseUrl: 'https://ahmadre.github.io/openfle',
  repo: 'https://github.com/Ahmadre/openfle',
  central: 'https://central.sonatype.com/namespace/com.ahmadre.openfle',
  javadoc: 'https://javadoc.io/doc/com.ahmadre.openfle',
} as const;

export interface NavPage {
  slug: string;
  title: string;
  /** The repository file the page is read from. */
  file: string;
}

export interface NavGroup {
  id: string;
  label: string;
  icon: string;
  pages: NavPage[];
}

export const NAV: NavGroup[] = [
  {
    id: 'overview',
    label: 'Overview',
    icon: 'compass',
    pages: [
      { slug: 'introduction', title: 'What is OpenFLE?', file: 'README.md' },
      { slug: 'comparison', title: 'Comparison', file: 'docs/comparison.md' },
    ],
  },
  {
    id: 'guide',
    label: 'Guide',
    icon: 'rocket',
    pages: [
      { slug: 'getting-started', title: 'Getting started', file: 'docs/getting-started.md' },
      { slug: 'key-management', title: 'Key management', file: 'docs/key-management.md' },
      { slug: 'migration', title: 'Migration', file: 'docs/migration.md' },
      { slug: 'queryable-encryption', title: 'Queryable fields', file: 'docs/queryable-encryption.md' },
    ],
  },
  {
    id: 'reference',
    label: 'Reference',
    icon: 'book',
    pages: [
      { slug: 'format-1', title: 'Value format 1', file: 'docs/format-1.md' },
      { slug: 'threat-model', title: 'Threat model', file: 'docs/threat-model.md' },
    ],
  },
  {
    id: 'project',
    label: 'Project',
    icon: 'shield',
    pages: [
      { slug: 'changelog', title: 'Changelog', file: 'CHANGELOG.md' },
      { slug: 'security', title: 'Security policy', file: 'SECURITY.md' },
    ],
  },
];

/** Links in the sidebar that leave the site. */
export const EXTERNAL = [
  { label: 'API reference (Javadoc)', href: SITE.javadoc },
  { label: 'Maven Central', href: SITE.central },
];

/** Every page, in sidebar order, which is also the previous/next order. */
export const PAGES: NavPage[] = NAV.flatMap((g) => g.pages);

export function pageUrl(slug: string): string {
  return `/${slug}/`;
}

export function groupOf(slug: string): NavGroup | undefined {
  return NAV.find((g) => g.pages.some((p) => p.slug === slug));
}

export function neighbours(slug: string): { prev?: NavPage; next?: NavPage } {
  const i = PAGES.findIndex((p) => p.slug === slug);
  return i < 0 ? {} : { prev: PAGES[i - 1], next: PAGES[i + 1] };
}

export function pageOf(slug: string): NavPage | undefined {
  return PAGES.find((p) => p.slug === slug);
}

/** The page a repository file is shown on, if the site has one. */
export function pageForFile(file: string): NavPage | undefined {
  return PAGES.find((p) => p.file === file);
}
