package org.danteplanner.backend.integration;

import org.danteplanner.backend.planner.repository.StoredPlanner;
import org.danteplanner.backend.planner.entity.PlannerStats;
import org.danteplanner.backend.planner.repository.PlannerCatalogRepository;
import org.danteplanner.backend.planner.repository.PlannerStatsRepository;
import org.danteplanner.backend.planner.service.PlannerCatalogService;
import org.danteplanner.backend.shared.util.PlannerConstants;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.repository.UserRepository;
import org.danteplanner.backend.support.FilterRowsSync;
import org.danteplanner.backend.support.PlannerSeeds;
import org.danteplanner.backend.support.TestDataFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;

import javax.sql.DataSource;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Free-text search over the catalog titles only: ngram FULLTEXT (substrings of
 * two or more characters, CJK included) requiring every word in any order;
 * boolean-mode operators in the input are inert.
 */
class PlannerTitleSearchIT extends ExclusiveDatabaseSupport {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PlannerSeeds plannerSeeds;

    @Autowired
    private PlannerCatalogRepository catalogRepository;

    @Autowired
    private PlannerStatsRepository statsRepository;

    @Autowired
    private PlannerCatalogService catalogService;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private DataSource dataSource;

    private User owner;

    @BeforeEach
    void setUp() {
        // First statement of the only @BeforeEach: JUnit does not order sibling
        // @BeforeEach methods, so a separate wipe method could run after setup.
        emptyPlannerTables(new JdbcTemplate(dataSource));
        cleanUp();
        owner = TestDataFactory.createTestUser(userRepository, "search-owner@example.com");
        publish("Bleed Squad", null);
        publish("Bleed Team", null);
        publish("출혈 덱 공략", null);
        publish("Sinking is fun", null);
        publish("Banking guide", null);
        publish("Air data", null);
        publish("Kit Collection", Set.of("Sinking"));
    }

    @AfterEach
    void tearDown() {
        cleanUp();
    }

    private void cleanUp() {
    }

    private void publish(String title, Set<String> keywords) {
        StoredPlanner planner = TestDataFactory.planner(owner)
                .title(title)
                .selectedKeywords(keywords)
                .published(true)
                .save(plannerSeeds);
        statsRepository.save(PlannerStats.builder().plannerId(planner.id()).build());
        TestDataFactory.addToCatalog(catalogService, planner);
        FilterRowsSync.syncFilterRows(transactionManager, catalogService, planner.id());
    }

