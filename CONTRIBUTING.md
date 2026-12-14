# Contributing

Thank you for your interest in ZPA Atlas.

## Keep your code private

Atlas reads proprietary code, so be careful what you paste into an issue. Never paste your own packages, tables,
schemas, file paths or index files. Reduce the problem to a small example with invented names (`SHOP`, `HR`,
`pack_orders`, `save_line`) that still shows it, and paste that.

## Reporting a bug

[Open a bug report](https://github.com/felipebz/zpa-atlas/issues/new?template=bug_report.yml). It asks for:

- the Atlas version (release, image tag or commit) and how you ran it: `index`, `serve`, the page, an MCP client;
- the command or the request;
- a small PL/SQL or SQL example that shows the problem;
- what you expected, and what Atlas answered.

Report a vulnerability privately, as [SECURITY.md](SECURITY.md) explains, never in a public issue.

## Suggesting a feature

[Open a feature request](https://github.com/felipebz/zpa-atlas/issues/new?template=feature_request.yml): the question
you want Atlas to answer, how you answer it today, and an invented example.

## Pull requests

Pull requests for new features are not accepted for now: Atlas has limited resources to maintain them. Open an issue
to discuss the idea instead.

Pull requests for small bug fixes are welcome. Describe the bug and how to reproduce it, and add a test that fails
without the fix.

A wrong answer often comes from how ZPA parses or resolves the code rather than from Atlas. That part belongs in
[ZPA](https://github.com/felipebz/zpa), not in a workaround here.

## Building

Requires JDK 25 (pinned in `.java-version`).

    ./gradlew build

`build` compiles every module, runs the tests, builds the web page and checks the license headers. To build against a
local ZPA checkout, add `-PzpaLocalPath=../zpa`. [docs/development.md](docs/development.md) describes the modules.

Conventions:

- Every Kotlin source file starts with the license header of [LICENSE_HEADER](LICENSE_HEADER). Run
  `./gradlew spotlessApply` to add it.
- Tests use invented names, and a fixture of their own rather than changing a shared one whose counts other tests
  check.
- Commit messages are one line, in the [Conventional Commits](https://www.conventionalcommits.org/) form: `fix(cli):
  ...`, `feat(server): ...`, `docs: ...`. The release version is computed from them.

## Code of conduct

This project follows a [code of conduct](CODE_OF_CONDUCT.md). Please read it before contributing.

## License

By contributing, you agree to license your contributions under the [Apache License, Version 2.0](LICENSE).
