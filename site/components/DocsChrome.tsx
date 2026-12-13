'use client';

import Link from 'next/link';
import { usePathname } from 'next/navigation';
import { useCallback, useEffect, useState } from 'react';

import { EXTERNAL, NAV, SITE, pageUrl } from '@/lib/content';
import { Icon } from '@/lib/icons';

import { Brand } from './Brand';
import { SearchPalette } from './SearchPalette';
import { ThemeToggle } from './ThemeToggle';

/** The frame around a documentation page: top bar, sidebar, search. One component, because the burger
 *  opens the sidebar, ⌘K opens the palette and following a link closes both. */
export function DocsChrome({ version, children }: { version: string; children: React.ReactNode }) {
  const path = usePathname();
  const [navOpen, setNavOpen] = useState(false);
  const [searchOpen, setSearchOpen] = useState(false);

  useEffect(() => setNavOpen(false), [path]);
  const openSearch = useCallback(() => setSearchOpen(true), []);

  useEffect(() => {
    function onKey(e: KeyboardEvent) {
      const typing =
        document.activeElement instanceof HTMLElement &&
        ['INPUT', 'TEXTAREA'].includes(document.activeElement.tagName);
      if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === 'k') {
        e.preventDefault();
        setSearchOpen((v) => !v);
      } else if (e.key === 'Escape') {
        setSearchOpen(false);
        setNavOpen(false);
      } else if (e.key === '/' && !typing) {
        e.preventDefault();
        setSearchOpen(true);
      }
    }
    document.addEventListener('keydown', onKey);
    return () => document.removeEventListener('keydown', onKey);
  }, []);

  return (
    <>
      <header className="topbar">
        <div className="topbar-inner glass">
          <button
            className="icon-btn menu-toggle"
            onClick={() => setNavOpen((v) => !v)}
            aria-label="Menu"
            aria-expanded={navOpen}
          >
            <Icon name="menu" />
          </button>
          <Brand suffix="docs" />
          <button className="search-trigger" onClick={openSearch} aria-label="Search the documentation">
            <Icon name="search" />
            <span>Search</span>
            <kbd>⌘K</kbd>
          </button>
          <div className="topbar-actions">
            <span className="ver-pill" title="Latest release on Maven Central">
              {version}
            </span>
            <ThemeToggle label="Switch between light and dark" />
            <a className="icon-btn" href={SITE.repo} target="_blank" rel="noopener" aria-label="OpenFLE on GitHub">
              <Icon name="github" />
            </a>
          </div>
        </div>
      </header>

      <div className="layout">
        <aside className={`sidebar${navOpen ? ' open' : ''}`}>
          <div className="sidebar-inner glass">
            <nav className="nav-tree" aria-label="Documentation">
              {NAV.map((group) => (
                <div className="nav-group" key={group.id}>
                  <div className="nav-group-label">
                    <Icon name={group.icon} className="nav-group-icon" />
                    <span>{group.label}</span>
                  </div>
                  <ul className="nav-links">
                    {group.pages.map((p) => {
                      const href = pageUrl(p.slug);
                      const active = path === href || `${path}/` === href;
                      return (
                        <li key={p.slug}>
                          <Link
                            className={`nav-link${active ? ' active' : ''}`}
                            aria-current={active ? 'page' : undefined}
                            href={href}
                          >
                            {p.title}
                          </Link>
                        </li>
                      );
                    })}
                  </ul>
                </div>
              ))}
              <div className="nav-group">
                <div className="nav-group-label">
                  <Icon name="external" className="nav-group-icon" />
                  <span>Elsewhere</span>
                </div>
                <ul className="nav-links">
                  {EXTERNAL.map((l) => (
                    <li key={l.href}>
                      <a className="nav-link" href={l.href} target="_blank" rel="noopener">
                        {l.label}
                      </a>
                    </li>
                  ))}
                </ul>
              </div>
            </nav>
          </div>
        </aside>
        <div className={`sidebar-scrim${navOpen ? ' open' : ''}`} onClick={() => setNavOpen(false)} />
        {children}
      </div>

      <SearchPalette open={searchOpen} onClose={() => setSearchOpen(false)} />
    </>
  );
}
