package com.intechcore.polarion.extension.github.integration;

import ch.sbb.polarion.extension.generic.context.CurrentContextConfig;
import ch.sbb.polarion.extension.generic.context.CurrentContextExtension;
import ch.sbb.polarion.extension.generic.rest.controller.settings.NamedSettingsInternalController;
import ch.sbb.polarion.extension.generic.rest.model.ErrorEntity;
import ch.sbb.polarion.extension.generic.settings.GenericNamedSettings;
import ch.sbb.polarion.extension.generic.settings.NamedSettingsRegistry;
import ch.sbb.polarion.extension.generic.util.ScopeUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.intechcore.polarion.extension.github.client.GithubClient;
import com.intechcore.polarion.extension.github.client.GithubClientException;
import com.intechcore.polarion.extension.github.rest.controller.ImportApiController;
import com.intechcore.polarion.extension.github.rest.controller.ImportInternalController;
import com.intechcore.polarion.extension.github.rest.controller.UserMappingInternalController;
import com.intechcore.polarion.extension.github.rest.exception.GithubClientExceptionMapper;
import com.intechcore.polarion.extension.github.rest.model.HideRequest;
import com.intechcore.polarion.extension.github.rest.model.ImportRequest;
import com.intechcore.polarion.extension.github.rest.model.ProjectItems;
import com.intechcore.polarion.extension.github.rest.model.RepositoryState;
import com.intechcore.polarion.extension.github.service.ImportEntry;
import com.intechcore.polarion.extension.github.service.ImportResult;
import com.intechcore.polarion.extension.github.service.ImportService;
import com.intechcore.polarion.extension.github.service.ImportStatus;
import com.intechcore.polarion.extension.github.service.WriteTransaction;
import com.intechcore.polarion.extension.github.settings.HiddenItems;
import com.intechcore.polarion.extension.github.settings.RepositorySettings;
import com.intechcore.polarion.extension.github.settings.UserLink;
import com.intechcore.polarion.extension.github.settings.UserMapping;
import com.intechcore.polarion.extension.github.settings.UserMappingModel;
import com.polarion.subterra.base.location.Location;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import java.util.Iterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mockStatic;

/**
 * Runs the import end to end, as the pages and the job drive it: the settings go in as JSON through
 * the settings endpoint of generic, the import endpoint runs the real import, the client
 * talks HTTP to a server that answers like GitHub, and the work items land in an in-memory Polarion
 * whose search reads the SQL the import sends. Only Polarion itself is replaced, so these run in CI.
 */
@ExtendWith(CurrentContextExtension.class)
@CurrentContextConfig("github")
class ImportIntegrationTest {

    private static final String SCOPE = "project/elibrary/";
    private static final String ISSUES = "https://github.com/acme/tool/issues/";

    private FakeGithub github;
    private FakePolarion polarion;
    private MockedStatic<ScopeUtils> scopeUtils;
    private RepositorySettings repositorySettings;
    private HiddenItems hiddenItems;
    private UserMapping userMapping;
    private NamedSettingsInternalController settingsEndpoint;
    private ImportInternalController importEndpoint;
    private ImportService importService;

    @BeforeEach
    void setUp() {
        github = new FakeGithub();
        polarion = new FakePolarion(Set.of("task", "defect", "changerequest", "question"), Set.of("parent", "relates_to"));

        // The project folder is the one thing generic asks the running platform for.
        scopeUtils = mockStatic(ScopeUtils.class, Mockito.CALLS_REAL_METHODS);
        scopeUtils.when(() -> ScopeUtils.getContextLocationByProject(FakePolarion.PROJECT))
                .thenReturn(Location.getLocation("default:/Demo Projects/elibrary"));

        repositorySettings = new RepositorySettings(new InMemorySettingsService());
        hiddenItems = new HiddenItems(new InMemorySettingsService());
        userMapping = new UserMapping(new InMemorySettingsService());
        // replaceAll() swaps in this test's instance even when another test left an equal one behind
        replaceRegisteredSettings(RepositorySettings.FEATURE_NAME, repositorySettings);
        settingsEndpoint = new NamedSettingsInternalController(polarion.polarionService);

        importService = new ImportService(polarion.polarionService, new GithubClient(github.url()), new WriteTransaction() {
            @Override
            public <T> T execute(Supplier<T> action) {
                return action.get();
            }
        }, userMapping);
        importEndpoint = new ImportInternalController(polarion.polarionService, repositorySettings, importService, hiddenItems);
    }

