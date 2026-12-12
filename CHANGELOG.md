# Changelog

All notable changes to this project are documented here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and the project uses
[Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [1.0.1] - 2026-12-12

- Maintenance release: dependency and CI updates.

## [1.0.0] - 2026-12-08

### Changed
- **Breaking:** the extension requires Polarion 2612. It builds on
  `ch.sbb.polarion.extension.generic` 17.0.1. Polarion 2606 gets fixes in the 0.4.x releases.

## [0.4.0] - 2026-10-23

### Added
- The page `User Mapping` maps GitHub logins to Polarion users, globally or for a project. The
  import assigns a work item to the mapped users of the GitHub assignees, and an update adds and
  removes them as the assignees change on GitHub.
- The GitHub page reads its repositories three at a time and shows the progress. The table fills
  as each repository arrives. Create and Update work items show their progress as well.

### Fixed
- A filter of the GitHub page with every value chosen shows All. Before, it showed a chip per value
  and grew as tall as the list.

## [0.3.0] - 2026-10-16

### Added
- A user may read GitHub with their own token, kept in the browser and sent with each request.
  The button `GitHub token` opens a dialog for it, on the GitHub page and in the widget.
- The server keeps the token of each user in memory for the PDF export of the widget, until the
  user removes it, GitHub refuses it or Polarion restarts.
- The property `cache.minutes` sets how long the server keeps a list read from GitHub. `0` keeps
  none.
- The widget can say below its table how long the report took.
- The link to a work item finds it by its ID or title, and shows it with the icon of its type and
  its title.

### Changed
- The cache keeps the lists of public repositories only. A private repository is read again on
  every request.
- Renovate offers a new TypeScript major on the Dependency Dashboard for approval instead of a pull
  request. TypeScript 7 waits for typescript-eslint, whose peer range ends below 6.1.

### Fixed
- An error of GitHub shows the reason GitHub gives, as the token policy of an organization.
- The changelog scripts of the release take only `Unreleased` and a release version for the link
  of a section. A numbered link such as `[1]:` inside an entry cut the release section and its
  notes short.
- The end-to-end tests pass with a dev token in `ui/.env.local`. The token switched the app to
  `/api`, past every mock of the tests, so all but one failed on a developer machine.
- A notification mail that fails no longer drops its items. The watch job remembered them as
  seen before the mail went out, so after an SMTP outage, or with no recipient address, they were
  never mailed. They now stay new until a mail with them is sent.
- After an update, the row of an item shows the work item as it is now: its type, status and
  assignees, as after a creation.

## [0.2.0] - 2026-10-09

### Added
- The field values offer all fields that take a value, enumerations with several values included.
  An enumeration field shows its options in a dropdown.
- `Copy` on the Repositories page copies the saved setting under a new name, to edit the copy.
- The assignee in the field values offers the enabled users of the project in a dropdown.
- Every field value gets the control of its type: boolean, number, currency, date, time, date and
  time, duration, text and rich text.

### Fixed
- A work item with an enumeration, a date and time or a number in its field values no longer shows
  as outdated when it holds the value of the settings. The values compare as their type.
- An enumeration of all work item types offers only the options of the selected type.
- The field values no longer offer the built-in references to one user, which generic cannot set.
- The field values offer the categories of a work item, from the categories of the project.
- The widget reads only its repositories from GitHub, and shows them in the order of its settings.
  The other settings of the project no longer show their errors in it.

## [0.1.0] - 2026-10-08

### Added
- The extension skeleton: the administration entry with the About page, and the REST API base.
- A client that reads the open issues and discussions of a public GitHub repository.
- Repository settings per project: the repository, the short name, and how issues and discussions
  become work items. The settings REST endpoints store and validate them.
- The import: one work item per open issue or discussion, with the title and description from the
  templates, the configured field values and the link to the epic. A work item keeps the GitHub
  URL, and the import skips an item that a work item holds already.
- The REST endpoint `POST /projects/{projectId}/repositories/{name}/import`, with a dry run and an
  optional list of URLs.
- The administration page `Repositories`, in the administration of a project. It edits the
  repository settings: the work item type, the templates, where the GitHub URL is kept, the epic
  link and the field values, for issues and discussions each.
- The topic `GitHub` in the navigation of a project, and the same page in its administration. It
  lists the open issues and discussions of all repositories of the project with the state of their
  work items, filters them by repository, kind, GitHub type, work item type, assignee and state, and
  creates work items for the selected ones in the name of the user.
- Work items that no longer show what the settings and GitHub say are marked `Out of date`, with what
  differs. `Update work items` updates the selected ones; the URL a work item keeps never changes.
- A cache of five minutes for the lists read from GitHub, shared by all pages and users. The button
  `Update from GitHub` reads GitHub again, at most once a minute per repository.
- Rules in the repository settings. A rule gives the issues with a label or an issue type, and the
  discussions with a label or a category, another work item type and field values, or leaves them
  out of the import. The first matching rule applies.
- The placeholders `{{ LABELS }}`, `{{ TYPE }}` and `{{ CATEGORY }}` for the title and description templates.
- Placeholders take the form `{{ NAME }}`. A name ignores case, underscores and inner spaces. Saving a
  setting and the import refuse an unknown placeholder and the earlier form `{name}`.
- The gear in the header of the items table hides and moves its columns. The browser keeps the layout.
- The status of a work item shows with its icon. An item without a work item leaves the column empty.
- An item can be hidden on the GitHub page for the whole project, and `Show hidden items` in the table settings lists it again.
- A rule can match the author of an item, for example `renovate[bot]`.
- Pull requests with failed checks: the open pull requests of watched authors, by default
  `renovate[bot]`, whose check runs failed. They become work items like issues, and the placeholder
  `{{ CHECKS }}` names the failed checks.
- `{{ BODY }}` brings the body of an item as rich text: the HTML GitHub renders for its Markdown,
  with only safe elements and attributes. Uploaded images keep their stable GitHub URL.
- The README explains how to add the topic `GitHub` to the topics of a project.
- The Live Report widget **GitHub Items**: the table of the topic in a page, with preset
  repositories, kinds, states and columns, the filters optionally hidden, and creating work items
  only when its settings allow it.
- The widget picks its repositories from a list of the settings of the project, through the
  enumeration `@GitHubRepositories`. A widget without a repository asks for them instead of showing
  every repository.
- A PDF export or a print of a page shows the table of the widget, read on the server, instead of
  an empty frame.
- Security advisories in triage, drafted or published become work items like issues, with the
  placeholders `{{ GHSA }}`, `{{ SEVERITY }}`, `{{ CVSS }}` and `{{ CWE }}`, and the watch job can mail them.
- The job `github_watch.job` mails the users of a repository setting its new issues, discussions and
  pull requests with failed checks, each kind turned on per setting, every 15 minutes by default.
- An optional GitHub token, read from a Polarion secret named by the property `token.secret`, raises
  the GitHub limit from 60 to 5000 requests per hour. The README lists the minimal requirements.
