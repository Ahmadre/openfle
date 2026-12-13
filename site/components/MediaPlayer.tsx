'use client';

import { useEffect } from 'react';

import { ICONS } from '@/lib/icons';

/** Brings the diagrams of the current page to life.
 *
 * The page arrives with a still picture per diagram and theme (see lib/markdown.ts). This adds the
 * animation: the video of the theme on screen is loaded only when the diagram scrolls into view, starts
 * muted and looping, and pauses again when it leaves. A button pauses and resumes it. With reduced motion
 * nothing starts by itself; the button is there to play it on request.
 */
export function MediaPlayer({ deps }: { deps: string }) {
  useEffect(() => {
    const reduce = matchMedia('(prefers-reduced-motion: reduce)').matches;
    const figures = Array.from(document.querySelectorAll<HTMLElement>('figure.media'));
    const state = new Map<HTMLElement, { want: boolean; visible: boolean }>();

    const activeVideo = (fig: HTMLElement) =>
      Array.from(fig.querySelectorAll<HTMLElement>('.media-variant'))
        .find((v) => v.offsetParent !== null)
        ?.querySelector<HTMLVideoElement>('video') ?? null;

    function load(video: HTMLVideoElement) {
      if (video.childElementCount) return;
      const source = document.createElement('source');
      source.src = video.dataset.mp4!;
      source.type = 'video/mp4';
      video.append(source);
      video.load();
    }

    function render(fig: HTMLElement) {
      const s = state.get(fig)!;
      const button = fig.querySelector<HTMLButtonElement>('.media-toggle')!;
      const label = s.want ? 'Pause animation' : 'Play animation';
      button.setAttribute('aria-label', label);
      button.title = label;
      button.innerHTML = `<svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">${ICONS[s.want ? 'pause' : 'play']}</svg>`;
    }

    function sync(fig: HTMLElement) {
      const s = state.get(fig)!;
      for (const v of fig.querySelectorAll<HTMLVideoElement>('video')) {
        const active = v === activeVideo(fig);
        if (active && s.want && s.visible) {
          load(v);
          v.play()
            .then(() => v.parentElement!.classList.add('playing'))
            .catch(() => {
              /* autoplay refused (power saving): the still picture stays, the button can start it */
              s.want = false;
              render(fig);
            });
        } else if (!v.paused) {
          v.pause();
        }
      }
    }

    const io = new IntersectionObserver(
      (entries) => {
        for (const e of entries) {
          const fig = e.target as HTMLElement;
          state.get(fig)!.visible = e.isIntersecting;
          sync(fig);
        }
      },
      { rootMargin: '200px 0px' },
    );

    const cleanups: Array<() => void> = [];
    for (const fig of figures) {
      state.set(fig, { want: !reduce, visible: false });
      const button = fig.querySelector<HTMLButtonElement>('.media-toggle')!;
      const onClick = () => {
        const s = state.get(fig)!;
        s.want = !s.want;
        render(fig);
        sync(fig);
      };
      button.addEventListener('click', onClick);
      button.hidden = false;
      render(fig);
      io.observe(fig);
      cleanups.push(() => button.removeEventListener('click', onClick));
    }

    // A theme switch shows the other variant: start that one, stop the hidden one.
    const themes = new MutationObserver(() => figures.forEach(sync));
    themes.observe(document.documentElement, { attributes: true, attributeFilter: ['data-theme'] });

    return () => {
      io.disconnect();
      themes.disconnect();
      cleanups.forEach((c) => c());
    };
  }, [deps]);

  return null;
}
