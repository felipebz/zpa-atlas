// The project a page belongs to when one server serves several projects. The server marks a project's pages with
// `<meta name="atlas-project">`; those pages live two folders below the base path (`<base>/p/<name>/`), where the
// sign-in and the list of projects are. Without the mark the page is at the base path and nothing changes.

import type {Count} from "./api";

/** One project of `api/projects`, as the server writes it; [path] is relative to the base path. */
export interface ProjectInfo {
  name: string;
  path: string;
  state: string;
  finishedAt: string | null;
  files: number | null;
  error: string | null;
  /** Present only when the project file has them. */
  title?: string;
  description?: string;
  /** Present, true, only on the project an MCP call without `project` reads. */
  default?: true;
  /** Present only on a ready project, from its run summary. */
  occurrencesByStatus?: Count[];
  parseProblems?: number;
  dictionary?: boolean;
  compilationSchema?: string | null;
}

export interface ProjectList {
  projects: ProjectInfo[];
}

/** The texts the project list needs, so that it can be built without the page's catalogs. */
export interface ProjectTexts {
  t(key: string, params?: { count?: number; [name: string]: string | number | null | undefined }): string;
  formatDate(iso: string): string;
}

/** The project the server marked this page with; null at the base path. */
export function currentProject(): string | null {
  return document.querySelector<HTMLMetaElement>('meta[name="atlas-project"]')?.content || null;
}

/** The title of this page's project when its file gives one, else its name; null at the base path. */
export function currentProjectTitle(): string | null {
  return document.querySelector<HTMLMetaElement>('meta[name="atlas-project-title"]')?.content || currentProject();
}

/** How a project is named to people: its title, else its name. */
export function projectLabel(project: Pick<ProjectInfo, "name" | "title">): string {
  return project.title || project.name;
}

/** From the folder of a page of [project] to the base path. */
export function toBase(project: string | null): string {
  return project ? "../../" : "";
}

/** [path], relative to the base path, as seen from this page. */
export function baseUrl(path: string): string {
  return toBase(currentProject()) + path;
}

/** The tab title of a page of [project]: the project first, so that tabs of several projects tell apart. */
export function projectTitle(project: string | null, title: string): string {
  return project ? `${project} · ${title}` : title;
}

/**
 * A file's path as its tab title shows it: the file name, which must survive a narrow tab, then its folder (empty at
 * the root). Paths use `/`.
 */
export function fileTitleParts(path: string): { name: string; folder: string } {
  const slash = path.lastIndexOf("/");
  return slash < 0 ? { name: path, folder: "" } : { name: path.slice(slash + 1), folder: path.slice(0, slash) };
}

/** Sets the tab title to [title], after the project of the page. */
export function setPageTitle(title: string) {
  document.title = projectTitle(currentProjectTitle(), title);
}

/** `?lang=…` when [search] has one, so that a link to another page keeps the language. */
export function langQuery(search: string) {
  const lang = new URLSearchParams(search).get("lang");
  return lang ? `?lang=${encodeURIComponent(lang)}` : "";
}

/** The home page of project [name], from a page of another project, keeping the language of [search]. */
export function otherProjectHref(name: string, search: string): string {
  return `../${encodeURIComponent(name)}/` + langQuery(search);
}

/** The mark of a project that has no index to answer from; null for a ready one. */
export function stateMark(project: Pick<ProjectInfo, "state">, texts: ProjectTexts): string | null {
  switch (project.state) {
    case "READY": return null;
    case "NOT_INDEXED": return texts.t("project.notIndexed");
    case "UNAVAILABLE": return texts.t("project.unavailable");
    default: return project.state;
  }
}