    @AfterEach
    void tearDown() {
        replaceRegisteredSettings(RepositorySettings.FEATURE_NAME, null);
        scopeUtils.close();
        github.close();
    }

    /** Saves a repository setting the way the Repositories page does. */
    private void saveSetting(String name, String json) {
        settingsEndpoint.saveSetting(RepositorySettings.FEATURE_NAME, name, SCOPE, json);
    }

    private static List<String> outcome(ImportResult result) {
        return result.getEntries().stream().map(entry -> entry.getKind() + " " + entry.getNumber() + " " + entry.getStatus()).toList();
    }

    private static final String ISSUES_AND_DISCUSSIONS = """
            {
              "repository": "acme/tool",
              "shortName": "Tool",
              "issues": {
                "enabled": true,
                "workItemType": "task",
                "titleTemplate": "[GitHub] {{ SHORT_NAME }} : {{ TITLE }}",
                "descriptionTemplate": "<a href=\\"{{ URL }}\\">{{ URL }}</a><div>{{ BODY }}</div>",
                "duplicateKey": "HYPERLINK",
                "epicId": "EL-1",
                "epicLinkRole": "parent",
                "fields": {"severity": "minor", "component": "core"},
                "rules": [
                  {"match": "LABEL", "value": "wontfix", "skip": true},
                  {"match": "TYPE", "value": "bug", "workItemType": "defect", "fields": {"severity": "major"}},
                  {"match": "LABEL", "value": "enhancement", "workItemType": "changerequest"}
                ]
              },
              "discussions": {
                "enabled": true,
                "workItemType": "task",
                "titleTemplate": "[GitHub discussion] {{ SHORT_NAME }} : {{ CATEGORY }} : {{ TITLE }}",
                "rules": [{"match": "CATEGORY", "value": "Q&A", "workItemType": "question"}]
              }
            }""";

    @Test
    void aDryRunListsTheOpenItemsOfBothPagesAndCreatesNothing() {
        saveSetting("tool", ISSUES_AND_DISCUSSIONS);

        ImportResult result = importEndpoint.importRepository(FakePolarion.PROJECT, "tool", true, null, null);

        // The pull request and the closed discussion stay out. The rule leaves the "WontFix" issue out.
        assertThat(outcome(result)).containsExactly(
                "ISSUE 7 NEW", "ISSUE 9 SKIPPED", "ISSUE 10 NEW", "DISCUSSION 30 NEW");
        assertThat(result.getEntries().get(1).getMessage()).isEqualTo("by the rule Label = wontfix");
        assertThat(polarion.saved).isEmpty();
        assertThat(github.requests()).containsExactly(
                "/repos/acme/tool/issues?state=open&per_page=100",
                "/repos/acme/tool/issues?state=open&per_page=100&page=2",
                "/repos/acme/tool/discussions?per_page=100");
    }

