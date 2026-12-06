package org.danteplanner.backend.integration;

import org.danteplanner.backend.planner.entity.Device;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import org.danteplanner.backend.planner.dto.UpsertPlannerRequest;
import org.danteplanner.backend.planner.repository.StoredPlanner;
import org.danteplanner.backend.planner.entity.PlannerEntityFilter;
import org.danteplanner.backend.planner.entity.PlannerEntityFilterId;
import org.danteplanner.backend.planner.entity.PlannerKeywordFilter;
import org.danteplanner.backend.planner.entity.PlannerKeywordFilterId;
import org.danteplanner.backend.planner.entity.PlannerStats;
import org.danteplanner.backend.planner.entity.PlannerStatus;
import org.danteplanner.backend.planner.entity.PlannerType;
import org.danteplanner.backend.planner.repository.PlannerCatalogRepository;
import org.danteplanner.backend.planner.repository.PlannerEntityFilterRepository;
import org.danteplanner.backend.planner.repository.PlannerKeywordFilterRepository;
import org.danteplanner.backend.planner.repository.PlannerRepository;
import org.danteplanner.backend.planner.repository.PlannerStatsRepository;
import org.danteplanner.backend.planner.service.PlannerCatalogService;
import org.danteplanner.backend.auth.token.JwtTokenService;
import org.danteplanner.backend.shared.entity.ContentEntityType;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.repository.UserRepository;
import org.danteplanner.backend.support.FilterRowsSync;
import org.danteplanner.backend.support.AuthCookies;
import org.danteplanner.backend.support.PlannerSeeds;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.support.UpsertRequests;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.danteplanner.backend.support.OriginMockMvcSupport.withAllowedOrigin;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Publish flow over the projections: an owner's title edit on a published
 * planner is visible in the list and detail from the same request on, and
 * publishing is one content-carrying request that upserts and sets published
 * atomically. Unpublish carries no body.
 */
class PlannerPublishFlowIT extends ExclusiveDatabaseSupport {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PlannerRepository plannerRepository;

    @Autowired
    private PlannerSeeds plannerSeeds;

    @Autowired
    private PlannerCatalogRepository catalogRepository;

    @Autowired
    private PlannerStatsRepository statsRepository;

    @Autowired
    private PlannerEntityFilterRepository entityFilterRepository;

    @Autowired
    private PlannerKeywordFilterRepository keywordFilterRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PlannerCatalogService catalogService;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JwtTokenService jwtTokenService;

    @Autowired
    private ObjectMapper objectMapper;

    private User owner;
    private String token;

    @BeforeEach
    void setUp() {
        // First statement of the only @BeforeEach: JUnit does not order sibling
        // @BeforeEach methods, so a separate wipe method could run after setup.
        emptyPlannerTables(jdbcTemplate);
        cleanUp();
        owner = TestDataFactory.createTestUser(userRepository, "publish-owner@example.com");
        token = TestDataFactory.generateAccessToken(jwtTokenService, owner);
    }

    @AfterEach
    void tearDown() {
        cleanUp();
    }

    private void cleanUp() {
    }

    private static final int UNREACHABLE_ENTITY_ID = 424242;

    private long entityFilterRows(UUID plannerId) {
        return entityFilterRepository.findAll().stream()
                .filter(f -> f.getPlannerId().equals(plannerId))
                .count();
    }

