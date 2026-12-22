import React from "react";

/**
 * Brand mark and navigation icon set.
 *
 * The logo is a geometric "A" whose apex acts as an upward arrow, set on a blue-to-teal
 * squircle with a small signal dot. Navigation icons share one 24px stroke grid so the
 * sidebar reads as a single system instead of mixed Unicode glyphs.
 */
export const BrandMark: React.FC<{ className?: string }> = ({ className }) => (
  <span className={`brand-mark${className ? ` ${className}` : ""}`} aria-hidden="true">
    <svg viewBox="0 0 48 48" fill="none" xmlns="http://www.w3.org/2000/svg" focusable="false">
      <defs>
        <linearGradient id="afs-brand-bg" x1="7" y1="2" x2="41" y2="46" gradientUnits="userSpaceOnUse">
          <stop stopColor="#3B82F6" />
          <stop offset="0.52" stopColor="#2563EB" />
          <stop offset="1" stopColor="#0E7490" />
        </linearGradient>
        <linearGradient id="afs-brand-shine" x1="24" y1="2" x2="24" y2="32" gradientUnits="userSpaceOnUse">
          <stop stopColor="#FFFFFF" stopOpacity="0.30" />
          <stop offset="1" stopColor="#FFFFFF" stopOpacity="0" />
        </linearGradient>
      </defs>
      <rect x="2" y="2" width="44" height="44" rx="13" fill="url(#afs-brand-bg)" />
      <rect x="2" y="2" width="44" height="44" rx="13" fill="url(#afs-brand-shine)" />
      <rect x="2.75" y="2.75" width="42.5" height="42.5" rx="12.25" stroke="#FFFFFF" strokeOpacity="0.26" strokeWidth="1.5" />
      <path d="M13.4 33.4L24 12.6L34.6 33.4" stroke="#FFFFFF" strokeWidth="4.3" strokeLinecap="round" strokeLinejoin="round" />
      <path d="M18.2 26.1H29.8" stroke="#FFFFFF" strokeWidth="4.3" strokeLinecap="round" />
      <circle cx="36.4" cy="13.2" r="2.7" fill="#5EEAD4" />
    </svg>
  </span>
);

const NAV_PATHS: Record<string, React.ReactNode> = {
  overview: (
    <>
      <rect x="3.5" y="3.5" width="7.2" height="7.2" rx="2" />
      <rect x="13.3" y="3.5" width="7.2" height="7.2" rx="2" />
      <rect x="3.5" y="13.3" width="7.2" height="7.2" rx="2" />
      <rect x="13.3" y="13.3" width="7.2" height="7.2" rx="2" />
    </>
  ),
  campaigns: (
    <>
      <path d="M4.5 9.8v4.4a1 1 0 0 0 1 1h2.2l5.6 4V4.8l-5.6 4H5.5a1 1 0 0 0-1 1z" />
      <path d="M16.4 8.4a5.2 5.2 0 0 1 0 7.2" />
      <path d="M19.2 5.6a9 9 0 0 1 0 12.8" />
    </>
  ),
  reports: (
    <>
      <path d="M3.5 20.5h17" />
      <path d="M6.5 20.5v-6.2" />
      <path d="M12 20.5V4.8" />
      <path d="M17.5 20.5v-9.4" />
    </>
  ),
  rules: (
    <>
      <path d="M4 6.5h9.2" />
      <circle cx="16.2" cy="6.5" r="2.5" />
      <path d="M20 12H10.8" />
      <circle cx="7.8" cy="12" r="2.5" />
      <path d="M4 17.5h5.2" />
      <circle cx="12.2" cy="17.5" r="2.5" />
    </>
  ),
  agent: (
    <>
      <path d="M11 3.2l1.85 5.05L17.9 10l-5.05 1.85L11 16.9l-1.85-5.05L4.1 10l5.05-1.75z" />
      <path d="M18.4 14.8l.8 2 2 .8-2 .8-.8 2-.8-2-2-.8 2-.8z" />
    </>
  ),
  ai: (
    <>
      <rect x="6.2" y="6.2" width="11.6" height="11.6" rx="2.6" />
      <rect x="9.6" y="9.6" width="4.8" height="4.8" rx="1" />
      <path d="M9.4 3v3.2M14.6 3v3.2M9.4 17.8V21M14.6 17.8V21M3 9.4h3.2M3 14.6h3.2M17.8 9.4H21M17.8 14.6H21" />
    </>
  ),
  content: (
    <>
      <path d="M6.5 3.2h7.2l4 4v13.6H6.5z" />
      <path d="M13.7 3.2v4h4" />
      <path d="M9.5 12h5.6M9.5 16h5.6" />
    </>
  ),
  accounts: (
    <>
      <circle cx="9.2" cy="8" r="3.3" />
      <path d="M3.6 20c.6-3.5 2.9-5.4 5.6-5.4s5 1.9 5.6 5.4" />
      <path d="M16 5.2a3.1 3.1 0 0 1 0 5.7" />
      <path d="M17.2 15.1c2 .6 3.2 2.4 3.6 4.9" />
    </>
  ),
  vault: (
    <>
      <circle cx="8" cy="12" r="4" />
      <path d="M12 12h8.4" />
      <path d="M16.4 12v2.6" />
      <path d="M19.4 12v2.1" />
    </>
  ),
  settings: (
    <>
      <circle cx="12" cy="12" r="8.6" />
      <path d="M3.4 12h17.2" />
      <path d="M12 3.4c2.6 2.3 4 5.2 4 8.6s-1.4 6.3-4 8.6c-2.6-2.3-4-5.2-4-8.6s1.4-6.3 4-8.6z" />
    </>
  ),
  dictionaries: (
    <>
      <path d="M12 6.6C10.2 5.1 7.8 4.6 4.5 4.6v13c3.3 0 5.7.5 7.5 2 1.8-1.5 4.2-2 7.5-2v-13c-3.3 0-5.7.5-7.5 2z" />
      <path d="M12 6.6v13" />
    </>
  ),
  feedback: (
    <>
      <path d="M20 11.4a7.9 7.9 0 0 1-11.6 7.1L4.2 20l1.4-4.1A7.9 7.9 0 1 1 20 11.4z" />
      <path d="M8.7 11.5h.01M12 11.5h.01M15.3 11.5h.01" />
    </>
  ),
  system: (
    <>
      <path d="M3 12h4l2.5-6 4.6 12L16.6 12H21" />
    </>
  ),
  profile: (
    <>
      <circle cx="12" cy="8" r="3.6" />
      <path d="M4.6 20c.8-4 3.5-6.1 7.4-6.1s6.6 2.1 7.4 6.1" />
    </>
  ),
  shield: (
    <>
      <path d="M12 3.2l7.4 2.9v5.2c0 4.5-2.9 8-7.4 9.5-4.5-1.5-7.4-5-7.4-9.5V6.1z" />
      <path d="M8.7 12.1l2.3 2.3 4.4-4.6" />
    </>
  )
};

export const NavIcon: React.FC<{ name: string }> = ({ name }) => (
  <svg
    viewBox="0 0 24 24"
    width="18"
    height="18"
    fill="none"
    stroke="currentColor"
    strokeWidth="1.8"
    strokeLinecap="round"
    strokeLinejoin="round"
    aria-hidden="true"
    focusable="false"
  >
    {NAV_PATHS[name] || NAV_PATHS.overview}
  </svg>
);
