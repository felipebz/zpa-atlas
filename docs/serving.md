# Serving

`zpa-atlas serve` serves an index as a web page, a JSON API and an MCP endpoint for agents.

```sh
zpa-atlas serve --db <file.db> [--sources <dir>] [--port 8080]
zpa-atlas serve --projects <folder> [--default-project <name>]
```

| Option | What it does |
|---|---|
| `--db` | The index to serve. |
| `--sources` | Where the page reads the code from: the folder the index was made from. Without it, the page shows no code. |
| `--projects` | A folder of project files, served together: see [Serving several projects](#serving-several-projects). |
| `--host`, `--port` | Where to listen. Default: `127.0.0.1`, `8080`. |
| `--tab-width` | How wide the page shows a tab: 2, 4 or 8 (default). A project file's `tabWidth` wins. |
| `--base-path` | Serve everything under a path, such as `/atlas`: see [Serving under a base path](#serving-under-a-base-path). |
| `--allowed-host` | More host names the server accepts, besides `localhost`, `127.0.0.1` and `[::1]`: see [Reaching the server by another name](#reaching-the-server-by-another-name). |
| `--metrics-port` | Serve Prometheus metrics at `/metrics` on a listener of their own: see [Metrics](#metrics). Default: none. |
| `--oidc-…`, `--public-url` | Authentication; without them there is none. See [Authentication](authentication.md). |

- Every option can also come from the environment: `ZPA_ATLAS_` and the option's name in upper case, with `_` for `-`
  (`ZPA_ATLAS_DB` for `--db`). The command line wins.
- **Without authentication, anyone who reaches the port reads the index and the sources.** Keep the default host,
  `127.0.0.1`, or set up [authentication](authentication.md).
- Exit codes: 0 success, 2 invalid usage, 3 execution failure.
- In a container: see [Running in a container](container.md).

Open http://127.0.0.1:8080 for the page; [What Atlas answers](answers.md) shows what it holds.

## Agents (MCP)

The server answers MCP at `/mcp` (Streamable HTTP), with read-only tools that give the same answers as the page. Add
`http://127.0.0.1:8080/mcp` to your MCP client as an HTTP server; each tool describes itself to the agent.

Agents reach it by a name the server accepts, as the page does: see
[Reaching the server by another name](#reaching-the-server-by-another-name). With authentication, the agents sign in
too: see [Connect an agent](authentication.md#3-connect-an-agent).

Each agent that connects opens a session. At most 1,000 are open at once, and one closes after 10 minutes without a
request; past that many, a new agent is refused with 503 until a session closes, and the agents already connected
keep working.

## Reaching the server by another name

The server answers only requests addressed to `localhost`, `127.0.0.1`, `[::1]`, the host of `--public-url` and the
names of `--allowed-host`; it refuses any other `Host` with 403, the page, `/api` and `/mcp` alike. This keeps a web
page of another site from reading it through a name made to point at this machine (DNS rebinding). `/health` answers
any name, so that an orchestrator can probe the server at its address.

When browsers or agents reach the server by another name (the machine's name on the network, its address, a
proxy's host), give that name with `--allowed-host`, without scheme or port:

```sh
zpa-atlas serve --db atlas.db --sources src --host 0.0.0.0 --allowed-host atlas.lan,10.0.0.5
```

## Serving under a base path

Several applications can share one host behind a reverse proxy, each under its own path. `--base-path /atlas` serves
everything under `/atlas/`: the pages, `/atlas/api/…`, `/atlas/mcp` and `/atlas/health`.

**The proxy must pass the path unchanged:** the server expects `/atlas/api/run`, not `/api/run`. With nginx:

```nginx
# proxy_pass without a path: the request's path reaches the server as it came
location = /atlas {
    proxy_pass http://127.0.0.1:8080;
    proxy_set_header Host $http_host;
}
location /atlas/ {
    proxy_pass http://127.0.0.1:8080;
    proxy_set_header Host $http_host;
    proxy_http_version 1.1;
    # /atlas/mcp streams events: pass them as they come, and keep a quiet stream open
    proxy_buffering off;
    proxy_read_timeout 1h;
}
```

Pass the `Host` header, and name the host with `--allowed-host` (or with `--public-url`, when authentication is
on). With authentication, `--public-url` includes the base path, such as `https://atlas.example.com/atlas`; see
[Run the server](authentication.md#2-run-the-server).

## Serving several projects

`serve --projects <folder>` serves every [project file](indexing.md#project-files) in the folder, each with its own
index and sources. The folder is read at startup: adding or removing a project takes a restart, but re-indexing one
does not.

| URL | What |
|---|---|
| `/` | The list of projects, with the date of each index. |
| `/p/<name>/` | The project's pages, with a picker to switch project. |
| `/mcp` | One MCP endpoint for every project: each tool takes the project's name. |
| `/health` | 200 when the index of every indexed project opens. |

- A project not indexed yet is listed, and its pages answer once `index --project` has written its index.
- `--default-project <name>` lets agents leave the project out; every answer then says which project it read, since a
  fork shares most names with its origin and a wrong one would look right.
- With authentication, one sign-in covers every project.

## Metrics

`--metrics-port 9090` serves Prometheus metrics at `http://<host>:9090/metrics`, on the same `--host` as the server,
in a listener of its own: no authentication and no base path, so a scraper needs no token. Without the option nothing
is exposed.

**Do not publish the metrics port.** It answers anyone who reaches it. Route only the server's port through the proxy
or the ingress, and let Prometheus reach the metrics port from inside the network.

A proxy in front of the server already sees each request's host, status and time. The server adds what only it knows:

| Metric | Labels | What |
|---|---|---|
| `atlas_http_server_requests_seconds` (histogram) | `route`, `method`, `status` | Requests and their time. `route` is the route's template, such as `/api/source`, never the path asked for; a request no route takes is `unmatched`. |
| `atlas_mcp_tool_calls_total` | `tool`, `outcome` | MCP tool calls: `ok`, `invalid_arguments` (an argument refused), `refused` (an unknown entity or project, a query too long, an impact graph too large, an index of another schema version, a busy server) or `error` (an unexpected failure). |
| `atlas_mcp_tool_duration_seconds` (histogram) | `tool` | How long the tool calls took. |
| `atlas_mcp_results_cut_total` | `tool` | Answers cut to fit the size limit (`cutForSize`): agents may be missing rows. |
| `atlas_index_info` | `project`, `schema_version`, `atlas_version`, `zpa_version` | 1, for the index each project serves. |
| `atlas_index_finished_timestamp_seconds` | `project` | When the served index was written: alert on an old one, and see a new one arrive. |
| `atlas_index_open_failures_total` | `project` | Times the index did not open or was of another schema version, as when `/health` answers 503. |
| `atlas_index_answers_active`, `atlas_index_answers_waiting` | | API answers and tool calls reading an index now, and those waiting for a thread to: a waiting count that stays up means the server is short of threads. |
| `atlas_auth_events_total` | `kind`, `outcome` | With authentication only. `kind`: `page_login`, `bearer_token`, `session_refresh`; `outcome`: `accepted`, `refused`, `unavailable` (the identity provider could not be reached). |
| `atlas_build_info` | `version`, `revision` | 1, for the build of the server. |

The JVM's and the process's own metrics (`jvm_…`, `process_…`, `system_…`) come too. No label holds a key, a path, a
searched text or a user. `project` is the project's name, or `default` with `--db`.

The index metrics are those of the last request that read the index: the server opens the file for each request, and
nothing is read for a scrape. After a re-index, they change with the next request; `/health` counts, so a probe keeps
them current. They appear once the index has been read.
