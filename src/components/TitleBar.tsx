import type { RefObject } from "react";
import { Icon } from "./Icon";

interface Props {
  searching: boolean;
  text: string;
  inputRef: RefObject<HTMLInputElement | null>;
  onText: (text: string) => void;
  onSearch: () => void;
  onClearSearch: () => void;
  onCompose: () => void;
  onHelp: () => void;
  onReloadConfig: () => void;
}

/** New mail, search, help and config reload. */
export function TitleBar(p: Props) {
  return (
    <header className="titlebar" data-tauri-drag-region>
      <button className="newmail" data-tip="New mail (c)" onClick={p.onCompose}>
        <Icon name="pen" size={14} /> New mail
      </button>
      <span className="spacer" data-tauri-drag-region />
      <div className={`search${p.searching ? " active" : ""}`}>
        <Icon name="search" size={14} />
        <input ref={p.inputRef} aria-label="Search mail" placeholder="Search mail ( / )" value={p.text}
          spellCheck={false}
          onChange={(e) => p.onText(e.target.value)}
          onKeyDown={(e) => {
            if (e.key === "Enter") {
              e.preventDefault();
              p.onSearch();
            } else if (e.key === "Escape") {
              e.preventDefault();
              e.stopPropagation();
              p.onClearSearch();
            }
          }} />
        {p.searching && (
          <button className="x" aria-label="Clear search" data-tip="Clear search (Esc)" onClick={p.onClearSearch}>
            <Icon name="close" size={12} />
          </button>
        )}
      </div>
      <span className="spacer" data-tauri-drag-region />
      <button className="iconbtn" data-tip="Keyboard shortcuts (?)" aria-label="Keyboard shortcuts" onClick={p.onHelp}>
        <Icon name="help" size={15} />
      </button>
      <button className="iconbtn" data-tip="Reload config (Cmd-r)" aria-label="Reload config" onClick={p.onReloadConfig}>
        <Icon name="reload" size={15} />
      </button>
    </header>
  );
}
