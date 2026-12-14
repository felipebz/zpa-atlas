import {defineConfig} from "vite";

/** The pages the server also answers by their name alone (`entity?key=…`), as the pages link to them. */
const PAGES = ["entity", "file", "query", "impact", "text", "coverage", "projects"];

export default defineConfig({
  base: "./",
  plugins: [{
    name: "pages-by-name",
    configureServer(server) {
      server.middlewares.use((incoming, _response, next) => {
        const request = incoming as { url?: string };
        const [path, query] = (request.url ?? "").split(/\?(.*)/s);
        const page = path.slice(path.lastIndexOf("/") + 1);
        if (PAGES.includes(page)) request.url = `${path}.html${query === undefined ? "" : "?" + query}`;
        next();
      });
    }
  }],
  build: {
    outDir: "../build/web-bundle",
    emptyOutDir: true,
    // The Content-Security-Policy of the server allows no `data:` image, so the icons stay files.
    assetsInlineLimit: (file) => (/favicon(-dark)?\.svg$/.test(file) ? false : undefined),
    rollupOptions: {
      input: ["index.html", "entity.html", "file.html", "query.html", "impact.html", "text.html", "coverage.html", "projects.html"]
    }
  },
  server: {
    // `zpa-atlas serve` on its default port.
    proxy: { "/api": "http://127.0.0.1:8080" }
  }
});
