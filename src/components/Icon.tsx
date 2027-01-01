// Outline icons, coloured per action (Catppuccin), as in the design.
const PATHS = {
  archive: "M3 4h18v4H3zM5 8v11a1 1 0 0 0 1 1h12a1 1 0 0 0 1-1V8M10 12h4",
  undo: "M9 14 4 9l5-5M4 9h11a5 5 0 0 1 0 10h-3",
  reload: "M21 12a9 9 0 1 1-2.6-6.4M21 3v6h-6",
  inbox: "M22 12h-6l-2 3h-4l-2-3H2M5.5 5h13l3.5 7v6a1 1 0 0 1-1 1H3a1 1 0 0 1-1-1v-6Z",
  chevron: "m9 6 6 6-6 6",
  star: "m12 3 2.8 5.7 6.2.9-4.5 4.4 1 6.2L12 17.3 6.5 20.2l1-6.2L3 9.6l6.2-.9Z",
  alert: "M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18ZM12 7v6M12 17h.01",
  image: "M3 4h18v16H3zM3 16l5-5 5 5M13 14l3-3 5 5M15.5 8.5h.01",
  imageOff: "M3 4h18v16H3zM3 16l5-5 5 5M13 14l3-3 5 5M3 3l18 18",
  download: "M12 3v12M7 10l5 5 5-5M5 21h14",
  gmail: "M14 4h6v6M20 4l-9 9M18 14v5a1 1 0 0 1-1 1H5a1 1 0 0 1-1-1V7a1 1 0 0 1 1-1h5",
  file: "M14 3H6a1 1 0 0 0-1 1v16a1 1 0 0 0 1 1h12a1 1 0 0 0 1-1V8ZM14 3v5h5",
  clip: "m21 11-8.5 8.5a5 5 0 0 1-7-7L14 4a3.5 3.5 0 0 1 5 5l-8.5 8.5a2 2 0 0 1-3-3L15 7",
  send: "m22 2-7 20-4-9-9-4ZM22 2 11 13",
  close: "M18 6 6 18M6 6l12 12",
  pen: "M12 20h9M16.5 3.5a2.1 2.1 0 0 1 3 3L7 19l-4 1 1-4Z",
  reply: "M7 17 2 12l5-5M12 17l-5-5 5-5M7 12h9a6 6 0 0 1 6 6v1",
  forward: "m15 17 5-5-5-5M20 12H9a5 5 0 0 0-5 5v2",
  tag: "M3 12V4a1 1 0 0 1 1-1h8l9 9-9 9ZM7.5 7.5h.01",
  trash: "M3 6h18M8 6V4h8v2M6 6l1 14h10l1-14",
  unread: "M3 6h18v12H3zM3 7l9 6 9-6",
  help: "M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18ZM9.5 9a2.5 2.5 0 1 1 3.5 2.3c-.6.3-1 .9-1 1.6v.6M12 17h.01",
  refresh: "M3 12a9 9 0 0 1 15.4-6.4L21 8M21 3v5h-5M21 12a9 9 0 0 1-15.4 6.4L3 16M3 21v-5h5",
  clock: "M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18ZM12 7v5l3 2",
  search: "M11 4a7 7 0 1 0 0 14 7 7 0 0 0 0-14ZM21 21l-5-5",
} as const;

export type IconName = keyof typeof PATHS;

export function Icon({ name, size = 16, color = "currentColor", className, fill = "none" }: {
  name: IconName;
  size?: number;
  color?: string;
  className?: string;
  fill?: string;
}) {
  return (
    <svg width={size} height={size} viewBox="0 0 24 24" fill={fill} stroke={color} strokeWidth={1.9}
      strokeLinecap="round" strokeLinejoin="round" aria-hidden="true" className={className}>
      <path d={PATHS[name]} />
    </svg>
  );
}
