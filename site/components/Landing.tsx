import Link from 'next/link';

import { CodeCopy } from '@/components/CodeCopy';
import { MediaPlayer } from '@/components/MediaPlayer';
import { ThemeToggle } from '@/components/ThemeToggle';
import { BASE, SITE } from '@/lib/content';
import { Icon } from '@/lib/icons';
import { renderMarkdown } from '@/lib/markdown';
import { readRepoFile } from '@/lib/source';

import { Brand } from './Brand';

const FEATURES = [
  {
    icon: 'tag',
    title: 'One annotation',
    text: '@EncryptedField on a field is the only change to your code. Reading gives back the plain value; the database stores binary.',
  },
  {
    icon: 'key',
    title: 'Two key levels',
    text: 'A master key outside the database wraps the data keys in openfle_keys. Both can be rotated while the application runs.',
  },
  {
    icon: 'lock',
    title: 'XAES-256-GCM',
    text: 'Authenticated encryption with 256-bit keys and random 192-bit nonces. Every value is bound to its field name.',
  },
  {
    icon: 'database',
    title: 'Any MongoDB edition',
    text: 'Community included. No libmongocrypt, no native library, no extra process next to the database.',
  },
  {
    icon: 'refresh',
    title: 'Migration built in',
    text: 'Plaintext and values from an earlier scheme of your own are encrypted in place, in batches. A run can be repeated and resumed.',
  },
  {
    icon: 'shield',
    title: 'Checked at startup',
    text: 'The application refuses to start if an annotated field would not be encrypted or a key it needs is missing.',
  },
];

function quickStart(version: string): string {
  return `\`\`\`kotlin
// build.gradle.kts
implementation("com.ahmadre.openfle:openfle-spring-boot-starter:${version}")
\`\`\`

\`\`\`java
@Document("customers")
public record Customer(@Id String id, String name, @EncryptedField("customer.email") String email) {
}
\`\`\`

\`\`\`properties
openfle.master-keys[0].id=2026-12
openfle.master-keys[0].value=\${OPENFLE_MASTER_KEY}
\`\`\`
`;
}

/** The diagram the README opens with, with the README's own alt text. */
function heroDiagram(): string {
  const readme = readRepoFile('README.md');
  const m = /<p align="center">\s*<picture>[\s\S]*?images\/write-and-read\.gif"[\s\S]*?<\/picture>\s*<\/p>/.exec(readme);
  if (!m) throw new Error('README.md lost its write-and-read picture');
  return m[0];
}

export async function Landing({ version }: { version: string }) {
  const code = await renderMarkdown(quickStart(version), 'README.md');
  const diagram = await renderMarkdown(heroDiagram(), 'README.md');

  return (
    <>
      <header className="topbar">
        <div className="topbar-inner glass">
          <Brand />
          <nav className="landing-nav" aria-label="Site">
            <Link href="/introduction/">Documentation</Link>
            <Link href="/getting-started/">Getting started</Link>
            <a href={SITE.javadoc} target="_blank" rel="noopener">
              Javadoc
            </a>
          </nav>
          <div className="topbar-actions">
            <ThemeToggle label="Switch between light and dark" />
            <a className="icon-btn" href={SITE.repo} target="_blank" rel="noopener" aria-label="OpenFLE on GitHub">
              <Icon name="github" />
            </a>
          </div>
        </div>
      </header>

      <main className="landing-main">
        <section className="hero">
          <div className="hero-mark" aria-hidden="true">
            <img className="mark-light" src={`${BASE}/logo/openfle-mark-light.svg`} alt="" width={120} height={120} />
            <img className="mark-dark" src={`${BASE}/logo/openfle-mark-dark.svg`} alt="" width={120} height={120} />
          </div>
          <a className="hero-eyebrow glass" href={SITE.central} target="_blank" rel="noopener">
            {version} on Maven Central · MIT
          </a>
          <h1 className="hero-title">
            <span>Field-level encryption</span>
            <span className="hero-accent">for Spring Data MongoDB</span>
          </h1>
          <p className="hero-sub">
            Mark a field with an annotation. OpenFLE encrypts it before Spring Data writes it and decrypts it
            when it reads, on every MongoDB edition and without a native library.
          </p>
          <div className="hero-cta">
            <Link className="btn btn-primary" href="/getting-started/">
              Get started
            </Link>
            <Link className="btn btn-ghost glass" href="/introduction/">
              What is OpenFLE?
            </Link>
          </div>
        </section>

        <section className="hero-diagram prose" aria-label="How a value is written and read">
          <div dangerouslySetInnerHTML={{ __html: diagram.html }} />
        </section>

        <section className="section">
          <div className="section-head">
            <h2>What it does</h2>
            <p>Everything is in the library. Your entities, repositories and queries stay as they are.</p>
          </div>
          <div className="feat-grid">
            {FEATURES.map((f) => (
              <div className="feat-card glass" key={f.title}>
                <span className="feat-icon" aria-hidden="true">
                  <Icon name={f.icon} />
                </span>
                <h3>{f.title}</h3>
                <p>{f.text}</p>
              </div>
            ))}
          </div>
        </section>

        <section className="section">
          <div className="host-split glass">
            <div className="host-copy">
              <h2>Three steps</h2>
              <p>
                Add the starter, mark the field, configure a master key: standard Base64 of 32 random bytes, for
                example from <code>openssl rand -base64 32</code>. Nothing else is needed.
              </p>
              <Link className="btn btn-primary" href="/getting-started/">
                Read the guide
              </Link>
            </div>
            <div className="host-code prose" dangerouslySetInnerHTML={{ __html: code.html }} />
          </div>
        </section>
      </main>

      <footer className="landing-footer">
        <span>© {new Date().getFullYear()} Rebar Ahmad · MIT</span>
        <div>
          <Link href="/changelog/">Changelog</Link>
          <Link href="/security/">Security policy</Link>
          <a href={SITE.repo} target="_blank" rel="noopener">
            GitHub
          </a>
        </div>
      </footer>
      <CodeCopy deps="home" copy="Copy" copied="Copied" />
      <MediaPlayer deps="home" />
    </>
  );
}
