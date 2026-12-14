// The email layout: one button at most, and only to an address we allow.
import { describe, expect, it } from "vitest";
import { allowedButton, renderEmail } from "../../src/shared/email";

const brand = { name: "Zetca", tagline: "on Mac Tidar Mail" };
describe("email buttons", () => {
  it("shows a button only for https links to an allowed host", () => {
    const hosts = ["mail.mactidar.com", "mail.zetca.pro"];
    expect(allowedButton({ label: "Open", url: "https://mail.zetca.pro/app/" }, hosts)).toBeTruthy();
    for (const url of ["http://mail.mactidar.com/app/", "https://mail.mactidar.com.evil.example/", "https://evil.example/", "javascript:alert(1)", "not a url"])
      expect(allowedButton({ label: "Open", url }, hosts), url).toBeUndefined();
    expect(allowedButton({ label: "Open", url: "https://mail.mactidar.com/app/" })).toBeUndefined(); // no hosts given: no button
  });
  it("renders the button, highlight and next steps in both HTML and text, with the honest footer", () => {
    const { html, text } = renderEmail(brand, { preview: "p", title: "zetca.pro is live", body: ["Hello"], highlight: { label: "Your address", value: "ceo@zetca.pro" },
      button: { label: "Open your mailbox", url: "https://mail.mactidar.com/app/" }, steps: ["**Open** it", "Add your team"] }, { linkHosts: ["mail.mactidar.com"] });
    expect(html).toContain('href="https://mail.mactidar.com/app/"');
    expect(html).toContain("ceo@zetca.pro");
    expect(html).toContain("<ol");
    expect(text).toContain("Open your mailbox: https://mail.mactidar.com/app/");
    expect(text).toContain("1. Open it");
    expect(text).toContain("will never ask for your password by email");
    expect(html + text).not.toContain("never put links");
  });
  it("drops a button to anywhere else", () => {
    const { html, text } = renderEmail(brand, { preview: "p", title: "t", body: ["b"], button: { label: "Go", url: "https://evil.example/" } }, { linkHosts: ["mail.mactidar.com"] });
    expect(html).not.toContain("evil.example");
    expect(text).not.toContain("evil.example");
  });
});
