# CLAUDE.md

Guidance for working in this repository.

## What this is

`com.intechcore.polarion.extension.github` - a Polarion ALM extension that creates work items from
the open issues and discussions of GitHub repositories. A user creates them on the page of the
project topic GitHub, in their own name. It builds on
the SBB `ch.sbb.polarion.extension.generic` framework (parent POM) and targets
**Polarion 2606 / Tomcat 11 / Jakarta EE 11**. The repository follows the layout of
`com.intechcore.polarion.extension.timesheet`.

Status: in development. The About page, the GitHub client, the repository settings, the import with
its REST endpoints, the page `Repositories` and the GitHub topic exist. A check on a running Polarion
and the first release are open.

No job creates work items, on purpose. A job runs as the system user `polarion`, which may not write
work items of a project under the default access rules of Polarion. The work items are created by
the user on the page, with the user's permissions. The only job, `github_watch.job`, reads and mails:
it writes nothing into Polarion.

## Build & verify

```bash
mvn clean package            # do NOT pass -s .mvn/settings.xml locally, it is for CI only
mvn clean install -P local-install-into-polarion   # needs POLARION_HOME, then restart Polarion
```

- The React UI build is **inherited from the generic parent** (its `ui-build-react-app` profile,
  activated by the presence of `ui/package.json`): it installs Node, runs `npm ci` + `npm run build`
  in `ui/`, and copies `ui/dist` to `src/main/resources/webapp/github-app/`. This pom carries no UI
  build of its own.
- **Tests** run on `mvn test`/`package`: Java via surefire (JUnit 5 + AssertJ + Mockito, inherited
  from the parent), and the frontend suite through the parent's test-phase execution.
  `-Dui.tests.skip=true` skips only the JS tests. Frontend tests live in `ui/test/**` and run in
  **Vitest browser mode** (a real Chromium via Playwright), with an istanbul **90%** gate on all
  four metrics, plus visual-regression references in `ui/test/expected/` (regenerate only with
  `npm run test:update:docker`). Playwright **e2e** (`ui/e2e/*.spec.js`, REST mocked via
  `page.route`) also runs in the build; skip it with `-Dui.tests.e2e.skip=true`.

UI dev loop (hot reload against a running Polarion):

```bash
cd ui
cp .env.local.template .env.local   # set VITE_BASE_URL and (optional) VITE_BEARER_TOKEN
npm run dev                          # http://localhost:5173/?feature=about
npx tsc --noEmit                     # type-check (vite build does NOT type-check)
```

## CI

GitHub Actions runs four workflows, the same as in the timesheet repository. Every job has a
timeout.

- `ci.yml`: `lint` (actionlint, zizmor), `build` (`mvn -s .mvn/settings.xml clean verify`, the
  `docs/openapi.json` check, SonarCloud), `pre-commit`, `conventional-commits`.
- `scorecard.yml`: OpenSSF Scorecard, weekly and on every push to `main`.
- `bump-version.yml`: dispatched by hand with `patch`, `minor` or `major`, on `main` or on a
  `release-v<major>` branch, and releases that branch. A release branch refuses `major`. It sets the release
  version, cuts the `CHANGELOG.md` section, commits, tags `v<version>` and pushes both to the branch with `PAT_TOKEN`.
- `release.yml`: runs on a `v*` tag. It publishes to Maven Central under
  `com.intechcore.polarion.extensions` with the Maven of the runner: central-publishing-maven-plugin
  0.12.0 builds a clean bundle under Maven 3.10 as well. It attests the files, creates the GitHub
  release in one call,
  and returns the branch of the tag to the next `-SNAPSHOT`. Only a release of `main` becomes the
  latest GitHub release.
- The `central-publishing` profile publishes a flattened pom (flatten-maven-plugin, mode `ossrh`).
  Central refuses a pom whose parent it cannot resolve, and generic 17 lives in JFrog only. The
  profile returns once Central has validated the bundle (`waitUntil=validated`), so a slow
  publication does not time out the release job.

The Polarion artifacts come from the Intechcore Nexus through the secrets `NEXUS_URL`,
`NEXUS_USERNAME` and `NEXUS_PASSWORD`.

