// Starts Vite, opens the demo in Chromium and saves the README screenshots.
import { createServer } from "vite";
import { createRequire } from "node:module";
// Playwright is not a dependency: use the one installed on the machine.
const { chromium } = createRequire(import.meta.url)("playwright");
import { fileURLToPath } from "node:url";

const root = fileURLToPath(new URL("..", import.meta.url));
const out = (n) => fileURLToPath(new URL(`../docs/${n}.png`, import.meta.url));
const server = await createServer({ root, server: { port: 1421, strictPort: true }, logLevel: "error" });
await server.listen();
const browser = await chromium.launch();
const page = await browser.newPage({ viewport: { width: 1360, height: 820 }, deviceScaleFactor: 2 });
const go = async () => {
  await page.goto("http://localhost:1421/screenshots/index.html");
  await page.getByRole("option", { name: /Q1 planning/ }).waitFor();
  await page.getByText("Can you take the hiring part?").first().waitFor();
};
const settle = () => page.waitForTimeout(500);

await go();
await settle();
await page.screenshot({ path: out("inbox") });

await page.keyboard.press("j");
await page.getByText("Your trip is booked").first().waitFor().catch(() => {});
await page.waitForTimeout(800);
await page.screenshot({ path: out("html-mail") });

await go();
await page.getByRole("button", { name: "Reply all" }).last().click();
await page.getByLabel("Subject").waitFor();
// the composer opens with the cursor above the quote, in vim's normal mode
await page.keyboard.type("i");
for (const line of ["Sure, I'll take hiring. **30 minutes** is right:", "", "- where we are", "the two open roles", "what we need from everyone"]) {
  await page.keyboard.type(line);
  await page.keyboard.press("Enter");
}
await page.keyboard.press("Enter");
await page.keyboard.press("Enter");
await page.keyboard.type("Talk soon");
await page.keyboard.press("Escape");
await settle();
await page.screenshot({ path: out("composer") });

await page.keyboard.press("Meta+p");
await settle();
await page.screenshot({ path: out("preview") });

await go();
await page.keyboard.press("Shift+?");
await settle();
await page.screenshot({ path: out("shortcuts") });

await page.goto("http://localhost:1421/screenshots/index.html?empty");
await page.locator("p", { hasText: "Nothing in flight" }).waitFor();
await settle();
await page.screenshot({ path: out("empty-inbox") });

await browser.close();
await server.close();
