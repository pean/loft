// The ? overlay: every key loft knows today.
const SECTIONS: [string, [string, string][]][] = [
  ["Moving", [
    ["j / k", "Next / previous conversation, or message when reading"],
    ["gg / G", "First / last"],
    ["Ctrl-d / Ctrl-u", "Half a page down / up"],
    ["h / l", "Pane to the left / right: mailboxes, list, conversation. In Drafts, l writes"],
    ["Enter", "Open, like l: a mailbox, a conversation, a draft. On a section or a message in the conversation, fold or unfold it"],
    ["Esc", "Back to the list; clears marks"],
    ["gi", "All inboxes"],
    ["gs", "All starred"],
    ["gz", "All snoozed"],
    ["gI / gS / gZ", "A group's inbox / starred / snoozed: this one's, and again for the next group"],
    ["g1 – g4", "One account's inbox"],
    ["gl", "Go to a label"],
    ["/", "Search with Gmail's syntax, in this account or all; Esc clears"],
  ]],
  ["Triage", [
    ["a", "Archive"],
    ["d", "Delete (to Gmail's trash)"],
    ["m", "Move to label"],
    ["M then a key", "Move to the label set for that key in the config"],
    [".", "Repeat the last triage action: archive, delete, move, snooze, star, unread"],
    ["s", "Star / unstar"],
    ["z", "Snooze: later today, tomorrow, this weekend, next week, or a date. In Snoozed, again to change it"],
    ["u", "Read / unread"],
    ["x", "Mark for bulk triage"],
    ["*", "Mark everything in view from this sender; again to unmark"],
    ["U", "Undo"],
  ]],
  ["Reading", [
    ["Ctrl-e / Ctrl-y", "Scroll"],
    ["Ctrl-f / Ctrl-b", "A screen down / up, from the list too"],
    ["Space", "A screen down"],
    ["i", "Remote images on / off for the sender"],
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