**Release branches.** `main` builds against the current Polarion version. `release-v<major>`
carries the last major for the previous one: `release-v0` is Polarion 2606, cut from the commit
before `feat!: build against Polarion 2612`. A fix for both goes to `main` first, then as a
cherry-pick in a pull request to the release branch. The ruleset "Protect release branches"
guards `release-v*` as the default branch is guarded. CI runs on pull requests to either.

## Architecture

**Java** (`src/main/java/.../github/`)
- `GithubAppServlet` - a `GenericUiServlet` subclass serving the `github-app` webapp context, which
  holds the Vite bundle, the administration-menu icons and the generated `html/about.html`.
- `rest/GithubRestApplication` - the REST application. It registers the repository settings, the import
  controllers and the GitHub error mapper.
- `client/GithubClient` - reads the open issues, discussions and pull requests of a public repository
  and the check runs of a commit from the GitHub REST API. Anonymous access allows 60 requests per
  hour. `client/GithubToken` reads an optional token from the Polarion secret that
  `properties/GithubExtensionConfiguration` names (`token.secret`); it raises the limit to 5000. The
  client follows redirects only on the API host, so the token goes nowhere else. The search API's `status:failure` sees only commit statuses, not check runs,
  so the failed checks of a pull request cost one request each.
- `settings/RepositorySettings` - named settings under the feature `repositories`, one setting per
  repository, in the scope of a project only. `RepositorySettingsModel.validate()` runs before
  every save. The REST endpoints come from generic: `/settings/repositories/...`.
- `service/ImportService` - creates one work item per GitHub item, in one write transaction per
  work item. Pull requests (`ItemKind.PULL_REQUEST`) count only when a watched author opened them and
  a check run failed; `{{ CHECKS }}` names the failed checks. `GithubHtml` cleans the HTML GitHub
  renders for `{{ BODY }}` with Polarion's jsoup and gives uploaded images their stable URL. `TemplateRenderer` fills the `{name}` placeholders and escapes every value in HTML.
- `settings/ItemRule` - a rule of a block: what to compare (`RuleMatch`: label, issue type,
  category), the value, and either `skip` or a work item type with field values.
  `ImportService` resolves every rule against the project before the first request, applies the
  first matching one, and reports an item a rule leaves out as `SKIPPED`.
- `rest/controller/ImportInternalController` (`@Hidden`, `/internal`) and `ImportApiController`
  (`@Secured`, `/api`) - `POST /projects/{projectId}/repositories/{name}/import?dryRun=`. A dry run
  is the preview. `GithubClientExceptionMapper` answers a GitHub failure with 502, or 429 for the
  rate limit.
- `POST /projects/{projectId}/repositories/{name}/update` on the same controllers - updates the work
  items of the given URLs. `ImportService` compares an existing work item with what the settings and
  GitHub say now (title, description, type, the configured field values, the epic link) and reports
  `OUTDATED` with the differences; an update changes those and nothing else, never the URL key.
- `settings/UserMapping` - the Polarion users of GitHub logins, one setting with a fixed file under the
  feature `user-mapping`, global or per project. A project's own mapping replaces the global one. It
  has its own endpoints (`/user-mapping?scope=`), because generic saves a named setting of a project
  under a new file. `ImportService` assigns the work item of an issue or pull request to the users of
  its mapped assignees: it adds and removes only mapped users, unless the settings name an
  `assignee`, which the mapped assignees then replace.
- `settings/HiddenItems` - the URLs a project hides on its GitHub page, one setting per project under
  the feature `hidden-items`, apart from the repository settings. `POST /projects/{projectId}/hidden-items`
  changes it; `GET .../items` marks each entry with `hidden`.
- `GET /projects/{projectId}/items` on the same controllers - the dry run of every repository
  setting of the project, for the GitHub topic. A setting that fails reports its reason in
  `RepositoryState` and leaves the others readable.
- `job/GithubWatchJobUnitImpl` - `github_watch.job`: checks every repository setting with
  notifications in every project, takes the open items without a work item of the kinds turned on,
  and mails the users of the setting what `watch/NewItemsWatcher` finds new. The watcher keeps what it
  saw in memory; after a start it takes only the items of the last interval as new. `watch/SmtpMailer`
  sends through Polarion's `announcer.smtp.*` and registers the text handlers that Polarion 2606's
  Jakarta Activation lacks.
