import {describe, expect, it} from "vitest";
import type {ProjectInfo, ProjectTexts} from "../../src/shared/project";
import {fileTitleParts, langQuery, otherProjectHref, projectTitle, stateMark, toBase} from "../../src/shared/project";

const texts: ProjectTexts = {
  t: (key, params) => params ? `${key}${JSON.stringify(params)}` : key,
  formatDate: iso => `date(${iso})`
};

const hr: ProjectInfo = { name: "hr", path: "p/hr/", state: "READY", finishedAt: "2026-10-22T14:47:16.372Z", files: 101, error: null };
const web: ProjectInfo = { name: "web", path: "p/web/", state: "NOT_INDEXED", finishedAt: null, files: null, error: null };
const billing: ProjectInfo = { name: "billing", path: "p/billing/", state: "UNAVAILABLE", finishedAt: null, files: null, error: "cannot open <db>" };

describe("toBase", () => {
  it("leads from a project page two folders up to the base path, and stays put at the base path", () => {
    expect(toBase("hr")).toBe("../../");
    expect(toBase(null)).toBe("");
    expect(toBase("hr") + "auth/me").toBe("../../auth/me");
    expect(toBase(null) + "auth/logout").toBe("auth/logout");
  });
});

describe("projectTitle", () => {
  it("puts the project before the page title, and leaves the title alone without one", () => {
    expect(projectTitle("hr", "Atlas · entity")).toBe("hr · Atlas · entity");
    expect(projectTitle(null, "Atlas · entity")).toBe("Atlas · entity");
  });
});

describe("otherProjectHref", () => {
  it("opens the other project's home page, keeping only the language", () => {
    expect(otherProjectHref("web", "")).toBe("../web/");
    expect(otherProjectHref("web", "?key=db:HR.COMPANY&lang=pt")).toBe("../web/?lang=pt");
    expect(otherProjectHref("a b", "")).toBe("../a%20b/");
  });
});

describe("langQuery", () => {
  it("keeps the language alone", () => {
    expect(langQuery("?q=x&lang=pt")).toBe("?lang=pt");
    expect(langQuery("?q=x")).toBe("");
  });
});

describe("stateMark", () => {
  it("marks a project without an index to answer from", () => {
    expect(stateMark(hr, texts)).toBeNull();
    expect(stateMark(web, texts)).toBe("project.notIndexed");
    expect(stateMark(billing, texts)).toBe("project.unavailable");
    expect(stateMark({ state: "OTHER" }, texts)).toBe("OTHER");
  });
});

describe("fileTitleParts", () => {
  it("puts the file name before its folder", () => {
    expect(fileTitleParts("hr/pack_process.pkb")).toEqual({ name: "pack_process.pkb", folder: "hr" });
    expect(fileTitleParts("src/hr/sub/pack_process.pkb")).toEqual({ name: "pack_process.pkb", folder: "src/hr/sub" });
  });

  it("a file at the root has no folder", () => {
    expect(fileTitleParts("install.sql")).toEqual({ name: "install.sql", folder: "" });
  });
});
