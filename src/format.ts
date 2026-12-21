// Small pure helpers shared by the components.

const DAY = 24 * 60 * 60 * 1000;

function startOfDay(d: Date): number {
  return new Date(d.getFullYear(), d.getMonth(), d.getDate()).getTime();
}

/** "10:42" today, "Yesterday", a weekday within the week, else "Dec 12". */
export function listDate(ms: number, now: Date = new Date()): string {
  const d = new Date(ms);
  const days = Math.round((startOfDay(now) - startOfDay(d)) / DAY);
  if (days <= 0) return d.toLocaleTimeString("en-GB", { hour: "2-digit", minute: "2-digit" });
  if (days === 1) return "Yesterday";
  if (days < 7) return d.toLocaleDateString("en-GB", { weekday: "short" });
  const sameYear = d.getFullYear() === now.getFullYear();
  return d.toLocaleDateString("en-US", sameYear ? { month: "short", day: "numeric" } : { month: "short", day: "numeric", year: "numeric" });
}

// Catppuccin Mocha accents, handed out to groups in the order the config lists
// them. Green, red, mauve and yellow are left out: they mean archive, delete,
// label and star.
const GROUP_COLORS = ["#f5c2e7", "#94e2d5", "#fab387", "#b4befe", "#74c7ec"];

export function groupColors(groups: string[]): Map<string, string> {
  const m = new Map<string, string>();
  for (const g of groups) {
    if (!m.has(g)) m.set(g, GROUP_COLORS[m.size % GROUP_COLORS.length]);
  }
  return m;
}

/** Groups in config order, each with its accounts in config order. */
export function grouped<T extends { group: string }>(accounts: T[]): { group: string; accounts: T[] }[] {
  const out: { group: string; accounts: T[] }[] = [];
  for (const a of accounts) {
    let g = out.find((x) => x.group === a.group);
    if (!g) out.push((g = { group: a.group, accounts: [] }));
    g.accounts.push(a);
  }
  return out;
}
