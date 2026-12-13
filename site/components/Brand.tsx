import Link from 'next/link';

import { BASE } from '@/lib/content';

/** The logo: the honeycomb mark in the theme's colours and the wordmark "Open" plus honey "FLE".
 *  The mark is decorative here; the wordmark is the link's name. */
export function Brand({ suffix }: { suffix?: string }) {
  return (
    <Link className="brand" href="/">
      <span className="brand-mark" aria-hidden="true">
        <img className="mark-light" src={`${BASE}/logo/openfle-mark-light.svg`} alt="" width={34} height={34} />
        <img className="mark-dark" src={`${BASE}/logo/openfle-mark-dark.svg`} alt="" width={34} height={34} />
      </span>
      <span className="brand-name">
        Open<span className="fle">FLE</span>
        {suffix ? <em>{suffix}</em> : null}
      </span>
    </Link>
  );
}
