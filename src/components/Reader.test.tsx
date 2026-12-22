// @vitest-environment jsdom
import { createRef } from "react";
import { act, cleanup, render, screen } from "@testing-library/react";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { Conversation } from "../api";
import { Reader } from "./Reader";

beforeEach(() => void vi.useFakeTimers());
afterEach(() => {
  cleanup();
  vi.useRealTimers();
  vi.restoreAllMocks();
});

const message = (id: string) => ({
  id, from: "Ada", fromEmail: "ada@example.com", to: "me", cc: "", date: 0, unread: false, snippet: "", html: `<p>${id}</p>`, attachments: [],
});

function setup() {
  const onFocus = vi.fn();
  const conversation = { account: "me", id: "t", subject: "S", messages: [message("a"), message("b")] } as unknown as Conversation;
  render(<Reader conversation={conversation} subject="S" chip={null} open={new Set(["a", "b"])} focused={0} imagesAllowed={new Set()}
    reading={false} onToggle={() => {}} onFocus={onFocus} onOpenLink={() => {}} onOpenAttachment={() => {}} onDownloadAll={() => {}}
    hasDraft={false} onContinueDraft={() => {}} onReply={() => {}} onForward={() => {}} scrollRef={createRef()} />);
  const frame = screen.getAllByTitle("Message")[1] as HTMLIFrameElement;
  // jsdom leaves an iframe focused after blur(), so the tests look at the calls
  const blur = vi.spyOn(frame, "blur").mockImplementation(() => {});
  const focus = vi.spyOn(window, "focus").mockImplementation(() => {});
  const back = () => blur.mock.calls.length > 0 && focus.mock.calls.length > 0;
  return { onFocus, frame, back };
}

/** What a click in the mail does to the page around it. */
const clickIn = (frame: HTMLIFrameElement) =>
  act(async () => {
    frame.focus();
    window.dispatchEvent(new Event("blur"));
    await vi.advanceTimersByTimeAsync(10);
  });

it("a click in an HTML mail selects its message and gives the keys back", async () => {
  const { onFocus, frame, back } = setup();
  await clickIn(frame);
  expect(onFocus).toHaveBeenCalledWith(1);
  expect(back()).toBe(false);
  await act(() => vi.advanceTimersByTimeAsync(300));
  expect(back()).toBe(true);
});

it("selected text keeps the keyboard in the mail, for Cmd-c, until it's let go", async () => {
  const { frame, back } = setup();
  let selected = "some text";
  await act(() => vi.advanceTimersByTimeAsync(50));
  vi.spyOn(frame.contentDocument!, "getSelection").mockImplementation(() => ({ toString: () => selected }) as Selection);
  await clickIn(frame);
  await act(() => vi.advanceTimersByTimeAsync(1000));
  expect(back()).toBe(false);
  selected = "";
  await act(() => vi.advanceTimersByTimeAsync(300));
  expect(back()).toBe(true);
});
