import {api, errorMessage} from "../shared/api";
import {showBaseBar} from "../shared/banner";
import {esc} from "../shared/html";
import {formatAgo, formatDate, formatNumber, initI18n, t} from "../shared/i18n";
import type {ProjectList} from "../shared/project";
import {projectMatches, projectsHtml, projectsSummary} from "../shared/projects-view";

// The list of the server's projects, at the base path: each opens its own pages under `p/<name>/`.

/** From this many projects on, a filter over them shows. */
const FILTER_FROM = 6;

await (async () => {
  await initI18n();
  showBaseBar();
  const target = document.getElementById("projects")!;
  try {
    const { projects } = await api<ProjectList>("api/projects");
    target.innerHTML = projectsHtml(projects, { t, formatDate, formatAgo, formatNumber }, location.search);
    document.getElementById("projects-count")!.textContent = projectsSummary(projects, { t, formatDate, formatAgo, formatNumber });
    if (projects.length >= FILTER_FROM) setupFilter(target, projects);
  } catch (e) {
    target.innerHTML = `<p class="muted">${esc(t("error.message", { error: errorMessage(e) }))}</p>`;
  }
})();

function setupFilter(target: HTMLElement, projects: ProjectList["projects"]) {
  const input = document.querySelector<HTMLInputElement>("#projects-filter")!;
  const none = document.getElementById("projects-none")!;
  const cards = [...target.querySelectorAll<HTMLElement>("li.project-card")];
  input.hidden = false;
  input.addEventListener("input", () => {
    const filter = input.value.trim();
    let shown = 0;
    cards.forEach((card, i) => {
      card.hidden = !projectMatches(projects[i], filter);
      if (!card.hidden) shown++;
    });
    none.hidden = shown > 0;
    none.textContent = shown > 0 ? "" : t("projects.noMatch", { filter });
  });
}
