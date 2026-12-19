import type { CSSProperties } from 'react'

export type IconName =
  | 'search' | 'home' | 'clips' | 'list' | 'addons' | 'settings' | 'downloads' | 'film' | 'tv'
  | 'play' | 'pause' | 'plus' | 'check' | 'star' | 'thumbUp' | 'thumbDown' | 'heart' | 'close'
  | 'back' | 'chevronLeft' | 'chevronRight' | 'chevronDown' | 'volume' | 'mute' | 'fullscreen'
  | 'subtitles' | 'info' | 'trash' | 'refresh' | 'external' | 'spinner' | 'wifiOff' | 'audioDesc'
  | 'download' | 'logout' | 'user' | 'edit' | 'grid' | 'clock' | 'fire'

const paths: Record<IconName, React.ReactNode> = {
  search: <><circle cx="11" cy="11" r="7" /><path d="m20 20-3.5-3.5" /></>,
  home: <><path d="M3 10.5 12 3l9 7.5" /><path d="M5 9.5V21h14V9.5" /><path d="M9.5 21v-6h5v6" /></>,
  clips: <><rect x="3" y="5" width="18" height="14" rx="3" /><path d="m10 9.5 5 2.5-5 2.5z" fill="currentColor" stroke="none" /></>,
  list: <><path d="M8 6h13M8 12h13M8 18h13" /><circle cx="3.5" cy="6" r="1" fill="currentColor" /><circle cx="3.5" cy="12" r="1" fill="currentColor" /><circle cx="3.5" cy="18" r="1" fill="currentColor" /></>,
  addons: <><path d="M4 8h4V4a1 1 0 0 1 1-1h6a1 1 0 0 1 1 1v4h4a1 1 0 0 1 1 1v6a1 1 0 0 1-1 1h-4v4a1 1 0 0 1-1 1H9a1 1 0 0 1-1-1v-4H4a1 1 0 0 1-1-1V9a1 1 0 0 1 1-1Z" /></>,
  settings: <><circle cx="12" cy="12" r="3" /><path d="M19.4 15a1.7 1.7 0 0 0 .34 1.87l.06.06a2 2 0 1 1-2.83 2.83l-.06-.06a1.7 1.7 0 0 0-1.87-.34 1.7 1.7 0 0 0-1.03 1.56V21a2 2 0 1 1-4 0v-.09A1.7 1.7 0 0 0 8.9 19.3a1.7 1.7 0 0 0-1.87.34l-.06.06a2 2 0 1 1-2.83-2.83l.06-.06A1.7 1.7 0 0 0 4.7 15a1.7 1.7 0 0 0-1.56-1.03H3a2 2 0 1 1 0-4h.09A1.7 1.7 0 0 0 4.7 8.9a1.7 1.7 0 0 0-.34-1.87l-.06-.06a2 2 0 1 1 2.83-2.83l.06.06A1.7 1.7 0 0 0 9 4.7a1.7 1.7 0 0 0 1.03-1.56V3a2 2 0 1 1 4 0v.09A1.7 1.7 0 0 0 15.1 4.7a1.7 1.7 0 0 0 1.87-.34l.06-.06a2 2 0 1 1 2.83 2.83l-.06.06A1.7 1.7 0 0 0 19.3 9c.13.6.65 1.02 1.26 1.03H21a2 2 0 1 1 0 4h-.09A1.7 1.7 0 0 0 19.4 15Z" /></>,
  downloads: <><path d="M12 3v12" /><path d="m7 10 5 5 5-5" /><path d="M4 19h16" /></>,
  film: <><rect x="3" y="4" width="18" height="16" rx="3" /><path d="M8 4v16M16 4v16M3 9h5M3 15h5M16 9h5M16 15h5" /></>,
  tv: <><rect x="3" y="5" width="18" height="12" rx="2.5" /><path d="M8 21h8M12 17v4" /></>,
  play: <path d="M7 4.5v15l13-7.5z" fill="currentColor" stroke="none" />,
  pause: <><rect x="6" y="4" width="4.5" height="16" rx="1" fill="currentColor" stroke="none" /><rect x="13.5" y="4" width="4.5" height="16" rx="1" fill="currentColor" stroke="none" /></>,
  plus: <path d="M12 5v14M5 12h14" />,
  check: <path d="m5 12.5 4.5 4.5L19 7" />,
  star: <path d="m12 3 2.8 5.8 6.2.9-4.5 4.3 1.1 6.2L12 17.3 6.4 20.2l1.1-6.2L3 9.7l6.2-.9z" />,
  thumbUp: <><path d="M7 10v10H4V10zM7 10l4.2-6.4a1.8 1.8 0 0 1 3.3.9V9h5a2 2 0 0 1 2 2.4l-1.4 7A2 2 0 0 1 18.1 20H7" /></>,
  thumbDown: <><path d="M17 14V4h3v10zM17 14l-4.2 6.4a1.8 1.8 0 0 1-3.3-.9V15H4.5a2 2 0 0 1-2-2.4l1.4-7A2 2 0 0 1 5.9 4H17" /></>,
  heart: <path d="M12 20.5S3.5 15.5 3.5 9.3A4.8 4.8 0 0 1 12 6.2a4.8 4.8 0 0 1 8.5 3.1c0 6.2-8.5 11.2-8.5 11.2Z" />,
  close: <path d="M6 6l12 12M18 6 6 18" />,
  back: <><path d="M19 12H5" /><path d="m11 6-6 6 6 6" /></>,
  chevronLeft: <path d="m15 5-7 7 7 7" />,
  chevronRight: <path d="m9 5 7 7-7 7" />,
  chevronDown: <path d="m5 9 7 7 7-7" />,
  volume: <><path d="M4 9.5h4l5-4.5v14l-5-4.5H4z" /><path d="M16.5 8.5a5 5 0 0 1 0 7M19 6a8.5 8.5 0 0 1 0 12" /></>,
  mute: <><path d="M4 9.5h4l5-4.5v14l-5-4.5H4z" /><path d="m16.5 9.5 5 5M21.5 9.5l-5 5" /></>,
  fullscreen: <><path d="M4 9V4h5M20 9V4h-5M4 15v5h5M20 15v5h-5" /></>,
  subtitles: <><rect x="3" y="5" width="18" height="14" rx="3" /><path d="M7 14h4M13 14h4M7 10.5h2.5M12 10.5h5" /></>,
  info: <><circle cx="12" cy="12" r="9" /><path d="M12 11v6" /><circle cx="12" cy="7.5" r="1" fill="currentColor" stroke="none" /></>,
  trash: <><path d="M4 7h16M9 7V4.5h6V7M6.5 7l1 13h9l1-13M10 11v5.5M14 11v5.5" /></>,
  refresh: <><path d="M20 11a8 8 0 0 0-14.6-4.3L4 8" /><path d="M4 4v4h4" /><path d="M4 13a8 8 0 0 0 14.6 4.3L20 16" /><path d="M20 20v-4h-4" /></>,
  external: <><path d="M14 4h6v6" /><path d="M20 4 11 13" /><path d="M18 13v6a1 1 0 0 1-1 1H5a1 1 0 0 1-1-1V7a1 1 0 0 1 1-1h6" /></>,
  spinner: <><path d="M12 3a9 9 0 1 0 9 9" /></>,
  wifiOff: <><path d="M3 3l18 18" /><path d="M8.5 15.5a5 5 0 0 1 7 0" /><path d="M5 12a10 10 0 0 1 3-2.2M19 12a10 10 0 0 0-8.5-2.9" /><circle cx="12" cy="19" r="1" fill="currentColor" /></>,
  audioDesc: <><path d="M4 9.5h4l5-4.5v14l-5-4.5H4z" /><path d="M16.5 9 21 14M21 9l-4.5 5" /><path d="M7.5 18.5c2.5 1 6.5 1 9 0" opacity="0.5" /></>,
  download: <><path d="M12 3v12" /><path d="m7 10 5 5 5-5" /><path d="M4 19h16" /></>,
  logout: <><path d="M10 4H5a1 1 0 0 0-1 1v14a1 1 0 0 0 1 1h5" /><path d="M15 8l4 4-4 4M19 12H9" /></>,
  user: <><circle cx="12" cy="8" r="4" /><path d="M4 20.5c1.3-3.8 4.3-5.5 8-5.5s6.7 1.7 8 5.5" /></>,
  edit: <><path d="M4 20h4L19 9l-4-4L4 16z" /><path d="m13.5 6.5 4 4" /></>,
  grid: <><rect x="4" y="4" width="7" height="7" rx="1.5" /><rect x="13" y="4" width="7" height="7" rx="1.5" /><rect x="4" y="13" width="7" height="7" rx="1.5" /><rect x="13" y="13" width="7" height="7" rx="1.5" /></>,
  clock: <><circle cx="12" cy="12" r="9" /><path d="M12 7v5l3.5 2" /></>,
  fire: <path d="M12 21c3.9 0 7-2.9 7-6.8 0-2.6-1.3-4.7-3.2-6.4-.5 1.3-1.3 2-2.3 2.4.3-2.8-.9-5.6-3.4-7.2.1 2.7-1.4 4.3-2.8 6.2C6.2 10.5 5 12.2 5 14.2 5 18.1 8.1 21 12 21Z" />,
}

export function Icon({ name, size = 20, stroke = 2, className, style }: { name: IconName; size?: number; stroke?: number; className?: string; style?: CSSProperties }) {
  return (
    <svg
      className={className}
      style={style}
      width={size}
      height={size}
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      strokeWidth={stroke}
      strokeLinecap="round"
      strokeLinejoin="round"
      aria-hidden="true"
      focusable="false"
    >
      {paths[name]}
    </svg>
  )
}

export function Spinner({ size = 22, className }: { size?: number; className?: string }) {
  return <Icon name="spinner" size={size} className={`spin ${className ?? ''}`} />
}
