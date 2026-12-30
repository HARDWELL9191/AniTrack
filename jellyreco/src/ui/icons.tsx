// Simple line icons (drawn for AniReco, extended for the player), 24×24 grid, current color.

import type { JSX } from "react";

const paths: Record<string, JSX.Element> = {
  home: <path d="M3 10.5 12 3l9 7.5V20a1 1 0 0 1-1 1h-5v-6H9v6H4a1 1 0 0 1-1-1z" />,
  wand: <><path d="m4 20 11-11" /><path d="m13 7 2 2" /><path d="M17 3v3M15.5 4.5h3M20 9v2M19 10h2M10 3v2M9 4h2" /></>,
  search: <><circle cx="11" cy="11" r="7" /><path d="m20 20-3.5-3.5" /></>,
  list: <><rect x="4" y="3" width="16" height="18" rx="2" /><path d="M8 8h8M8 12h8M8 16h5" /></>,
  user: <><circle cx="12" cy="8" r="4" /><path d="M4 21c1.5-4 4.5-6 8-6s6.5 2 8 6" /></>,
  bookmark: <path d="M6 3h12v18l-6-4.5L6 21z" />,
  check: <path d="m5 12.5 4.5 4.5L19 7" />,
  checkCircle: <><circle cx="12" cy="12" r="9" /><path d="m8 12.5 3 3 5-6" /></>,
  play: <><circle cx="12" cy="12" r="9" /><path d="m10 8.5 5.5 3.5-5.5 3.5z" /></>,
  pause: <><circle cx="12" cy="12" r="9" /><path d="M10 9v6M14 9v6" /></>,
  x: <path d="M6 6l12 12M18 6 6 18" />,
  xCircle: <><circle cx="12" cy="12" r="9" /><path d="m9 9 6 6M15 9l-6 6" /></>,
  repeat: <><path d="M4 12a8 8 0 0 1 13.7-5.6L20 9" /><path d="M20 4v5h-5" /><path d="M20 12a8 8 0 0 1-13.7 5.6L4 15" /><path d="M4 20v-5h5" /></>,
  chevronUp: <path d="m5 15 7-7 7 7" />,
  chevronDown: <path d="m6 9 6 6 6-6" />,
  chevronLeft: <path d="m15 5-7 7 7 7" />,
  chevronRight: <path d="m9 5 7 7-7 7" />,
  plus: <><circle cx="12" cy="12" r="9" /><path d="M12 8v8M8 12h8" /></>,
  info: <><circle cx="12" cy="12" r="9" /><path d="M12 11v6M12 7.5v.5" /></>,
  thumbsDown: <><path d="M7 14V4H4v10z" /><path d="M7 14l4 7c1.5 0 2.5-1 2.3-2.5L13 15h5.5a2 2 0 0 0 2-2.3l-1.2-7A2 2 0 0 0 17.3 4H7" /></>,
  eye: <><path d="M2 12s3.5-7 10-7 10 7 10 7-3.5 7-10 7S2 12 2 12z" /><circle cx="12" cy="12" r="3" /></>,
  layers: <><path d="m12 3 9 5-9 5-9-5z" /><path d="m3 13 9 5 9-5" /></>,
  shuffle: <><path d="M3 7h4c4 0 6 10 10 10h4" /><path d="M3 17h4c1.6 0 2.8-1.6 3.8-3.5M14 9.5C15 8 16 7 17 7h4" /><path d="m18 4 3 3-3 3M18 14l3 3-3 3" /></>,
  heart: <path d="M12 20s-7.5-4.6-9-9.5C2 6.9 4.3 4 7.4 4c2 0 3.6 1.1 4.6 2.8C13 5.1 14.6 4 16.6 4 19.7 4 22 6.9 21 10.5 19.5 15.4 12 20 12 20z" />,
  clock: <><circle cx="12" cy="12" r="9" /><path d="M12 7v5l3 2" /></>,
  shield: <><path d="M12 3 5 6v5c0 4.5 3 8.5 7 10 4-1.5 7-5.5 7-10V6z" /><path d="m9 12 2 2 4-4" /></>,
  external: <><path d="M14 4h6v6" /><path d="M20 4 11 13" /><path d="M18 14v5a1 1 0 0 1-1 1H5a1 1 0 0 1-1-1V7a1 1 0 0 1 1-1h5" /></>,
  trash: <><path d="M4 7h16M10 11v6M14 11v6" /><path d="M6 7l1 13h10l1-13M9 7V4h6v3" /></>,
  download: <><path d="M12 4v11M7 10l5 5 5-5" /><path d="M5 20h14" /></>,
  undo: <><path d="M9 14 4 9l5-5" /><path d="M4 9h11a5 5 0 0 1 0 10h-3" /></>,
  sort: <><path d="M7 4v16M7 20l-3-3M7 20l3-3" /><path d="M17 20V4M17 4l-3 3M17 4l3 3" /></>,
  refresh: <><path d="M20 12a8 8 0 1 1-2.3-5.7L20 8.5" /><path d="M20 3.5v5h-5" /></>,
  filter: <path d="M4 6h16M7 12h10M10 18h4" />,
  sparkles: <><path d="M12 3l1.8 5.2L19 10l-5.2 1.8L12 17l-1.8-5.2L5 10l5.2-1.8z" /><path d="M19 15l.8 2.2L22 18l-2.2.8L19 21l-.8-2.2L16 18l2.2-.8z" /></>,
  logout: <><path d="M15 4h4a1 1 0 0 1 1 1v14a1 1 0 0 1-1 1h-4" /><path d="M10 17l-5-5 5-5M5 12h11" /></>,
  tag: <><path d="M3 12V4h8l10 10-8 8z" /><circle cx="7.5" cy="8.5" r="1.3" /></>,
  grid: <><rect x="4" y="4" width="7" height="7" rx="1.5" /><rect x="13" y="4" width="7" height="7" rx="1.5" /><rect x="4" y="13" width="7" height="7" rx="1.5" /><rect x="13" y="13" width="7" height="7" rx="1.5" /></>,
  star: <path d="m12 3 2.7 5.6 6.1.9-4.4 4.3 1 6.1L12 17l-5.4 2.9 1-6.1-4.4-4.3 6.1-.9z" />,
  smileHappy: <><circle cx="12" cy="12" r="9" fill="currentColor" stroke="none" /><path d="M8 14c1 1.7 2.4 2.5 4 2.5s3-.8 4-2.5" stroke="var(--icon-cut, #0b0d12)" /><circle cx="9" cy="10" r="1.1" fill="var(--icon-cut, #0b0d12)" stroke="none" /><circle cx="15" cy="10" r="1.1" fill="var(--icon-cut, #0b0d12)" stroke="none" /></>,
  smile: <><circle cx="12" cy="12" r="9" /><path d="M8.5 14.5c1 1.3 2.1 2 3.5 2s2.5-.7 3.5-2" /><circle cx="9" cy="10" r=".6" fill="currentColor" /><circle cx="15" cy="10" r=".6" fill="currentColor" /></>,
  smileDashed: <><circle cx="12" cy="12" r="9" strokeDasharray="3 2.4" /><path d="M9 15.5h6" /><circle cx="9" cy="10" r=".6" fill="currentColor" /><circle cx="15" cy="10" r=".6" fill="currentColor" /></>,
  film: <><rect x="3" y="4" width="18" height="16" rx="2" /><path d="M7 4v16M17 4v16M3 9h4M3 15h4M17 9h4M17 15h4" /></>,
  laptop: <><rect x="4.5" y="5" width="15" height="10.5" rx="1.8" /><path d="M2.5 19h19" /></>,
  tv: <><rect x="3" y="5" width="18" height="12" rx="2" /><path d="M8 21h8M12 17v4" /></>,
  music: <><path d="M9 18V5l11-2v13" /><circle cx="6.5" cy="18" r="2.5" /><circle cx="17.5" cy="16" r="2.5" /></>,
  photo: <><rect x="3" y="5" width="18" height="14" rx="2" /><circle cx="9" cy="10" r="1.6" /><path d="m21 16-5-5-9 8" /></>,
  book: <><path d="M4 5a2 2 0 0 1 2-2h13v16H6a2 2 0 0 0-2 2z" /><path d="M4 19V5M8 7h7" /></>,
  folder: <path d="M3 7a2 2 0 0 1 2-2h4l2 2h8a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z" />,
  collection: <><rect x="6" y="3" width="13" height="15" rx="2" /><path d="M3 7v12a2 2 0 0 0 2 2h11" /></>,
  playlist: <><path d="M4 6h11M4 11h11M4 16h7" /><path d="m16 14 5 3-5 3z" /></>,
  live: <><circle cx="12" cy="12" r="2.5" /><path d="M7.8 7.8a6 6 0 0 0 0 8.4M16.2 7.8a6 6 0 0 1 0 8.4M5 5a10 10 0 0 0 0 14M19 5a10 10 0 0 1 0 14" /></>,
  settings: <><circle cx="12" cy="12" r="3" /><path d="M19.4 15a1.7 1.7 0 0 0 .3 1.8l.1.1a2 2 0 1 1-2.8 2.8l-.1-.1a1.7 1.7 0 0 0-1.8-.3 1.7 1.7 0 0 0-1 1.5V21a2 2 0 1 1-4 0v-.1a1.7 1.7 0 0 0-1.1-1.5 1.7 1.7 0 0 0-1.8.3l-.1.1a2 2 0 1 1-2.8-2.8l.1-.1a1.7 1.7 0 0 0 .3-1.8 1.7 1.7 0 0 0-1.5-1H3a2 2 0 1 1 0-4h.1a1.7 1.7 0 0 0 1.5-1.1 1.7 1.7 0 0 0-.3-1.8l-.1-.1a2 2 0 1 1 2.8-2.8l.1.1a1.7 1.7 0 0 0 1.8.3H9a1.7 1.7 0 0 0 1-1.5V3a2 2 0 1 1 4 0v.1a1.7 1.7 0 0 0 1 1.5 1.7 1.7 0 0 0 1.8-.3l.1-.1a2 2 0 1 1 2.8 2.8l-.1.1a1.7 1.7 0 0 0-.3 1.8V9a1.7 1.7 0 0 0 1.5 1H21a2 2 0 1 1 0 4h-.1a1.7 1.7 0 0 0-1.5 1z" /></>,
  dashboard: <><rect x="3" y="3" width="8" height="10" rx="1.5" /><rect x="13" y="3" width="8" height="6" rx="1.5" /><rect x="13" y="11" width="8" height="10" rx="1.5" /><rect x="3" y="15" width="8" height="6" rx="1.5" /></>,
  server: <><rect x="3" y="4" width="18" height="7" rx="2" /><rect x="3" y="13" width="18" height="7" rx="2" /><path d="M7 7.5h.01M7 16.5h.01" /></>,
  users: <><circle cx="9" cy="8" r="3.5" /><path d="M2.5 20c1-3.5 3.6-5.5 6.5-5.5s5.5 2 6.5 5.5" /><path d="M16 4.5a3.5 3.5 0 0 1 0 7M18.5 14.8c1.5.8 2.6 2.6 3 5.2" /></>,
  devices: <><rect x="2" y="4" width="14" height="10" rx="1.5" /><path d="M6 18h6" /><rect x="17" y="8" width="5" height="12" rx="1" /></>,
  activity: <path d="M3 12h4l3-8 4 16 3-8h4" />,
  puzzle: <path d="M10 3h4v3a2 2 0 1 0 4 0V3h3v7h-3a2 2 0 1 0 0 4h3v7h-7v-3a2 2 0 1 0-4 0v3H3v-7h3a2 2 0 1 0 0-4H3V3h7z" />,
  terminal: <><rect x="3" y="4" width="18" height="16" rx="2" /><path d="m7 9 3 3-3 3M13 15h4" /></>,
  network: <><circle cx="12" cy="12" r="9" /><path d="M3 12h18M12 3c2.5 2.5 3.8 5.5 3.8 9s-1.3 6.5-3.8 9c-2.5-2.5-3.8-5.5-3.8-9S9.5 5.5 12 3z" /></>,
  archive: <><rect x="3" y="4" width="18" height="5" rx="1" /><path d="M5 9v10a1 1 0 0 0 1 1h12a1 1 0 0 0 1-1V9M10 13h4" /></>,
  calendar: <><rect x="3" y="5" width="18" height="16" rx="2" /><path d="M3 10h18M8 3v4M16 3v4" /></>,
  bell: <><path d="M6 9a6 6 0 1 1 12 0c0 6 2.5 7.5 2.5 7.5h-17S6 15 6 9z" /><path d="M10 20a2 2 0 0 0 4 0" /></>,
  palette: <><path d="M12 3a9 9 0 1 0 0 18c1 0 1.5-.8 1.5-1.6 0-1.4-1.2-1.6-1.2-2.9 0-1 .8-1.5 1.8-1.5H17a4 4 0 0 0 4-4c0-4.4-4-8-9-8z" /><circle cx="7.5" cy="11" r="1" /><circle cx="10" cy="7" r="1" /><circle cx="15" cy="7.5" r="1" /></>,
  subtitles: <><rect x="2" y="5" width="20" height="14" rx="2" /><path d="M6 12h3M11 12h7M6 15.5h8M16 15.5h2" /></>,
  audio: <><path d="M4 10v4h4l5 4V6L8 10z" /><path d="M16 9a4 4 0 0 1 0 6M18.5 6.5a7.5 7.5 0 0 1 0 11" /></>,
  volume: <><path d="M4 10v4h4l5 4V6L8 10z" /><path d="M16 9a4 4 0 0 1 0 6M18.5 6.5a7.5 7.5 0 0 1 0 11" /></>,
  volumeLow: <><path d="M4 10v4h4l5 4V6L8 10z" /><path d="M16 9a4 4 0 0 1 0 6" /></>,
  mute: <><path d="M4 10v4h4l5 4V6L8 10z" /><path d="m16 9.5 5 5M21 9.5l-5 5" /></>,
  playFill: <path d="M7 4.5v15a1 1 0 0 0 1.5.9l12-7.5a1 1 0 0 0 0-1.8l-12-7.5A1 1 0 0 0 7 4.5z" fill="currentColor" />,
  pauseFill: <><rect x="6" y="4.5" width="4" height="15" rx="1" fill="currentColor" /><rect x="14" y="4.5" width="4" height="15" rx="1" fill="currentColor" /></>,
  prev: <><path d="M6 5v14" /><path d="M19 5 9 12l10 7z" /></>,
  next: <><path d="M18 5v14" /><path d="M5 5l10 7-10 7z" /></>,
  pip: <><rect x="3" y="5" width="18" height="14" rx="2" /><rect x="12" y="11" width="7" height="6" rx="1" fill="currentColor" /></>,
  gauge: <><path d="M4 18a9 9 0 1 1 16 0" /><path d="m12 13 4-5" /><circle cx="12" cy="13" r="1.2" fill="currentColor" /></>,
  chapters: <><path d="M4 6h16M4 12h16M4 18h10" /><circle cx="18" cy="18" r="2" /></>,
  camera: <><path d="M4 8h3l2-3h6l2 3h3a1 1 0 0 1 1 1v10a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1V9a1 1 0 0 1 1-1z" /><circle cx="12" cy="13.5" r="3.5" /></>,
  sliders: <><path d="M4 6h10M18 6h2M4 12h4M12 12h8M4 18h12M20 18h0" /><circle cx="16" cy="6" r="2" /><circle cx="10" cy="12" r="2" /><circle cx="18" cy="18" r="2" /></>,
  hd: <><rect x="2" y="5" width="20" height="14" rx="2" /><path d="M6 9v6M10 9v6M6 12h4M14 9v6h2a3 3 0 0 0 0-6z" /></>,
  queue: <><path d="M3 6h13M3 11h13M3 16h8" /><path d="M17 13v8M13 17h8" /></>,
  edit: <><path d="M4 20h4L19 9l-4-4L4 16z" /><path d="m13.5 6.5 4 4" /></>,
  image: <><rect x="3" y="4" width="18" height="16" rx="2" /><circle cx="8.5" cy="9.5" r="1.5" /><path d="m21 15-5-5L5 20" /></>,
  file: <><path d="M14 3H7a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V8z" /><path d="M14 3v5h5" /></>,
  link: <><path d="M10 14a4 4 0 0 0 5.7 0l3-3a4 4 0 0 0-5.7-5.7l-1 1" /><path d="M14 10a4 4 0 0 0-5.7 0l-3 3a4 4 0 0 0 5.7 5.7l1-1" /></>,
  copy: <><rect x="8" y="8" width="12" height="12" rx="2" /><path d="M16 8V5a1 1 0 0 0-1-1H5a1 1 0 0 0-1 1v10a1 1 0 0 0 1 1h3" /></>,
  power: <><path d="M12 3v9" /><path d="M6.3 6.3a8 8 0 1 0 11.4 0" /></>,
  key2: <><circle cx="8" cy="15" r="4" /><path d="m11 12 9-9M17 6l3 3" /></>,
  zap: <path d="M13 2 4 14h7l-1 8 9-12h-7z" />,
  person: <><circle cx="12" cy="8" r="4" /><path d="M4 21c1.5-4 4.5-6 8-6s6.5 2 8 6" /></>,
  heartFill: <path d="M12 20s-7.5-4.6-9-9.5C2 6.9 4.3 4 7.4 4c2 0 3.6 1.1 4.6 2.8C13 5.1 14.6 4 16.6 4 19.7 4 22 6.9 21 10.5 19.5 15.4 12 20 12 20z" fill="currentColor" />,
  checkCircleFill: <><circle cx="12" cy="12" r="9" fill="currentColor" stroke="none" /><path d="m8 12.5 3 3 5-6" stroke="var(--icon-cut, #0b0d12)" /></>,
  thumbsUp: <><path d="M7 10v10H4V10z" /><path d="M7 10l4-7c1.5 0 2.5 1 2.3 2.5L13 9h5.5a2 2 0 0 1 2 2.3l-1.2 7A2 2 0 0 1 17.3 20H7" /></>,
  more: <><circle cx="12" cy="5" r="1.4" fill="currentColor" /><circle cx="12" cy="12" r="1.4" fill="currentColor" /><circle cx="12" cy="19" r="1.4" fill="currentColor" /></>,
  // Player glyphs in the style of SF Symbols (filled transport, captions bubble, waveform).
  prevFill: <><rect x="4.2" y="5" width="2.6" height="14" rx="1.2" fill="currentColor" stroke="none" /><path d="M19.5 6.3v11.4a1 1 0 0 1-1.56.83L9.6 12.9a1.1 1.1 0 0 1 0-1.8l8.34-5.63a1 1 0 0 1 1.56.83z" fill="currentColor" stroke="none" /></>,
  nextFill: <><rect x="17.2" y="5" width="2.6" height="14" rx="1.2" fill="currentColor" stroke="none" /><path d="M4.5 6.3v11.4a1 1 0 0 0 1.56.83l8.34-5.63a1.1 1.1 0 0 0 0-1.8L6.06 5.47A1 1 0 0 0 4.5 6.3z" fill="currentColor" stroke="none" /></>,
  speakerFill: <><path d="M3.6 9.3h3.1l4.4-3.9c.65-.57 1.65-.11 1.65.75v11.7c0 .86-1 1.32-1.65.75L6.7 14.7H3.6a1.1 1.1 0 0 1-1.1-1.1v-3.2a1.1 1.1 0 0 1 1.1-1.1z" fill="currentColor" stroke="none" /><path d="M15.6 9.2a4 4 0 0 1 0 5.6M18.3 6.6a7.6 7.6 0 0 1 0 10.8" /></>,
  speakerLowFill: <><path d="M3.6 9.3h3.1l4.4-3.9c.65-.57 1.65-.11 1.65.75v11.7c0 .86-1 1.32-1.65.75L6.7 14.7H3.6a1.1 1.1 0 0 1-1.1-1.1v-3.2a1.1 1.1 0 0 1 1.1-1.1z" fill="currentColor" stroke="none" /><path d="M15.6 9.2a4 4 0 0 1 0 5.6" /></>,
  speakerMuteFill: <><path d="M3.6 9.3h3.1l4.4-3.9c.65-.57 1.65-.11 1.65.75v11.7c0 .86-1 1.32-1.65.75L6.7 14.7H3.6a1.1 1.1 0 0 1-1.1-1.1v-3.2a1.1 1.1 0 0 1 1.1-1.1z" fill="currentColor" stroke="none" /><path d="m16 9.5 5 5M21 9.5l-5 5" /></>,
  captions: <><path d="M4.5 4.5h15a2.5 2.5 0 0 1 2.5 2.5v8.5a2.5 2.5 0 0 1-2.5 2.5h-7.2L8 21v-3H4.5A2.5 2.5 0 0 1 2 15.5V7a2.5 2.5 0 0 1 2.5-2.5z" /><path d="M6.5 10.5h4M12.8 10.5h4.7M6.5 14h7.5" /></>,
  waveform: <path d="M3.5 10.5v3M7 8v8M10.5 4.5v15M14 7.5v9M17.5 9.5v5M21 11v2" />,
  expand: <path d="M14 3.5h6.5V10M20.5 3.5 13.5 10.5M10 20.5H3.5V14M3.5 20.5l7-7" />,
  shrink: <path d="M20.5 3.5 14 10M14 4.5V10h5.5M3.5 20.5 10 14M10 19.5V14H4.5" />,
  stack: <><rect x="3" y="8.5" width="18" height="12" rx="2.5" /><path d="M6 5.5h12M8.5 2.5h7" /></>,
  ellipsis: <><circle cx="5.5" cy="12" r="1.6" fill="currentColor" stroke="none" /><circle cx="12" cy="12" r="1.6" fill="currentColor" stroke="none" /><circle cx="18.5" cy="12" r="1.6" fill="currentColor" stroke="none" /></>,
  arrowUp: <path d="M12 19V5M6 11l6-6 6 6" />,
  arrowDown: <path d="M12 5v14M6 13l6 6 6-6" />,
  // SF Symbols "icloud.and.arrow.down": a cloud with an arrow down through it.
  cloudDown: <><path d="M8 15.5H6.6a3.9 3.9 0 1 1 .8-7.72A5 5 0 0 1 17.2 8.4a3.55 3.55 0 0 1 .2 7.1H16" /><path d="M12 9.5v11.5" /><path d="m8.8 17.8 3.2 3.2 3.2-3.2" /></>,
  // SF Symbols "checkmark.icloud.fill": a filled cloud with a check cut out of it.
  cloudCheckFill: <><path d="M6.6 19a4.1 4.1 0 1 1 .8-8.12A5.2 5.2 0 0 1 17.4 10a3.7 3.7 0 0 1 .1 9z" fill="currentColor" stroke="none" /><path d="m9.2 14.6 2 2 3.8-4.2" stroke="rgba(20, 90, 40, 0.95)" strokeWidth="2.1" /></>,
  syncplay: <><circle cx="8" cy="8" r="3" /><circle cx="16" cy="16" r="3" /><path d="M11 8h5a2 2 0 0 1 2 2v3M13 16H8a2 2 0 0 1-2-2v-3" /></>,
  remote: <><rect x="7" y="2" width="10" height="20" rx="3" /><circle cx="12" cy="8" r="2" /><path d="M10 14h.01M14 14h.01M10 17h.01M14 17h.01" /></>,
  menu: <><circle cx="5" cy="12" r="1.4" fill="currentColor" /><circle cx="12" cy="12" r="1.4" fill="currentColor" /><circle cx="19" cy="12" r="1.4" fill="currentColor" /></>,
};

export type IconName = keyof typeof paths;

/** "rewind15", "forward30"…: the arrow with its number of seconds. */
function skipIcon(name: string) {
  const m = /^(rewind|forward)(\d+)$/.exec(name);
  if (!m) return null;
  return (<>
    {m[1] === "rewind" ? <><path d="M4 12a8 8 0 1 0 2.4-5.7L4 8.5" /><path d="M4 3.5v5h5" /></> : <><path d="M20 12a8 8 0 1 1-2.4-5.7L20 8.5" /><path d="M20 3.5v5h-5" /></>}
    <text x="12" y={m[2].length > 2 ? 14.8 : 15.5} fontSize={m[2].length > 2 ? 5.6 : 7} textAnchor="middle" fill="currentColor" stroke="none" fontWeight="700">{m[2]}</text>
  </>);
}

export function Icon({ name, size = 18, className, strokeWidth = 1.9 }: { name: IconName | string; size?: number; className?: string; strokeWidth?: number }) {
  return (
    <svg className={className} width={size} height={size} viewBox="0 0 24 24" fill="none" stroke="currentColor"
      strokeWidth={strokeWidth} strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
      {paths[name] ?? skipIcon(name)}
    </svg>
  );
}
