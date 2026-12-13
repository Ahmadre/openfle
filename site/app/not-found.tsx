import Link from 'next/link';

export const metadata = { title: 'Not found · OpenFLE' };

export default function NotFound() {
  return (
    <main className="notfound">
      <div>
        <h1>404</h1>
        <p>This page does not exist.</p>
        <p>
          <Link href="/">OpenFLE</Link> · <Link href="/introduction/">Documentation</Link>
        </p>
      </div>
    </main>
  );
}
