/** @type {import('next').NextConfig} */
const nextConfig = {
  // GitHub Pages serves files, not a Node server, so the whole site is pre-rendered to `out/`.
  output: 'export',

  // A project page lives under /openfle/ on ahmadre.github.io. Next adds this to its own links and
  // assets; HTML from the Markdown pipeline gets it from lib/site.ts.
  basePath: '/openfle',

  // next/image's optimizer needs a server. The pictures are pre-encoded by tools/optimize_images.py
  // instead, and the Markdown pipeline emits its own <picture> with the placeholder from its manifest.
  images: { unoptimized: true },

  // Pages has no rewrite layer, so every route is a directory with an index.html.
  trailingSlash: true,

  // `next dev` otherwise writes AGENTS.md and CLAUDE.md into the folder on every start.
  agentRules: false,
};

export default nextConfig;