    @Test
    void anImportCreatesTheWorkItemsAndTheNextRunFindsThem() {
        saveSetting("tool", ISSUES_AND_DISCUSSIONS);

        ImportResult first = importEndpoint.importRepository(FakePolarion.PROJECT, "tool", false, null, null);

        assertThat(outcome(first)).containsExactly(
                "ISSUE 7 CREATED", "ISSUE 9 SKIPPED", "ISSUE 10 CREATED", "DISCUSSION 30 CREATED");
        assertThat(polarion.saved).hasSize(3);
        // The page shows the status and assignee the new work item got on save, without another read.
        assertThat(first.getEntries().get(0).getWorkItemStatus()).isEqualTo("Open");
        assertThat(first.getEntries().get(0).getWorkItemAssignees()).containsExactly("Rob Project");

        FakePolarion.WorkItem bug = polarion.saved.get(0);
        assertThat(bug.type).isEqualTo("defect");
        assertThat(bug.title).isEqualTo("[GitHub] Tool : Crash on start");
        assertThat(bug.description.getContent()).isEqualTo(
                "<a href=\"" + ISSUES + "7\">" + ISSUES + "7</a><div><p>It crashes <b>at once</b>.</p></div>");
        assertThat(bug.hyperlinks).containsExactly(ISSUES + "7");
        assertThat(bug.fields).containsEntry("severity", "major").containsEntry("component", "core");
        assertThat(bug.links).containsExactly("parent:EL-1");

        FakePolarion.WorkItem enhancement = polarion.saved.get(1);
        assertThat(enhancement.type).isEqualTo("changerequest");
        assertThat(enhancement.fields).containsEntry("severity", "minor");

        FakePolarion.WorkItem discussion = polarion.saved.get(2);
        assertThat(discussion.type).isEqualTo("question");
        assertThat(discussion.title).isEqualTo("[GitHub discussion] Tool : Q&A : How to configure");
        assertThat(discussion.description.getContent()).isEqualTo(
                "<a href=\"https://github.com/acme/tool/discussions/30\">https://github.com/acme/tool/discussions/30</a>");

        ImportResult second = importEndpoint.importRepository(FakePolarion.PROJECT, "tool", false, null, null);

        assertThat(outcome(second)).containsExactly(
                "ISSUE 7 EXISTS", "ISSUE 9 SKIPPED", "ISSUE 10 EXISTS", "DISCUSSION 30 EXISTS");
        assertThat(second.getEntries()).extracting(ImportEntry::getWorkItemId).containsExactly("EL-100", null, "EL-101", "EL-102");
        assertThat(polarion.saved).hasSize(3);
    }

    @Test
    void aChangedSettingMarksTheWorkItemsOutdatedAndAnUpdateFixesThem() {
        saveSetting("tool", ISSUES_AND_DISCUSSIONS);
        importEndpoint.importRepository(FakePolarion.PROJECT, "tool", false, new ImportRequest(List.of(ISSUES + "7", ISSUES + "10")), null);
        assertThat(outcome(importEndpoint.importRepository(FakePolarion.PROJECT, "tool", true, null, null)))
                .contains("ISSUE 7 EXISTS", "ISSUE 10 EXISTS");

        // The title template and a field value change, as an administrator would change them.
        saveSetting("tool", ISSUES_AND_DISCUSSIONS
                .replace("\"titleTemplate\": \"[GitHub] {{ SHORT_NAME }} : {{ TITLE }}\"", "\"titleTemplate\": \"{{ SHORT_NAME }} #{{ NUMBER }}: {{ TITLE }}\"")
                .replace("\"component\": \"core\"", "\"component\": \"ui\""));

        ProjectItems items = importEndpoint.getItems(FakePolarion.PROJECT, false, null, null);
        ImportEntry outdated = items.getEntries().get(0);
        assertThat(outdated.getStatus()).isEqualTo(ImportStatus.OUTDATED);
        assertThat(outdated.getMessage()).isEqualTo("differs in title, component");

        ImportResult update = importEndpoint.updateRepository(FakePolarion.PROJECT, "tool", new ImportRequest(List.of(ISSUES + "7")), null);

        assertThat(outcome(update)).containsExactly("ISSUE 7 UPDATED");
        FakePolarion.WorkItem bug = polarion.saved.get(0);
        assertThat(bug.title).isEqualTo("Tool #7: Crash on start");
        assertThat(bug.fields).containsEntry("component", "ui").containsEntry("severity", "major");
        // The URL a work item keeps never changes, and the update creates nothing.
        assertThat(bug.hyperlinks).containsExactly(ISSUES + "7");
        assertThat(polarion.saved).hasSize(2);
        assertThat(outcome(importEndpoint.importRepository(FakePolarion.PROJECT, "tool", true, null, null)))
                .contains("ISSUE 7 EXISTS", "ISSUE 10 OUTDATED");
    }

