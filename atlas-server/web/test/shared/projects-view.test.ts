import {describe, expect, it} from "vitest";
import type {ProjectInfo} from "../../src/shared/project";
import type {ProjectsTexts} from "../../src/shared/projects-view";
import {projectMatches, projectsHtml, projectsSummary} from "../../src/shared/projects-view";

// The texts show their key and parameters, so that the HTML tells which message went where.
const texts: ProjectsTexts = {
  t: (key, params) => params ? `${key}${JSON.stringify(params)}` : key,
  formatDate: iso => `date(${iso})`,
  formatAgo: iso => `ago(${iso})`,
  formatNumber: value => `n${value}`
};

const hr: ProjectInfo = {
  name: "hr", path: "p/hr/", state: "READY", finishedAt: "2026-10-22T14:47:16.372Z", files: 101, error: null,
  occurrencesByStatus: [{ value: "UNRESOLVED", count: 1 }, { value: "RESOLVED", count: 6 }, { value: "UNVERIFIED", count: 1 }],
  parseProblems: 0, dictionary: true, compilationSchema: "HR"
};
const web: ProjectInfo = { name: "web", path: "p/web/", state: "NOT_INDEXED", finishedAt: null, files: null, error: null };
const billing: ProjectInfo = { name: "billing", path: "p/billing/", state: "UNAVAILABLE", finishedAt: null, files: null, error: "cannot open <db>" };

describe("projectsHtml", () => {
  it("shows a ready project's numbers, how sure its uses are, when it was indexed, and its pages", () => {
    const html = projectsHtml([hr], texts, "");
    expect(html).toContain(`<a class="project-name" href="p/hr/">hr</a></div>`);
    expect(html).toContain(`<dl class="project-stats"><div class="project-stat"><dt>projects.statFiles{&quot;count&quot;:101}</dt><dd>n101</dd></div>` +
      `<div class="project-stat"><dt>projects.statNames{&quot;count&quot;:8}</dt><dd>n8</dd></div>` +
      `<div class="project-stat"><dt>status.RESOLVED</dt><dd class="st-text-RESOLVED">projects.share{&quot;percent&quot;:75}</dd></div></dl>`);
    // The bar weighs the statuses in the order a reader weighs them, the proven first.
    expect(html).toMatch(/<i class="st-RESOLVED" style="flex-grow: 6"><\/i><i class="st-UNVERIFIED" style="flex-grow: 1"><\/i><i class="st-UNRESOLVED" style="flex-grow: 1"><\/i>/);
    expect(html).toContain(`<span title="date(2026-10-22T14:47:16.372Z)">projects.indexedAgo{&quot;ago&quot;:&quot;ago(2026-10-22T14:47:16.372Z)&quot;}</span>`);
    expect(html).toContain(`banner.schema{&quot;schema&quot;:&quot;HR&quot;}`);
    expect(html).toContain(`<a href="p/hr/">header.objects</a><a href="p/hr/query">header.uses</a><a href="p/hr/text">header.code</a>` +
      `<a href="p/hr/coverage">projects.coverage</a>`);
    expect(html).not.toContain("project-notes");
  });

  it("warns of files that failed to parse and of names not checked against a dictionary", () => {
    const html = projectsHtml([{ ...hr, parseProblems: 3, dictionary: false }], texts, "?lang=pt");
    expect(html).toContain(`<a class="project-note" href="p/hr/coverage?lang=pt#parse">⚠ banner.parse{&quot;count&quot;:3}</a>`);
    expect(html).toContain(`<span class="project-note" title="banner.noDictionary">⚠ projects.noDictionary</span>`);
  });

  it("has no bar nor share of resolved uses when the index holds no use", () => {
    const html = projectsHtml([{ ...hr, occurrencesByStatus: [] }], texts, "");
    expect(html).toContain(`projects.statNames{&quot;count&quot;:0}`);
    expect(html).not.toContain("certainty-bar");
    expect(html).not.toContain("projects.share");
  });

  it("marks a project without an index beside its name, and says why it is unavailable or what makes it ready, escaped", () => {
    const html = projectsHtml([web, billing], texts, "");
    expect(html).toContain(`<li class="project-card state-NOT_INDEXED"><div class="project-head"><a class="project-name" href="p/web/">web</a>` +
      `<span class="badge warn-badge project-state">project.notIndexed</span></div><p class="project-hint">projects.notIndexedHint</p></li>`);
    expect(html).toContain(`<span class="badge warn-badge project-state">project.unavailable</span></div><p class="project-error">cannot open &lt;db&gt;</p></li>`);
    expect(html).not.toContain("project-stats");
  });

  it("shows a title as the link, with the name beside it, the default marked and the description below, escaped", () => {
    const core: ProjectInfo = { ...hr, name: "core", path: "p/core/", title: "Core <platform>", description: "The main codebase & its jobs.", default: true };
    const html = projectsHtml([core], texts, "");
    expect(html).toContain(`<a class="project-name" href="p/core/">Core &lt;platform&gt;</a><span class="project-id">core</span>` +
      `<span class="badge project-default" title="projects.defaultHint">projects.default</span></div><p class="project-description">The main codebase &amp; its jobs.</p>`);
    expect(projectsHtml([hr], texts, "")).not.toContain("project-id");
  });

  it("keeps the language in every link", () => {
    expect(projectsHtml([web], texts, "?q=x&lang=pt")).toContain(`href="p/web/?lang=pt"`);
    expect(projectsHtml([hr], texts, "?lang=pt")).toContain(`<a href="p/hr/query?lang=pt">`);
  });

  it("says when there is no project", () => {
    expect(projectsHtml([], texts, "")).toBe(`<p class="muted">projects.empty</p>`);
  });
});

describe("projectsSummary", () => {
  it("counts the projects, and the ready ones only when some are not", () => {
    expect(projectsSummary([hr], texts)).toBe(`projects.count{"count":1}`);
    expect(projectsSummary([hr, web, billing], texts)).toBe(`projects.count{"count":3} · projects.readyCount{"count":1}`);
  });
});

describe("projectMatches", () => {
  it("finds every word in the name, title or description, ignoring case", () => {
    const core: ProjectInfo = { ...hr, name: "core", title: "Core platform", description: "Payroll and billing jobs" };
    expect(projectMatches(core, "")).toBe(true);
    expect(projectMatches(core, "PLATFORM")).toBe(true);
    expect(projectMatches(core, "core  payroll")).toBe(true);
    expect(projectMatches(core, "core web")).toBe(false);
    expect(projectMatches(web, "we")).toBe(true);
  });
});
