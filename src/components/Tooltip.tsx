// One tooltip for the whole window. Any element with data-tip shows it on
// hover or keyboard focus, after a short wait. The webview's own title
// tooltips are unreliable on macOS, so loft draws its own.
import { useEffect, useState } from "react";

const DELAY_MS = 450;

interface Tip {
  text: string;
  x: number;
  y: number;
  below: boolean;
}

export function Tooltip() {
  const [tip, setTip] = useState<Tip | null>(null);

  useEffect(() => {
    let timer: ReturnType<typeof setTimeout> | undefined;
    let current: Element | null = null;
    const show = (e: Event) => {
      const el = (e.target as Element | null)?.closest?.("[data-tip]") ?? null;
      if (el === current) return;
      current = el;
      clearTimeout(timer);
      setTip(null);
      if (!el) return;
      timer = setTimeout(() => {
        const r = el.getBoundingClientRect();
        const below = r.bottom + 40 < window.innerHeight;
        setTip({
          text: el.getAttribute("data-tip") ?? "",
          x: Math.min(Math.max(r.left + r.width / 2, 80), window.innerWidth - 80),
          y: below ? r.bottom + 6 : r.top - 6,
          below,
        });
      }, DELAY_MS);
    };
    const hide = () => {
      current = null;
      clearTimeout(timer);
      setTip(null);
    };
    document.addEventListener("mouseover", show);
    document.addEventListener("focusin", show);
    document.addEventListener("mousedown", hide);
    document.addEventListener("keydown", hide);
    document.addEventListener("mouseleave", hide);
    return () => {
      clearTimeout(timer);
      document.removeEventListener("mouseover", show);
      document.removeEventListener("focusin", show);
      document.removeEventListener("mousedown", hide);
      document.removeEventListener("keydown", hide);
      document.removeEventListener("mouseleave", hide);
    };
  }, []);

  if (!tip || !tip.text) return null;
  return (
    <div role="tooltip" className={`tooltip${tip.below ? "" : " above"}`} style={{ left: tip.x, top: tip.y }}>
      {tip.text}
    </div>
  );
}