    // published-title-edit-consistent
    @Test
    void publishedTitleEditConsistent_WhenTitleEdited_ListAndDetailImmediateAndFilterIndexUntouched() throws Exception {
        StoredPlanner planner = TestDataFactory.planner(owner)
                .title("Before Edit")
                .published(true)
                .save(plannerSeeds);
        plannerSeeds.persist(PlannerStats.builder().plannerId(planner.id()).build());
        TestDataFactory.addToCatalog(plannerSeeds, catalogService, planner);
        FilterRowsSync.syncFilterRows(plannerSeeds, catalogService, planner.id());
        PlannerEntityFilter planted = plannerSeeds.persist(
                new PlannerEntityFilter(ContentEntityType.THEME_PACK, UNREACHABLE_ENTITY_ID,
                        TestDataFactory.firstPublishedAt(planner), planner.id()));
        long filterRowsBefore = entityFilterRows(planner.id());
        assertThat(filterRowsBefore).isGreaterThan(1);

        // Owner edits only the title: the client sends the full document with
        // everything but the title unchanged (the wire contract requires it)
        UpsertPlannerRequest titleEdit = UpsertRequests.resending(planner)
                .title("After Edit")
                .status(PlannerStatus.SAVED)
                .build();
        mockMvc.perform(put("/api/planner/md/{id}", planner.id())
                        .cookie(AuthCookies.accessToken(token))
                        .with(withAllowedOrigin())
                        .contentType(APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(titleEdit)))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/planner/md/published"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].title").value("After Edit"));
        mockMvc.perform(get("/api/planner/md/published/{id}", planner.id()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("After Edit"));

        assertThat(entityFilterRepository.findById(planted.getId()))
                .as("a title-only edit does not rebuild the entity filter: a rebuild clears every row "
                        + "for the planner, so the planted row would be gone")
                .isPresent();
        assertThat(entityFilterRows(planner.id())).isEqualTo(filterRowsBefore);
    }

    @Test
    void publishIntentSingleRequest_WhenContentCarried_CreatesAndPublishesAtomically() throws Exception {
        UUID plannerId = UUID.randomUUID();
        String content = TestDataFactory.planner(owner).build().content().json();
        UpsertPlannerRequest publishRequest = UpsertRequests.draft()
                .id(plannerId.toString())
                .title("Intent One-Shot")
                .status(PlannerStatus.SAVED)
                .content(content)
                .build();

        mockMvc.perform(post("/api/planner/md/{id}/publish", plannerId)
                        .cookie(AuthCookies.accessToken(token))
                        .with(withAllowedOrigin())
                        .contentType(APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(publishRequest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.published").value(true))
                .andExpect(jsonPath("$.title").value("Intent One-Shot"));

        assertThat(plannerRepository.existsById(plannerId))
                .as("the single request created the planner").isTrue();
        assertThat(catalogRepository.existsById(plannerId))
                .as("the single request published it (catalog row present)").isTrue();
        assertThat(entityFilterRows(plannerId))
                .as("the single request built the filter index").isPositive();
    }

    @Test
    void publishIntentSingleRequest_WhenContentIncomplete_Returns400AndStoresNothing() throws Exception {
        UUID plannerId = UUID.randomUUID();

        mockMvc.perform(post("/api/planner/md/{id}/publish", plannerId)
                        .cookie(AuthCookies.accessToken(token))
                        .with(withAllowedOrigin())
                        .contentType(APPLICATION_JSON)
                        .content("{\"id\":\"" + plannerId + "\",\"title\":\"No Category\"}"))
                .andExpect(status().isBadRequest());

        assertThat(plannerRepository.existsById(plannerId))
                .as("a refused body creates nothing").isFalse();
    }

    private UpsertPlannerRequest upsertBody(UUID id, String title, String content, Long syncVersion) {
        return UpsertRequests.draft()
                .id(id.toString())
                .title(title)
                .status(PlannerStatus.SAVED)
                .content(content)
                .syncVersion(syncVersion)
                .build();
    }

    private ResultActions sendAs(UUID device, MockHttpServletRequestBuilder request, Object body) throws Exception {
        return mockMvc.perform(request
                .cookie(AuthCookies.session(token, device))
                .with(withAllowedOrigin())
                .contentType(APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)));
    }

    private String divergentContent() throws Exception {
        ObjectNode root = (ObjectNode) objectMapper.readTree(TestDataFactory.VALID_CONTENT);
        root.set("selectedBuffIds", objectMapper.createArrayNode().add(100));
        return objectMapper.writeValueAsString(root);
    }

    /** A planner saved once from {@code device}, holding content that differs from the publish body's. */
    private long savedPlanner(UUID id, UUID device) throws Exception {
        sendAs(device, put("/api/planner/md/{id}", id), upsertBody(id, "Saved Draft", divergentContent(), null))
                .andExpect(status().isCreated());
        return plannerRepository.findAggregateForOwner(id, owner.getId()).orElseThrow().content().syncVersion();
    }

    private StoredPlanner stored(UUID id) {
        return plannerRepository.findAggregateForOwner(id, owner.getId()).orElseThrow();
    }

    @Test
    void publishWithContent_WhenLocalEditsUnsaved_EqualsSaveThenPublish() throws Exception {
        UUID device = UUID.randomUUID();
        UUID throughTwoRequests = UUID.randomUUID();
        UUID throughOneRequest = UUID.randomUUID();
        long twoVersion = savedPlanner(throughTwoRequests, device);
        long oneVersion = savedPlanner(throughOneRequest, device);

        sendAs(device, put("/api/planner/md/{id}", throughTwoRequests),
                upsertBody(throughTwoRequests, "Edited Title", TestDataFactory.VALID_CONTENT, twoVersion))
                .andExpect(status().isOk());
        String twoBody = mockMvc.perform(post("/api/planner/md/{id}/publish", throughTwoRequests)
                        .cookie(AuthCookies.session(token, device))
                        .with(withAllowedOrigin()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        String oneBody = sendAs(device, post("/api/planner/md/{id}/publish", throughOneRequest),
                        upsertBody(throughOneRequest, "Edited Title", TestDataFactory.VALID_CONTENT, oneVersion))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        ObjectNode viaTwo = (ObjectNode) objectMapper.readTree(twoBody);
        ObjectNode viaOne = (ObjectNode) objectMapper.readTree(oneBody);
        assertThat(viaOne.get("published").asBoolean()).isTrue();
        assertThat(viaOne.get("title").asString()).isEqualTo("Edited Title");
        assertThat(viaOne.get("syncVersion").asLong()).isEqualTo(oneVersion + 1);
        assertThat(objectMapper.readTree(viaOne.get("content").asString()))
                .isEqualTo(objectMapper.readTree(TestDataFactory.VALID_CONTENT));

        List<String> perRowFields = List.of("id", "createdAt", "lastModifiedAt", "savedAt");
        viaTwo.remove(perRowFields);
        viaOne.remove(perRowFields);
        viaTwo.set("content", objectMapper.readTree(viaTwo.get("content").asString()));
        viaOne.set("content", objectMapper.readTree(viaOne.get("content").asString()));
        assertThat(viaOne).isEqualTo(viaTwo);
    }

    @Test
    void publishWithContent_WhenSyncVersionStale_AnswersTheSaveConflict() throws Exception {
        UUID device = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        long version = savedPlanner(id, device);
        sendAs(device, put("/api/planner/md/{id}", id),
                upsertBody(id, "Advanced", divergentContent(), version))
                .andExpect(status().isOk());
        UpsertPlannerRequest stale = upsertBody(id, "Stale Edit", TestDataFactory.VALID_CONTENT, version);

        var saveResponse = sendAs(device, put("/api/planner/md/{id}", id), stale)
                .andReturn().getResponse();
        var publishResponse = sendAs(device, post("/api/planner/md/{id}/publish", id), stale)
                .andReturn().getResponse();

        assertThat(saveResponse.getStatus()).isEqualTo(409);
        assertThat(publishResponse.getStatus()).isEqualTo(saveResponse.getStatus());
        JsonNode saveProblem = objectMapper.readTree(saveResponse.getContentAsString());
        JsonNode publishProblem = objectMapper.readTree(publishResponse.getContentAsString());
        assertThat(publishProblem.get("code")).isEqualTo(saveProblem.get("code"));
        assertThat(publishProblem.get("serverVersion")).isEqualTo(saveProblem.get("serverVersion"));
        assertThat(stored(id).publication().isPublished()).as("a refused publish publishes nothing").isFalse();
        assertThat(stored(id).content().title()).isEqualTo("Advanced");
    }

    @Test
    void publishWithContent_WhenTheBodyTitleIsBlank_RefusesTheTitleAndRollsTheSaveBack() throws Exception {
        UUID device = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        long version = savedPlanner(id, device);
        JsonNode before = ownerCopy(id);

        sendAs(device, post("/api/planner/md/{id}/publish", id),
                upsertBody(id, "  ", TestDataFactory.VALID_CONTENT, version))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.detail").value("Invalid planner content structure"));

        JsonNode after = ownerCopy(id);
        assertThat(after.get("title")).isEqualTo(before.get("title"));
        assertThat(after.get("syncVersion").asLong()).isEqualTo(version);
        assertThat(after.get("lastModifiedAt")).isEqualTo(before.get("lastModifiedAt"));
        assertThat(after.get("published").asBoolean()).isFalse();
    }

    @Test
    void publishedSave_WhenTheBodyTitleIsBlank_RefusesLikeABlankPublishAndKeepsBothTitles() throws Exception {
        StoredPlanner planner = TestDataFactory.planner(owner)
                .title("Published Title")
                .published(true)
                .save(plannerSeeds);
        plannerSeeds.persist(PlannerStats.builder().plannerId(planner.id()).build());
        TestDataFactory.addToCatalog(plannerSeeds, catalogService, planner);

        for (String blank : List.of("", "   ", "<script>alert('xss')</script>")) {
            UpsertPlannerRequest blanking = UpsertRequests.resending(planner)
                    .title(blank)
                    .status(PlannerStatus.SAVED)
                    .build();

            mockMvc.perform(put("/api/planner/md/{id}", planner.id())
                            .cookie(AuthCookies.accessToken(token))
                            .with(withAllowedOrigin())
                            .contentType(APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(blanking)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                    .andExpect(jsonPath("$.detail").value("Invalid planner content structure"));

            assertThat(stored(planner.id()).content().title()).as(blank).isEqualTo("Published Title");
            assertThat(catalogRepository.findById(planner.id()).orElseThrow().getTitle()).as(blank)
                    .isEqualTo("Published Title");
        }
    }

    @Test
    void publishedSave_WhenRenamed_UpdatesTheContentAndCatalogTitles() throws Exception {
        StoredPlanner planner = TestDataFactory.planner(owner)
                .title("Published Title")
                .published(true)
                .save(plannerSeeds);
        plannerSeeds.persist(PlannerStats.builder().plannerId(planner.id()).build());
        TestDataFactory.addToCatalog(plannerSeeds, catalogService, planner);
        UpsertPlannerRequest rename = UpsertRequests.resending(planner)
                .title("Renamed Title")
                .status(PlannerStatus.SAVED)
                .build();

        mockMvc.perform(put("/api/planner/md/{id}", planner.id())
                        .cookie(AuthCookies.accessToken(token))
                        .with(withAllowedOrigin())
                        .contentType(APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(rename)))
                .andExpect(status().isOk());

        assertThat(stored(planner.id()).content().title()).isEqualTo("Renamed Title");
        assertThat(catalogRepository.findById(planner.id()).orElseThrow().getTitle()).isEqualTo("Renamed Title");
    }

    @Test
    void draftSave_WhenTheBodyTitleIsBlank_SavesTheBlankTitle() throws Exception {
        UUID device = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        long version = savedPlanner(id, device);

        sendAs(device, put("/api/planner/md/{id}", id), upsertBody(id, "   ", TestDataFactory.VALID_CONTENT, version))
                .andExpect(status().isOk());

        assertThat(stored(id).content().title()).isEqualTo("   ");
    }

    @Test
    void publishWithContent_WhenStaleResendFromAnotherDevice_ConflictsInsteadOfAcking() throws Exception {
        UUID firstDevice = UUID.randomUUID();
        UUID secondDevice = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        long version = savedPlanner(id, firstDevice);
        UpsertPlannerRequest published = upsertBody(id, "Published", TestDataFactory.VALID_CONTENT, version);

        sendAs(secondDevice, post("/api/planner/md/{id}/publish", id), published)
                .andExpect(status().isOk());
        assertThat(stored(id).content().device()).isEqualTo(new Device.Known(secondDevice));

        sendAs(firstDevice, post("/api/planner/md/{id}/publish", id), published)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SYNC_CONFLICT"));
        assertThat(stored(id).content().device()).isEqualTo(new Device.Known(secondDevice));
    }

    @Test
    void unpublishIntent_WhenBodySent_SavesNoContent() throws Exception {
        UUID device = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        long version = savedPlanner(id, device);
        sendAs(device, post("/api/planner/md/{id}/publish", id),
                upsertBody(id, "Published", TestDataFactory.VALID_CONTENT, version))
                .andExpect(status().isOk());
        long publishedVersion = stored(id).content().syncVersion();

        sendAs(device, post("/api/planner/md/{id}/unpublish", id),
                upsertBody(id, "Smuggled Title", divergentContent(), publishedVersion))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.published").value(false));

        StoredPlanner after = stored(id);
        assertThat(after.content().title()).isEqualTo("Published");
        assertThat(after.content().syncVersion()).isEqualTo(publishedVersion);
    }

    private JsonNode ownerCopy(UUID plannerId) throws Exception {
        String body = mockMvc.perform(get("/api/planner/md/{id}", plannerId)
                        .cookie(AuthCookies.accessToken(token)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body);
    }

    private void saveBack(JsonNode received, String title, String content) throws Exception {
        UpsertPlannerRequest save = UpsertRequests.draft()
                .id(received.get("id").asString())
                .category(received.get("category").asString())
                .title(title)
                .status(objectMapper.treeToValue(received.get("status"), PlannerStatus.class))
                .content(content)
                .contentVersion(received.get("contentVersion").asInt())
                .plannerType(objectMapper.treeToValue(received.get("plannerType"), PlannerType.class))
                .syncVersion(received.get("syncVersion").asLong())
                .selectedKeywords(null)
                .build();
        mockMvc.perform(put("/api/planner/md/{id}", received.get("id").asString())
                        .cookie(AuthCookies.accessToken(token))
                        .with(withAllowedOrigin())
                        .contentType(APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(save)))
                .andExpect(status().isOk());
    }

    @Test
    void publishedTitleSave_WhenContentResentAsReceived_SkipsFilterRebuild() throws Exception {
        StoredPlanner planner = TestDataFactory.planner(owner)
                .published(true)
                .save(plannerSeeds);
        plannerSeeds.persist(PlannerStats.builder().plannerId(planner.id()).build());
        TestDataFactory.addToCatalog(plannerSeeds, catalogService, planner);
        JsonNode received = ownerCopy(planner.id());
        assertThat(entityFilterRows(planner.id())).isZero();

        saveBack(received, "Renamed", received.get("content").asString());

        assertThat(entityFilterRows(planner.id()))
                .as("no rebuild ran, so the deliberately unbuilt index stays empty")
                .isZero();
    }

    @Test
    void publishedContentSave_WhenIdentityAdded_FilterRowsAndFilteredListReflectItOnResponse() throws Exception {
        StoredPlanner planner = TestDataFactory.planner(owner)
                .published(true)
                .save(plannerSeeds);
        plannerSeeds.persist(PlannerStats.builder().plannerId(planner.id()).build());
        TestDataFactory.addToCatalog(plannerSeeds, catalogService, planner);
        JsonNode received = ownerCopy(planner.id());
        PlannerEntityFilterId added = new PlannerEntityFilterId(ContentEntityType.IDENTITY, 10102,
                TestDataFactory.firstPublishedAt(planner), planner.id());
        assertThat(entityFilterRepository.existsById(added)).isFalse();

        ObjectNode edited = (ObjectNode) objectMapper.readTree(received.get("content").asString());
        ((ObjectNode) edited.get("equipment").get("1").get("identity")).put("id", "10102");
        saveBack(received, received.get("title").asString(), objectMapper.writeValueAsString(edited));

        assertThat(entityFilterRepository.existsById(added))
                .as("the answered save carries the added identity's filter row")
                .isTrue();
        mockMvc.perform(get("/api/planner/md/published").param("identity", "10102"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].id").value(planner.id().toString()));
    }

    @Test
    void republish_WhenUnpublishedAndPublishedAgain_FilterRowsKeepTheFirstPublicationTime() throws Exception {
        StoredPlanner planner = TestDataFactory.planner(owner)
                .selectedKeywords(Set.of("Sinking"))
                .published(true)
                .save(plannerSeeds);
        plannerSeeds.persist(PlannerStats.builder().plannerId(planner.id()).build());
        TestDataFactory.addToCatalog(plannerSeeds, catalogService, planner);
        FilterRowsSync.syncFilterRows(plannerSeeds, catalogService, planner.id());
        Instant firstPublishedAt = TestDataFactory.firstPublishedAt(planner);

        mockMvc.perform(post("/api/planner/md/{id}/unpublish", planner.id())
                        .cookie(AuthCookies.accessToken(token))
                        .with(withAllowedOrigin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.published").value(false));
        assertThat(filterRowTimes(planner.id())).as("unpublishing deleted the filter rows").isEmpty();
        mockMvc.perform(post("/api/planner/md/{id}/publish", planner.id())
                        .cookie(AuthCookies.accessToken(token))
                        .with(withAllowedOrigin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.published").value(true));

        assertThat(entityFilterRepository.existsById(new PlannerEntityFilterId(
                ContentEntityType.IDENTITY, 10101, firstPublishedAt, planner.id()))).isTrue();
        assertThat(keywordFilterRepository.existsById(
                new PlannerKeywordFilterId("Sinking", firstPublishedAt, planner.id()))).isTrue();
        assertThat(filterRowTimes(planner.id())).containsOnly(firstPublishedAt);
    }

    @Test
    void rebuildFilters_WhenAPublishedPlannerGainsAnIdentity_WritesItsRowWithTheOriginalTime() {
        StoredPlanner planner = TestDataFactory.planner(owner)
                .published(true)
                .save(plannerSeeds);
        plannerSeeds.persist(PlannerStats.builder().plannerId(planner.id()).build());
        TestDataFactory.addToCatalog(plannerSeeds, catalogService, planner);
        FilterRowsSync.syncFilterRows(plannerSeeds, catalogService, planner.id());
        Instant firstPublishedAt = TestDataFactory.firstPublishedAt(planner);

        jdbcTemplate.update("UPDATE planner_content SET content = ? WHERE planner_id = UUID_TO_BIN(?)",
                planner.content().json().replace("{\"id\":\"10101\"", "{\"id\":\"10102\""), planner.id().toString());
        FilterRowsSync.syncFilterRows(plannerSeeds, catalogService, planner.id());

        assertThat(entityFilterRepository.findAll().stream()
                .filter(row -> row.getPlannerId().equals(planner.id()))
                .filter(row -> row.getEntityType() == ContentEntityType.IDENTITY && row.getEntityId() == 10102)
                .map(PlannerEntityFilter::getFirstPublishedAt))
                .containsExactly(firstPublishedAt);
    }

    private List<Instant> filterRowTimes(UUID plannerId) {
        return Stream.concat(
                entityFilterRepository.findAll().stream()
                        .filter(row -> row.getPlannerId().equals(plannerId))
                        .map(PlannerEntityFilter::getFirstPublishedAt),
                keywordFilterRepository.findAll().stream()
                        .filter(row -> row.getPlannerId().equals(plannerId))
                        .map(PlannerKeywordFilter::getFirstPublishedAt))
                .toList();
    }

    @Test
    void publish_WhenStoredContentSelectsAnUnknownKeyword_Returns400UnknownKeywordAndStaysUnpublished() throws Exception {
        StoredPlanner known = TestDataFactory.planner(owner).title("Known Keyword Draft")
                .selectedKeywords(Set.of("Sinking")).save(plannerSeeds);
        plannerSeeds.persist(PlannerStats.builder().plannerId(known.id()).build());
        StoredPlanner unknown = TestDataFactory.planner(owner).title("Unknown Keyword Draft")
                .selectedKeywords(Set.of("Sinking", "NotAKeyword")).save(plannerSeeds);
        plannerSeeds.persist(PlannerStats.builder().plannerId(unknown.id()).build());

        mockMvc.perform(post("/api/planner/md/{id}/publish", known.id())
                        .cookie(AuthCookies.accessToken(token))
                        .with(withAllowedOrigin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.published").value(true));
        mockMvc.perform(post("/api/planner/md/{id}/publish", unknown.id())
                        .cookie(AuthCookies.accessToken(token))
                        .with(withAllowedOrigin()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("UNKNOWN_KEYWORD"));

        assertThat(stored(unknown.id()).publication().isPublished()).isFalse();
        assertThat(catalogRepository.existsById(unknown.id())).isFalse();
    }

    private StoredPlanner publishedWithUnknownKeyword(String title) {
        StoredPlanner planner = TestDataFactory.planner(owner).title(title)
                .selectedKeywords(Set.of("Sinking", "NotAKeyword")).published(true).save(plannerSeeds);
        plannerSeeds.persist(PlannerStats.builder().plannerId(planner.id()).build());
        TestDataFactory.addToCatalog(plannerSeeds, catalogService, planner);
        FilterRowsSync.syncFilterRows(plannerSeeds, catalogService, planner.id());
        return stored(planner.id());
    }

    @Test
    void publishedTitleSave_WhenStoredContentSelectsAnUnknownKeyword_Returns400UnknownKeyword() throws Exception {
        StoredPlanner planner = publishedWithUnknownKeyword("Published Unknown Keyword");
        UpsertPlannerRequest titleEdit = UpsertRequests.resending(planner)
                .title("Retitled")
                .status(PlannerStatus.SAVED)
                .build();

        mockMvc.perform(put("/api/planner/md/{id}", planner.id())
                        .cookie(AuthCookies.accessToken(token))
                        .with(withAllowedOrigin())
                        .contentType(APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(titleEdit)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("UNKNOWN_KEYWORD"))
                .andExpect(jsonPath("$.detail").value("Unknown keywords: [NotAKeyword]"));

        assertThat(stored(planner.id()).content().title()).isEqualTo("Published Unknown Keyword");
    }

    @Test
    void publishWithContent_WhenTheDraftSelectsAnUnknownKeyword_Returns400AndRollsBackTheSave() throws Exception {
        StoredPlanner draft = TestDataFactory.planner(owner).title("Draft Before Publish")
                .selectedKeywords(Set.of("Sinking")).save(plannerSeeds);
        plannerSeeds.persist(PlannerStats.builder().plannerId(draft.id()).build());
        UpsertPlannerRequest publishBody = UpsertRequests.resending(draft)
                .title("Draft Published With Unknown")
                .status(PlannerStatus.SAVED)
                .content(TestDataFactory.withSelectedKeywords(draft.content().json(), List.of("NotAKeyword")))
                .build();

        mockMvc.perform(post("/api/planner/md/{id}/publish", draft.id())
                        .cookie(AuthCookies.accessToken(token))
                        .with(withAllowedOrigin())
                        .contentType(APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(publishBody)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("UNKNOWN_KEYWORD"));

        StoredPlanner after = stored(draft.id());
        assertThat(after.publication().isPublished()).isFalse();
        assertThat(after.content().title()).isEqualTo("Draft Before Publish");
    }
}
