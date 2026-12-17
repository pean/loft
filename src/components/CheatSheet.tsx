// The ? overlay: every key loft knows today.
const SECTIONS: [string, [string, string][]][] = [
  ["Moving", [
    ["j / k", "Next / previous conversation, or message when reading"],
    ["gg / G", "First / last"],
    ["Ctrl-d / Ctrl-u", "Half a page down / up"],
    ["h / l", "Pane to the left / right: mailboxes, list, conversation"],
    ["Enter", "Read the conversation: keys move by message. In Drafts: write"],
    ["Esc", "Back to the list; clears marks"],
    ["gi", "All inboxes"],
    ["g1 – g4", "One account's inbox"],
    ["gl", "Go to a label"],
    ["/", "Search with Gmail's syntax, in this account or all; Esc clears"],
  ]],
  ["Mailboxes (h from the list)", [
    ["j / k, gg / G", "Move"],
    ["Enter / l", "Open the mailbox, or unfold"],
    ["h", "Fold the section"],
    ["za / zo / zc", "Toggle / unfold / fold"],
    ["zR / zM", "Unfold / fold everything"],
  ]],
  ["Triage", [
    ["a", "Archive"],
    ["d", "Delete (to Gmail's trash)"],
    ["m", "Move to label"],
    ["M then a key", "Move to the label set for that key in the config"],
    [".", "Repeat the last triage action: archive, delete, move, star, unread"],
    ["s", "Star / unstar"],
    ["u", "Read / unread"],
    ["x", "Mark for bulk triage"],
    ["*", "Mark everything in view from this sender; again to unmark"],
    ["U", "Undo"],
  ]],
  ["Reading", [
    ["o", "Expand / collapse the selected message"],
    ["Ctrl-e / Ctrl-y", "Scroll"],
    ["Space / Shift-Space", "A screen down / up, from the list too"],
    ["Ctrl-f / Ctrl-b", "A screen down / up"],
    ["i", "Images off / on for the sender"],
    ["O", "Open the message's attachments"],
    ["D", "Download all attachments"],
    ["B", "Open in Gmail"],
  ]],
  ["Writing", [
    ["c", "New mail"],
    ["r", "Reply to everyone on From and Cc"],
    ["f", "Forward"],
    ["Cmd-Enter", "Send"],
    ["Cmd-p", "Markdown / Preview"],
    ["Cmd-Shift-a", "Attach files"],
    ["Cmd-w", "Close; saves to Drafts"],
  ]],
  ["App", [
    ["?", "This list"],
    ["R", "Refresh the list on screen"],
    ["Cmd-r", "Reload the config"],
  ]],
];

export function CheatSheet({ labelKeys, onClose }: { labelKeys: Record<string, string>; onClose: () => void }) {
  const mine = Object.entries(labelKeys);
  return (
    <div className="overlay" onMouseDown={onClose}>
      <div className="cheat" role="dialog" aria-label="Keyboard shortcuts" onMouseDown={(e) => e.stopPropagation()}>
        {SECTIONS.map(([title, rows]) => (
          <section key={title}>
            <h3>{title}</h3>
            {rows.map(([k, what]) => (
              <div key={k} className="cheat-row"><span className="kbd">{k}</span><span>{what}</span></div>
            ))}
          </section>
        ))}
        {mine.length > 0 && (
          <section>
            <h3>Your label keys</h3>
            {mine.map(([k, label]) => (
              <div key={k} className="cheat-row"><span className="kbd">M {k}</span><span>{label}</span></div>
            ))}
          </section>
        )}
        <p className="muted">Esc or ? closes this.</p>
      </div>
    </div>
  );
}