- `GithubNavigationExtender` - the topic GitHub in the navigation of a project, registered in
  `hivemodule.xml`. It opens `?feature=items`, as the administration entry `Issues and Discussions` does.
- `GithubClient` keeps every list it read for the property `cache.minutes`
  (`DEFAULT_CACHE_TIME`, 5 minutes); 0 keeps none. The cache serves every user, so it keeps only
  lists of public repositories: with a token the client asks `GET /repos/{owner}/{repo}` once per
  cache time, and a list read with the token of the user that depends on its permission (the
  advisories) never goes to the cache.
- `client/RequestToken` - the GitHub token a user keeps in the browser (`ui/src/services/githubToken.ts`).
  The page sends it in `X-GitHub-Token`; the import controllers run the request inside
  `RequestToken.with`. It goes before the token of the server. `client/UserTokens` keeps the last
  token of each Polarion user in memory for the server-side render of the widget (PDF, print); it
  forgets it on `DELETE /internal/github-token`, on a 401 from GitHub, and on a restart. The token
  check (`RequestToken.withoutKeeping`) keeps a token only once GitHub took it. The extension shares one
  client, `GithubClient.shared()`. Without a token a conditional request with `ETag` costs a request
  as well (checked against GitHub), so only the cache saves the 60 requests per hour.
  `GithubClient.forget` drops the lists of a repository for `?refresh=true` of the items endpoint,
  but only lists older than `REFRESH_PAUSE` (1 minute).
- `rest/controller/ProjectInternalController` and `ProjectApiController` - the work item types,
  link roles and fields of a project, for the dropdowns of the settings page.
- `widget/GithubItemsWidget` and `GithubItemsWidgetRenderer` - the Live Report widget. It embeds
  `?feature=items&widget=true` in an iframe, with its settings in the query string, which
  `ui/src/services/pageOptions.ts` reads. `src/main/resources/js/widget-height.js` resizes the iframe
  from the height the page posts (`useIframeAutoHeight`); `ui/test/widgetHeight.test.ts` drives that
  file, which the Docker test run mounts into the container. For a PDF export or a print
  (`RichTextRenderTarget`) the renderer writes `ItemsTableHtml` instead: the table read on the server
  through `service/ProjectItemsReader`, which the items endpoint uses as well.
- `META-INF/hivemodule.xml` - the administration entries. Each opens the SPA at `?feature=<id>`.

**React** (`ui/`) - Vite + React 19 + TypeScript SPA on `@sbb-polarion/react-sbb-polarion` (RSP),
served from the `github-app` webapp. One app, page selected by `?feature=`; an unknown or missing
feature falls back to About.
- `pages/Repositories.tsx` - the settings page of a project, on RSP's `ConfigurationsPane`,
  `ConfigurationButtons` and `RevisionsTable`. `components/ItemSettingsForm.tsx` is the block for
  issues or discussions. `services/settings.ts` holds the REST calls.
- `pages/Items.tsx` - the GitHub topic and the administration entry: the items of all repository
  settings, the filters (`services/itemFilters.ts`, in the browser), and `Create work items`, which
  sends the selected URLs to the import endpoint, one request per repository setting. It reads the
  items one setting per request, three at a time (`services/eachLimited.ts`), and shows the progress.
- `components/RulesEditor.tsx` and `components/FieldValues.tsx` - the rules of a block and the
  field value rows, which the block and every rule share. `Repositories` serves all their requests
  for the fields of one work item type from one request.
- `components/ItemCells.tsx` - the cells of the items table: the item with its number as the link,
  the labels in their GitHub colors, the state and the work item with Font Awesome or Polarion icons.
  `main.tsx` sets `config.autoAddCss = false` and imports the Font Awesome stylesheet, because a
  `<style>` added at run time needs `'unsafe-inline'` in a Content Security Policy. The tests list the
  Font Awesome packages in `optimizeDeps`: otherwise Vite finds them mid-run and the browser page of
  a test file never gets ready.
- `services/useRemote.ts` - REST hook. **The UI always calls `/internal/*` (in-session); external
  callers use `/api/*` with a bearer token.**