    @Test
    void theMappedGithubAssigneesBecomeTheAssigneesAndFollowGithub() {
        polarion.user("aj", "Alice Jones");
        polarion.user("bk", "Bob King");
        UserMappingInternalController mappingEndpoint = new UserMappingInternalController(userMapping);
        // The global mapping serves every project. bob has no Polarion user in it, carol a gone one.
        mappingEndpoint.saveUserMapping("", new UserMappingModel(List.of(new UserLink("Alice", "aj"), new UserLink("carol", "gone"))));
        saveSetting("tool", ISSUES_AND_DISCUSSIONS);
        assertThat(mappingEndpoint.getUserMapping(SCOPE).inherited()).isTrue();

        ImportResult created = importEndpoint.importRepository(FakePolarion.PROJECT, "tool", false, new ImportRequest(List.of(ISSUES + "7", ISSUES + "10")), null);

        // Issue 7 is assigned to alice and bob. Issue 10 to nobody, so the workflow assigns Rob.
        assertThat(created.getEntries()).extracting(ImportEntry::getWorkItemAssignees)
                .containsExactly(List.of("Alice Jones"), List.of("Rob Project"));

        // The project keeps its own mapping, which replaces the global one: bob counts now, alice not.
        assertThat(mappingEndpoint.saveUserMapping(SCOPE, new UserMappingModel(List.of(new UserLink("bob", "bk")))).inherited()).isFalse();
        assertThat(importEndpoint.importRepository(FakePolarion.PROJECT, "tool", true, null, null).getEntries().get(0).getMessage())
                .isEqualTo("differs in assignee");

        ImportResult update = importEndpoint.updateRepository(FakePolarion.PROJECT, "tool", new ImportRequest(List.of(ISSUES + "7", ISSUES + "10")), null);

        // alice is no mapped user any more, so she stays. Rob was never mapped, so he stays too.
        assertThat(update.getEntries()).extracting(ImportEntry::getWorkItemAssignees)
                .containsExactly(List.of("Alice Jones", "Bob King"), List.of("Rob Project"));
        assertThat(outcome(update)).containsExactly("ISSUE 7 UPDATED", "ISSUE 10 EXISTS");

        // Back on the global mapping, bob is no mapped user and alice is on the issue: nothing differs.
        assertThat(mappingEndpoint.resetUserMapping(SCOPE).inherited()).isTrue();
        assertThat(outcome(importEndpoint.importRepository(FakePolarion.PROJECT, "tool", true, null, null))).contains("ISSUE 7 EXISTS");
    }

    @Test
    void aCustomFieldCanKeepTheUrl() {
        saveSetting("tool", """
                {"repository": "acme/tool", "shortName": "Tool",
                 "issues": {"enabled": true, "workItemType": "task", "titleTemplate": "{{ TITLE }}",
                            "duplicateKey": "CUSTOM_FIELD", "duplicateKeyField": "githubUrl"}}""");

        importEndpoint.importRepository(FakePolarion.PROJECT, "tool", false, null, null);
        ImportResult second = importEndpoint.importRepository(FakePolarion.PROJECT, "tool", true, null, null);

        assertThat(polarion.saved).extracting(item -> item.fields.get("githubUrl"))
                .containsExactly(ISSUES + "7", ISSUES + "9", ISSUES + "10");
        assertThat(polarion.saved).allSatisfy(item -> assertThat(item.hyperlinks).isEmpty());
        assertThat(second.getEntries()).extracting(ImportEntry::getStatus).containsOnly(ImportStatus.EXISTS);
        assertThat(polarion.queries).last().asString().contains("CF.C_NAME = 'githubUrl'");
    }