    // title-search-ngram
    @Test
    void titleSearchNgram_WhenSubstringQueried_MatchesLatinAndCjk() throws Exception {
        mockMvc.perform(get("/api/planner/md/published").param("q", "eed"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page.totalElements").value(2))
                .andExpect(jsonPath("$.content[0].title").value("Bleed Team"));

        mockMvc.perform(get("/api/planner/md/published").param("q", "출혈"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].title").value("출혈 덱 공략"));
    }

    // title-search-ngram
    @Test
    void titleSearchNgram_WhenWordsReordered_StillMatches() throws Exception {
        mockMvc.perform(get("/api/planner/md/published").param("q", "team bleed"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].title").value("Bleed Team"));
    }

    // title-search-ngram
    @Test
    void titleSearchNgram_WhenSingleChar_MatchesNothing() throws Exception {
        mockMvc.perform(get("/api/planner/md/published").param("q", "e"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page.totalElements").value(0));
    }

    // title-search-ngram
    @Test
    void titleSearchNgram_WhenOperatorsInInput_TreatedAsText() throws Exception {
        // A dangling double quote is a boolean-mode syntax error when unescaped
        mockMvc.perform(get("/api/planner/md/published").param("q", "\"eed"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page.totalElements").value(2))
                .andExpect(jsonPath("$.content[*].title", containsInAnyOrder("Bleed Team", "Bleed Squad")));

        // Without escaping, -team would EXCLUDE the Bleed Team row
        mockMvc.perform(get("/api/planner/md/published").param("q", "eed -team"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[*].title", contains("Bleed Team")));
    }

    @Test
    void titleSearch_WhenAWordIsShorterThanTheToken_DropsItFromTheRequirement() throws Exception {
        mockMvc.perform(get("/api/planner/md/published").param("q", "덱 공략"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].title").value("출혈 덱 공략"));
    }

    @Test
    void titleSearch_WhenWordsComeInEitherOrder_AnswersTheSameTitle() throws Exception {
        for (String q : new String[] {"team bleed", "bleed team"}) {
            mockMvc.perform(get("/api/planner/md/published").param("q", q))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.page.totalElements").value(1))
                    .andExpect(jsonPath("$.content[0].title").value("Bleed Team"));
        }
    }

    @Test
    void titleSearch_WhenNoTitleHoldsOneOfTheWords_AnswersNothing() throws Exception {
        mockMvc.perform(get("/api/planner/md/published").param("q", "bleed rupture"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page.totalElements").value(0));
    }

    @ParameterizedTest
    @ValueSource(strings = {"W-Corp run", "don't stop", "re:zero", "N.Corp", "burn🔥team", "K-Corp.", "R-corp!!",
            "Lv.50", "1.5x", "#1 build", "rock&roll", "co-op", "덱-공략", "화상/출혈", "火傷・出血",
            "ＡＢＣ", "queen's", "foo_bar", "T_T", "i_o", "snake_case_name", "to-do", "on/off",
            "İstanbul", "ΑΒΓ", "Öl deck", "the theory", "for with this about", "what when where",
            "is to an", "AI", "a1", "Air data banana"})
    void titleSearch_WhenQueriedByItsOwnText_FindsTheTitle(String title) throws Exception {
        publish(title, null);

        mockMvc.perform(get("/api/planner/md/published").param("q", title))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[*].title", hasItem(title)));
    }

    @Test
    void ngramTokenSize_WhenReadFromTheServer_EqualsTheTitleSearchTokenSize() {
        assertThat(new JdbcTemplate(dataSource).queryForObject("SELECT @@ngram_token_size", Integer.class))
                .isEqualTo(PlannerConstants.TITLE_SEARCH_TOKEN_SIZE);
    }

    @Test
    void searchTerm_WhenLongerThanTheBound_IsRefusedOnBothLists() throws Exception {
        String tooLong = "b".repeat(PlannerConstants.CATALOG_QUERY_MAX_LENGTH + 1);
        for (String list : new String[] {"/api/planner/md/published", "/api/planner/md/recommended"}) {
            mockMvc.perform(get(list).param("q", tooLong))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        }

        mockMvc.perform(get("/api/planner/md/published")
                        .param("q", "b".repeat(PlannerConstants.CATALOG_QUERY_MAX_LENGTH)))
                .andExpect(status().isOk());
    }

    @Test
    void searchTerm_WhenAWordExceedsThePhraseLimit_StillFindsItsTitle() throws Exception {
        String longWord = "z".repeat(140);
        publish(longWord, null);

        mockMvc.perform(get("/api/planner/md/published").param("q", longWord))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[*].title", hasItem(longWord)));

        mockMvc.perform(get("/api/planner/md/published").param("q", longWord + "x"))
                .andExpect(status().isOk());
    }

    @Test
    void searchTerm_WhenUnsearchableBesideAnInvalidEntityId_IsRefused() throws Exception {
        mockMvc.perform(get("/api/planner/md/published").param("q", "e").param("identity", "abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        mockMvc.perform(get("/api/planner/md/published").param("q", "e").param("identity", "10101"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page.totalElements").value(0));
    }

    @Test
    void titleSearch_WhenATitleSharesOnlySomeBigramsOfAWord_DoesNotMatchIt() throws Exception {
        mockMvc.perform(get("/api/planner/md/published").param("q", "sinking"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[*].title", not(hasItem("Banking guide"))));
    }

    @Test
    void titleSearch_WhenOnlyAKeywordMatches_DoesNotReturnThePlanner() throws Exception {
        mockMvc.perform(get("/api/planner/md/published").param("q", "sinking"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[*].title", not(hasItem("Kit Collection"))))
                .andExpect(jsonPath("$.page.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].title").value("Sinking is fun"));
    }

    @Test
    void titleSearch_WhenAWordHoldsALetterOfTheDefaultStopWords_FindsTheTitle() throws Exception {
        mockMvc.perform(get("/api/planner/md/published").param("q", "air"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].title").value("Air data"));
    }

    @Test
    void titleSearch_WhenAWordHasTwoLetters_RequiresIt() throws Exception {
        mockMvc.perform(get("/api/planner/md/published").param("q", "sinking is"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].title").value("Sinking is fun"));
    }

    @Test
    void titleSearch_WhenATitleHoldsOnlyOneOfTwoWords_ExcludesIt() throws Exception {
        mockMvc.perform(get("/api/planner/md/published").param("q", "bleed squad"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].title").value("Bleed Squad"));
    }

    // list-recency-sort
    @Test
    void listRecencySort_WhenBrowsing_NewestFirstFilesortFree() throws Exception {
        catalogRepository.deleteAll();
        Instant now = Instant.now();
        for (int i = 0; i < 3; i++) {
            StoredPlanner planner = TestDataFactory.planner(owner)
                    .title("Recency " + i)
                    .published(true)
                    .firstPublishedAt(now.minus(3 - i, ChronoUnit.HOURS))
                    .save(plannerSeeds);
            statsRepository.save(PlannerStats.builder().plannerId(planner.id()).build());
            TestDataFactory.addToCatalog(catalogService, planner);
        }

        mockMvc.perform(get("/api/planner/md/published"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[*].title", contains("Recency 2", "Recency 1", "Recency 0")));

        String plan = new JdbcTemplate(dataSource).queryForList(
                        "EXPLAIN SELECT planner_id FROM planner_catalog "
                                + "ORDER BY first_published_at DESC LIMIT 20")
                .toString();
        assertThat(plan)
                .as("recency browse rides idx_catalog_recent without a filesort: %s", plan)
                .doesNotContain("Using filesort");
    }
}