Webapp contexts must be declared in `src/main/resources/plugin.xml` - adding a
`webapp/<name>/WEB-INF/web.xml` is not enough. An administration URL must point at a real file
(`.../ui/app/index.html?...`), not the directory.

## Conventions & gotchas

- **Jakarta, not javax.** `src/` must stay free of `javax.*` EE imports. `web.xml` descriptors use
  the Jakarta `web-app_6_1.xsd`.
- **Don't hardcode `Require-Bundle`** in `META-INF/MANIFEST.MF`. The generic parent supplies the
  list. Add a bundle through `maven-jar-plugin.Require-Bundle` in the pom.
- **No new runtime dependency without need.** The GitHub client uses `java.net.http` and the
  Jackson that Polarion ships. `polarion-compatibility-maven-plugin` checks every nested jar.
- **Built SPA is git-ignored** (`webapp/github-app/app/`), along with `ui/node*`, `ui/dist`,
  `ui/.env*.local`. `ui/package-lock.json` IS committed.
- **Build-log noise is treated as an error.** `ui/.npmrc` and the `customLogger` in
  `vite.config.js` filter known noise. Keep both filters narrow.
- **OpenAPI**: `docs/openapi.json` is regenerated on build, and CI fails when the build changes it.
- **Commits**: a pre-commit hook requires `user.email` to match
  `firstname.lastname@intechcore.com`.

- **The Lucene index does not hold hyperlinks.** `tracker-hivemodule.xml` of
  `com.polarion.alm.tracker` lists the indexed work item fields, and `hyperlinks` is not one of
  them. The import finds its work items with an `SQL:(...)` query on `STRUCT_WORKITEM_HYPERLINKS`
  or `CF_WORKITEM`. Every value in that SQL passes `sqlLiteral`, which allows no quote.
- **Generic reads a field back in another form than it writes it.** An option comes back by its
  name, a date and time without the `T`. `service/FieldValues` compares the raw value of a work
  item with the string of a setting, read as the type of that value.
- **Mockito: re-stubbing with `when(...)` runs the old answer once.** Use `doAnswer(...).when(...)`
  to replace an answer that has a side effect.

- **A setting without a repository is a draft.** RSP's `ConfigurationsPane` creates a setting by
  its name alone, and generic then saves the default values. `RepositorySettings.beforeSave`
  therefore validates only a setting that names a repository. The import validates always.
- **RSP's dropdown hides the `<select>` that carries the `id`** and draws its trigger in the next
  sibling. A test reads the shown value from `#id + .searchable-dropdown .sd-trigger`, and picks an
  option with `mousedown`, not `click`.
- **A save reloads the setting.** `reloadNames` answers before the content arrives, so a test that
  edits right after a save races the reload.

- **Every state of a page has a visual reference.** `ui/test/*.visual.test.tsx` holds one test per
  state: loaded, empty, error, outside a project, and each step of a flow. `test/captureApp.ts`
  captures the app at its natural height. A new state of a page comes with its reference, generated
  with `npm run test:update:docker` and looked at before the commit.
- **An error message goes through `components/ErrorNotice`.** RSP styles `.alert` only inside
  `.notifications`. A bare `<div class="alert alert-error">` renders as plain text, and only a
  visual reference shows it.

- **GitHub fields are read loosely.** `GithubItem` takes `type` and `category` as `Object` and reads
  the name out of them. One item with an unexpected shape would otherwise fail the whole list.
- **RSP's dropdown carries its `aria-label` twice**, on the hidden `<select>` and on the trigger. A
  test addresses the trigger: `input.sd-trigger[aria-label="..."]`.

- **Integration tests replace Polarion, nothing else.** `integration/FakePolarion` reads the two SQL
  shapes of `ImportService.findExisting` with regular expressions and throws on anything else. A
  change of that SQL has to change the fake in the same commit, and the test then shows the new
  shape. `FakeGithub` answers from `src/test/resources/github/*.json`, which follow real GitHub
  answers. `InMemorySettingsService` keeps a revision counter shared by all instances: generic caches
  setting names by location and revision across instances.

## Review focus

- A GitHub response is external input. Text from it reaches a work item only through the template
  code, never as raw HTML.
- An import must not create a second work item for one issue or discussion.
- Every action in a workflow is pinned by commit SHA.