    @Test
    void theImportPageCreatesOnlyTheSelectedItems() {
        saveSetting("tool", ISSUES_AND_DISCUSSIONS);

        ImportResult result = importEndpoint.importRepository(FakePolarion.PROJECT, "tool", false, new ImportRequest(List.of(ISSUES + "10")), null);

        assertThat(outcome(result)).containsExactly("ISSUE 10 CREATED");
        assertThat(polarion.saved).extracting(item -> item.title).containsExactly("[GitHub] Tool : Export to CSV");
    }

    private static final String PULL_REQUESTS = """
            {
              "repository": "acme/tool",
              "shortName": "Tool",
              "issues": {"enabled": false},
              "pullRequests": {
                "enabled": true,
                "workItemType": "task",
                "titleTemplate": "[GitHub] {{ SHORT_NAME }} : Fix the failed checks of {{ TITLE }}",
                "descriptionTemplate": "<a href=\\"{{ URL }}\\">{{ URL }}</a><p>Failed: {{ CHECKS }}</p>"
              },
              "pullRequestAuthors": "renovate[bot]"
            }""";

    @Test
    void createsAWorkItemForTheFailedPullRequestOfRenovateOnce() {
        saveSetting("tool", PULL_REQUESTS);

        ImportResult preview = importEndpoint.importRepository(FakePolarion.PROJECT, "tool", true, null, null);

        // 422 passed its checks, and 423 is not by a watched author.
        assertThat(outcome(preview)).containsExactly("PULL_REQUEST 421 NEW");
        assertThat(preview.getEntries().get(0).getFailedChecks()).isEqualTo("build");

        importEndpoint.importRepository(FakePolarion.PROJECT, "tool", false, null, null);

        FakePolarion.WorkItem fix = polarion.saved.get(0);
        assertThat(fix.title).isEqualTo("[GitHub] Tool : Fix the failed checks of fix(deps): update docx4j.version to v17.3.0");
        assertThat(fix.description.getContent()).isEqualTo(
                "<a href=\"https://github.com/acme/tool/pull/421\">https://github.com/acme/tool/pull/421</a><p>Failed: build</p>");
        assertThat(fix.hyperlinks).containsExactly("https://github.com/acme/tool/pull/421");
        assertThat(outcome(importEndpoint.importRepository(FakePolarion.PROJECT, "tool", false, null, null))).containsExactly("PULL_REQUEST 421 EXISTS");
        assertThat(polarion.saved).hasSize(1);
    }

    @Test
    void hidesAnItemOnThePageAndShowsItAgain() {
        saveSetting("tool", ISSUES_AND_DISCUSSIONS);

        assertThat(importEndpoint.hideItems(FakePolarion.PROJECT, new HideRequest(List.of(ISSUES + "7"), true)))
                .containsExactly(ISSUES + "7");

        List<ImportEntry> entries = importEndpoint.getItems(FakePolarion.PROJECT, false, null, null).getEntries();
        assertThat(entries).filteredOn(ImportEntry::isHidden).extracting(ImportEntry::getUrl).containsExactly(ISSUES + "7");
        // A hidden item stays importable: hiding changes only the page.
        assertThat(entries).filteredOn(ImportEntry::isHidden).extracting(ImportEntry::getStatus).containsExactly(ImportStatus.NEW);

        assertThat(importEndpoint.hideItems(FakePolarion.PROJECT, new HideRequest(List.of(ISSUES + "7"), false))).isEmpty();
        assertThat(importEndpoint.getItems(FakePolarion.PROJECT, false, null, null).getEntries()).noneMatch(ImportEntry::isHidden);
    }

    @Test
    void theTokenEndpointRunsTheSameImport() {
        saveSetting("tool", ISSUES_AND_DISCUSSIONS);

        ImportResult result = new ImportApiController(polarion.polarionService, repositorySettings, importService, hiddenItems)
                .importRepository(FakePolarion.PROJECT, "tool", true, null, null);

        assertThat(result.getEntries()).hasSize(4);
    }

