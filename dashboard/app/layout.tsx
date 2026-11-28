import type { Metadata } from 'next';
import { IBM_Plex_Sans, IBM_Plex_Mono } from 'next/font/google';
import './globals.css';

const sans = IBM_Plex_Sans({ subsets: ['latin'], weight: ['400', '500', '600'], variable: '--sans' });
const mono = IBM_Plex_Mono({ subsets: ['latin'], weight: ['400'], variable: '--mono' });

export const metadata: Metadata = { title: 'Command & Alert Hub', manifest: '/manifest.webmanifest' };
export const viewport = { themeColor: '#0f6e78' };

export default function RootLayout({ children }: { children: React.ReactNode }) {
  return (
    <html lang="en">
      <body className={`${sans.variable} ${mono.variable}`}>{children}</body>
    </html>
  );
}
