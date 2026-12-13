import fs from 'node:fs';
import path from 'node:path';

export interface ImageEntry {
  w: number;
  h: number;
  widths: number[];
  lqip: string;
}

/** What tools/optimize_images.py wrote, keyed by the PNG's file name in docs/images. Server-only. */
export const IMAGE_MANIFEST: Record<string, ImageEntry> = JSON.parse(
  fs.readFileSync(path.join(process.cwd(), 'assets', 'img', 'manifest.json'), 'utf8'),
);