    @Test
    void theResultReachesTheImportPageInTheShapeItReads() throws Exception {
        saveSetting("tool", ISSUES_AND_DISCUSSIONS);

        JsonNode json = new ObjectMapper().valueToTree(importEndpoint.importRepository(FakePolarion.PROJECT, "tool", true, null, null));

        // The fields of ImportResult and ImportEntry in ui/src/types.ts.
        assertThat(fieldNames(json)).containsExactlyInAnyOrder("repository", "dryRun", "entries", "readAt");
        assertThat(fieldNames(json.get("entries").get(1))).containsExactlyInAnyOrder(
                "kind", "number", "title", "url", "status", "workItemId", "message", "setting", "repository", "githubType",
                "labels", "assignees", "workItemType", "workItemTypeName", "workItemStatus", "workItemAssignees",
                "shortName", "labelColors", "workItemTypeIcon", "workItemStatusIcon", "hidden", "failedChecks", "createdAt", "updatedAt", "ghsaId");
        assertThat(json.get("entries").get(1).get("status").asText()).isEqualTo("SKIPPED");
        assertThat(json.get("entries").get(0).get("kind").asText()).isEqualTo("ISSUE");
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new java.util.ArrayList<>();
        for (Iterator<String> it = node.fieldNames(); it.hasNext(); ) {
            names.add(it.next());
        }
        return names;
    }

    @Test
    void theTopicShowsTheItemsOfAllSettingsWithTheStateOfTheirWorkItems() throws Exception {
        saveSetting("tool", ISSUES_AND_DISCUSSIONS);
        saveSetting("missing", ISSUES_AND_DISCUSSIONS.replace("acme/tool", "acme/missing"));
        importEndpoint.importRepository(FakePolarion.PROJECT, "tool", false, new ImportRequest(List.of(ISSUES + "7")), null);

        ProjectItems items = importEndpoint.getItems(FakePolarion.PROJECT, false, null, null);

        assertThat(items.getRepositories()).extracting(RepositoryState::getSetting, RepositoryState::getRepository, RepositoryState::getError)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple("tool", "acme/tool", null),
                        org.assertj.core.groups.Tuple.tuple("missing", "acme/missing",
                                "GitHub answered " + github.url() + "/repos/acme/missing/issues?state=open&per_page=100 with status 404: Not Found"));
        assertThat(items.getRepositories()).filteredOn(state -> "tool".equals(state.getSetting()))
                .singleElement().extracting(RepositoryState::getReadAt).isNotNull();
        assertThat(items.getEntries()).extracting(ImportEntry::getNumber).containsExactly(7L, 9L, 10L, 30L);

        ImportEntry bug = items.getEntries().get(0);
        assertThat(bug.getStatus()).isEqualTo(ImportStatus.EXISTS);
        assertThat(bug.getSetting()).isEqualTo("tool");
        assertThat(bug.getGithubType()).isEqualTo("Bug");
        assertThat(bug.getAssignees()).containsExactly("alice", "bob");
        assertThat(bug.getWorkItemTypeName()).isEqualTo("Defect");
        assertThat(bug.getWorkItemTypeIcon()).isEqualTo("/polarion/icons/defect.gif");
        assertThat(bug.getShortName()).isEqualTo("Tool");
        assertThat(bug.getLabelColors()).containsEntry("bug", "d73a4a");
        assertThat(bug.getWorkItemStatus()).isEqualTo("Open");
        assertThat(bug.getWorkItemAssignees()).containsExactly("Rob Project");

