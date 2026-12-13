# Documentation site

The site at https://ahmadre.github.io/openfle/, built with Next.js as a static export. Its pages are the
repository's own Markdown: `docs/*.md`, `README.md`, `CHANGELOG.md` and `SECURITY.md`. Change those, not
anything in here, to change what a page says. `lib/content.ts` decides which file becomes which page.

```sh
npm ci
npm run dev     # http://localhost:3000/openfle/
npm run build   # writes out/
```

`.github/workflows/pages.yml` builds and publishes the site on every push to `main` that touches it.

## Pictures and animations

The diagrams come from `docs/images/src/diagrams.py`. The site does not use the GIFs from the README: it
shows each diagram as a still picture in AVIF or WebP with a 48-pixel placeholder in the HTML, and plays
a short MP4 over it once the diagram is on screen. Both are committed, so the deploy needs neither Python
nor ffmpeg. After a diagram changed:

```sh
python3 ../docs/images/src/diagrams.py ../docs/images --video-dir=assets/video   # PNGs, GIF and videos
python3 tools/optimize_images.py                                                  # needs Pillow
```