        ImportEntry enhancement = items.getEntries().get(2);
        assertThat(enhancement.getStatus()).isEqualTo(ImportStatus.NEW);
        assertThat(enhancement.getLabels()).containsExactly("enhancement", "help wanted");
        assertThat(enhancement.getAssignees()).isEmpty();
        assertThat(enhancement.getWorkItemType()).isEqualTo("changerequest");
        assertThat(enhancement.getWorkItemTypeIcon()).isEqualTo("/polarion/icons/changerequest.gif");
        assertThat(items.getEntries().get(3).getGithubType()).isEqualTo("Q&A");

        // The page reads the lists of the cache: the import and the topic together read GitHub once.
        assertThat(github.requests()).filteredOn(request -> request.startsWith("/repos/acme/tool/")).hasSize(3);
        JsonNode json = new ObjectMapper().valueToTree(items);
        assertThat(fieldNames(json)).containsExactlyInAnyOrder("repositories", "entries", "cacheMinutes");
        assertThat(json.get("cacheMinutes").asLong()).isEqualTo(5);
        assertThat(fieldNames(json.get("repositories").get(0))).containsExactlyInAnyOrder("setting", "repository", "readAt", "error");

        // A list read within the last minute stays, so a refresh right away asks GitHub nothing new.
        importEndpoint.getItems(FakePolarion.PROJECT, true, null, null);
        assertThat(github.requests()).filteredOn(request -> request.startsWith("/repos/acme/tool/")).hasSize(3);
    }

    @Test
    void turnedOffDiscussionsFailTheImportAsBadGatewayAndCreateNothing() {
        saveSetting("tool", ISSUES_AND_DISCUSSIONS);
        github.discussionsTurnedOff();

        assertThatThrownBy(() -> importEndpoint.importRepository(FakePolarion.PROJECT, "tool", false, null, null))
                .isInstanceOfSatisfying(GithubClientException.class, e -> {
                    Response response = new GithubClientExceptionMapper().toResponse(e);
                    assertThat(response.getStatus()).isEqualTo(502);
                    assertThat(((ErrorEntity) response.getEntity()).getMessage())
                            .isEqualTo("Discussions are turned off in the repository acme/tool");
                });
        assertThat(polarion.saved).isEmpty();
    }

    @Test
    void anExhaustedRateLimitAnswersTooManyRequests() {
        saveSetting("tool", ISSUES_AND_DISCUSSIONS);
        github.rateLimitUsedUp();

        assertThatThrownBy(() -> importEndpoint.importRepository(FakePolarion.PROJECT, "tool", true, null, null))
                .isInstanceOfSatisfying(GithubClientException.class, e ->
                        assertThat(new GithubClientExceptionMapper().toResponse(e).getStatus()).isEqualTo(429));
    }

    @Test
    void theSettingsEndpointRefusesASettingTheImportCannotRun() {
        assertThatThrownBy(() -> saveSetting("tool", """
                {"repository": "acme/tool", "shortName": "Tool",
                 "issues": {"enabled": true, "workItemType": "task", "titleTemplate": "{{ TITLE }}",
                            "rules": [{"match": "CATEGORY", "value": "Q&A", "workItemType": "task"}]}}"""))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Rule 1 for issues compares what these items do not have");
        assertThatThrownBy(() -> saveSetting("tool", """
                {"repository": "acme/tool", "shortName": "Tool",
                 "issues": {"enabled": true, "workItemType": "task", "titleTemplate": "[GitHub] {shortName}: {title}"}}"""))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("The title template for issues writes {shortName} in the earlier form");
        assertThat(settingsEndpoint.readSettingNames(RepositorySettings.FEATURE_NAME, SCOPE)).isEmpty();
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void replaceRegisteredSettings(String featureName, GenericNamedSettings<?> replacement) {
        List<GenericNamedSettings<?>> kept = new ArrayList<>();
        for (GenericNamedSettings settings : NamedSettingsRegistry.INSTANCE.getAll()) {
            if (!featureName.equals(settings.getFeatureName())) {
                kept.add(settings);
            }
        }
        if (replacement != null) {
            kept.add(replacement);
        }
        NamedSettingsRegistry.INSTANCE.replaceAll(kept);
    }
}
