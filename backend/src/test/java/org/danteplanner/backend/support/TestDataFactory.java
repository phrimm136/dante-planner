package org.danteplanner.backend.support;

import org.danteplanner.backend.planner.entity.Device;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import org.danteplanner.backend.planner.entity.Publication;
import org.danteplanner.backend.user.api.AuthProviderType;
import java.util.concurrent.atomic.AtomicLong;
import org.danteplanner.backend.planner.entity.MDCategory;
import org.danteplanner.backend.moderation.api.Listing;
import org.danteplanner.backend.planner.entity.PlannerKeywords;
import org.danteplanner.backend.planner.entity.PlannerStats;
import org.danteplanner.backend.planner.entity.PlannerStatus;
import org.danteplanner.backend.planner.entity.PlannerType;
import org.danteplanner.backend.planner.entity.Takedown;
import org.danteplanner.backend.planner.precondition.PlannerPublishValidator;
import org.danteplanner.backend.planner.repository.StoredPlanner;
import org.danteplanner.backend.planner.repository.StoredPlanner.StoredContent;
import org.danteplanner.backend.shared.dto.NotificationSetting;
import org.danteplanner.backend.planner.gamedata.GameDataLoader;
import org.danteplanner.backend.planner.gamedata.GameDataRegistry;
import org.danteplanner.backend.planner.validation.PlannerContentValidator;
import org.danteplanner.backend.planner.validation.PlannerDocument;
import org.danteplanner.backend.planner.validation.floor.FloorRules;
import org.danteplanner.backend.planner.gamedata.Stage;
import org.danteplanner.backend.planner.validation.sinner.SinnerIdValidator;
import org.danteplanner.backend.user.api.UserProfile;
import org.danteplanner.backend.user.entity.User;
import org.springframework.beans.BeanUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.danteplanner.backend.user.api.UserRole;
import org.danteplanner.backend.planner.repository.PlannerStatsRepository;
import org.danteplanner.backend.planner.service.PlannerCatalogService;
import org.danteplanner.backend.user.repository.UserRepository;
import org.danteplanner.backend.auth.token.JwtTokenService;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

public class TestDataFactory {

    /**
     * Planner content that passes {@code PlannerContentValidator}: twelve equipped sinners, a
     * deployment order over them, buff ids and a gift selection drawn from the Combustion pool,
     * and a floor selection for each of a 5F planner's five floors.
     */
    public static final String VALID_CONTENT = """
        {
            "selectedKeywords":[],
            "selectedBuffIds":[100,201],
            "selectedGiftKeyword":"Combustion",
            "selectedGiftIds":["9001"],
            "observationGiftIds":[],
            "comprehensiveGiftIds":[],
            "equipment":{
                "1":{"identity":{"id":"10101","uptie":4,"level":45},"egos":{"ZAYIN":{"id":"20101","threadspin":4}}},
                "2":{"identity":{"id":"10201","uptie":4,"level":45},"egos":{"ZAYIN":{"id":"20201","threadspin":4}}},
                "3":{"identity":{"id":"10301","uptie":4,"level":45},"egos":{"ZAYIN":{"id":"20301","threadspin":4}}},
                "4":{"identity":{"id":"10401","uptie":4,"level":45},"egos":{"ZAYIN":{"id":"20401","threadspin":4}}},
                "5":{"identity":{"id":"10501","uptie":4,"level":45},"egos":{"ZAYIN":{"id":"20501","threadspin":4}}},
                "6":{"identity":{"id":"10601","uptie":4,"level":45},"egos":{"ZAYIN":{"id":"20601","threadspin":4}}},
                "7":{"identity":{"id":"10701","uptie":4,"level":45},"egos":{"ZAYIN":{"id":"20701","threadspin":4}}},
                "8":{"identity":{"id":"10801","uptie":4,"level":45},"egos":{"ZAYIN":{"id":"20801","threadspin":4}}},
                "9":{"identity":{"id":"10901","uptie":4,"level":45},"egos":{"ZAYIN":{"id":"20901","threadspin":4}}},
                "10":{"identity":{"id":"11001","uptie":4,"level":45},"egos":{"ZAYIN":{"id":"21001","threadspin":4}}},
                "11":{"identity":{"id":"11101","uptie":4,"level":45},"egos":{"ZAYIN":{"id":"21101","threadspin":4}}},
                "12":{"identity":{"id":"11201","uptie":4,"level":45},"egos":{"ZAYIN":{"id":"21201","threadspin":4}}}
            },
            "deploymentOrder":[0,1,2,3,4,5],
            "skillEAState":{
                "1":{"0":3,"1":2,"2":1},
                "2":{"0":3,"1":2,"2":1},
                "3":{"0":3,"1":2,"2":1},
                "4":{"0":3,"1":2,"2":1},
                "5":{"0":3,"1":2,"2":1},
                "6":{"0":3,"1":2,"2":1},
                "7":{"0":3,"1":2,"2":1},
                "8":{"0":3,"1":2,"2":1},
                "9":{"0":3,"1":2,"2":1},
                "10":{"0":3,"1":2,"2":1},
                "11":{"0":3,"1":2,"2":1},
                "12":{"0":3,"1":2,"2":1}
            },
            "floorSelections":[
                {"themePackId":"1001","difficulty":0,"giftIds":["9002"]},
                {"themePackId":"1002","difficulty":0,"giftIds":[]},
                {"themePackId":"1003","difficulty":0,"giftIds":[]},
                {"themePackId":"1004","difficulty":0,"giftIds":[]},
                {"themePackId":"1005","difficulty":0,"giftIds":[]}
            ],
            "sectionNotes":{}
        }
        """.trim().replace("\n", "").replace(" ", "");

    // Seeded past the all-digit range so a generated suffix never collides with a literal
    // someone typed into a fixture.
    private static final AtomicLong SUFFIX_SEQUENCE = new AtomicLong(10L * 36 * 36 * 36 * 36);

    // Seeded past any id a fixture would plausibly hard-code.
    private static final AtomicLong USER_ID_SEQUENCE = new AtomicLong(9_000_000L);

    /**
     * A user id no other class in this JVM will use. Services key Redis entries by user id
     * ({@code uinv:<id>}), and classes sharing the run's Redis therefore share that namespace:
     * a literal id claims a name any other class may also claim.
     *
     * @return an id unique within this JVM
     */
    public static Long nextUserId() {
        return USER_ID_SEQUENCE.getAndIncrement();
    }

    /**
     * A suffix unique by construction rather than by luck. {@code username_suffix} is UNIQUE, and
     * the column holds five characters: a random four of them is a 65k space, which a suite
     * creating thousands of users in one database collides in.
     */
    public static String uniqueSuffix(String prefix) {
        int width = 5 - prefix.length();
        String encoded = Long.toString(SUFFIX_SEQUENCE.getAndIncrement(), 36);
        if (encoded.length() > width) {
            encoded = encoded.substring(encoded.length() - width);
        }
        return prefix + "0".repeat(width - encoded.length()) + encoded;
    }

    /**
     * Makes a caller's label unique.
     *
     * <p>Every integration class shares one database, so a fixed address collides the moment two
     * classes, or two methods, create "their" user. Sub-addressing keeps the label readable in a
     * failure message while making the row this test's own.</p>
     *
     * @param requested the caller's readable label
     * @return an address no other test will produce
     */
    private static String uniqueEmail(String requested) {
        int at = requested.indexOf('@');
        String local = at < 0 ? requested : requested.substring(0, at);
        String domain = at < 0 ? "example.com" : requested.substring(at + 1);
        return local + "+" + UUID.randomUUID() + "@" + domain;
    }

    public static UserBuilder user() {
        return new UserBuilder();
    }

    public static User createTestUser(UserRepository userRepository, String email) {
        return user().email(uniqueEmail(email)).save(userRepository);
    }

    /**
     * An in-memory user for the unit tier. Nothing there reaches a database, so the fields only
     * have to be well-formed; a fixture that will be persisted goes through
     * {@link #createTestUser} instead, which sub-addresses it.
     *
     * @param id the id the user answers with
     * @return an unsaved user
     */
    public static User unsavedUser(Long id) {
        return user()
                .id(id)
                .email("test@example.com")
                .providerId("google-123")
                .usernameSuffix("test1")
                .build();
    }

    public static User unsavedUser(UserRole role) {
        Long id = nextUserId();
        return user()
                .id(id)
                .publicId(UUID.randomUUID())
                .email("test@example.com")
                .providerId("google-" + id)
                .role(role)
                .build();
    }

    public static void ban(User user, Instant at, Long by) {
        ReflectionTestUtils.setField(user, "bannedAt", at);
        ReflectionTestUtils.setField(user, "bannedBy", by);
    }

    public static void timeOut(User user, Instant until) {
        ReflectionTestUtils.setField(user, "timeoutUntil", until);
    }

    public static void softDelete(User user, Instant at, Instant scheduledAt) {
        ReflectionTestUtils.setField(user, "deletedAt", at);
        ReflectionTestUtils.setField(user, "permanentDeleteScheduledAt", scheduledAt);
    }

    public static void reactivate(User user) {
        ReflectionTestUtils.setField(user, "deletedAt", null);
        ReflectionTestUtils.setField(user, "permanentDeleteScheduledAt", null);
    }

    public static UserProfile profileOf(User user) {
        UserProfile profile = BeanUtils.instantiateClass(UserProfile.class);
        ReflectionTestUtils.setField(profile, "id", user.getId());
        ReflectionTestUtils.setField(profile, "usernameEpithet", user.getUsernameEpithet());
        ReflectionTestUtils.setField(profile, "usernameSuffix", user.getUsernameSuffix());
        ReflectionTestUtils.setField(profile, "deletedAt", user.getDeletedAt());
        return profile;
    }

    public static User createAdmin(UserRepository userRepository, String email) {
        return user()
                .email(uniqueEmail(email))
                .usernameSuffix(uniqueSuffix("a"))
                .role(UserRole.ADMIN)
                .save(userRepository);
    }

    public static User createModerator(UserRepository userRepository, String email) {
        return user()
                .email(uniqueEmail(email))
                .usernameSuffix(uniqueSuffix("m"))
                .role(UserRole.MODERATOR)
                .save(userRepository);
    }

    public static StoredPlanner createTestPlanner(PlannerSeeds plannerSeeds, User owner,
            boolean published) {
        return planner(owner).published(published).save(plannerSeeds);
    }

    public static void addToCatalog(PlannerCatalogService catalogService, StoredPlanner planner) {
        catalogService.add(planner, new PlannerPublishValidator().requirePublishable(planner),
                (Publication.Published) planner.publication());
    }

    public static Instant firstPublishedAt(StoredPlanner planner) {
        return switch (planner.publication()) {
            case Publication.Published(Instant firstAt) -> firstAt;
            case Publication.Unpublished(Instant firstAt) -> firstAt;
            case Publication.Draft draft ->
                    throw new IllegalStateException("planner " + planner.id() + " was never published");
        };
    }

    public static PlannerBuilder planner(User owner) {
        return new PlannerBuilder(owner);
    }

    private static final ObjectMapper CONTENT_MAPPER = new ObjectMapper();

    private static final class StaticDataParser {

        private static final GameDataRegistry REGISTRY = registry();
        private static final PlannerContentValidator VALIDATOR = new PlannerContentValidator(CONTENT_MAPPER,
                51200, 1024, REGISTRY, new SinnerIdValidator(), new FloorRules(REGISTRY));

        private static GameDataRegistry registry() {
            GameDataRegistry registry = new GameDataRegistry(new GameDataLoader(CONTENT_MAPPER), "../static/data");
            registry.init();
            return registry;
        }
    }

    public static GameDataRegistry gameDataRegistry() {
        return StaticDataParser.REGISTRY;
    }

    public static PlannerContentValidator contentValidator() {
        return StaticDataParser.VALIDATOR;
    }

    static int mdCurrentVersion() {
        return StaticDataParser.REGISTRY.plannerVersions().mdCurrentVersion();
    }

    public static PlannerDocument document(String content) {
        PlannerContentValidator validator = StaticDataParser.VALIDATOR;
        return validator.parse(content, MDCategory.F5,
                validator.season(mdCurrentVersion()), Stage.DRAFT);
    }

    /**
     * The content document with its {@code selectedKeywords} array replaced, the source the server
     * derives the keyword column from.
     *
     * @param content a planner content JSON object
     * @param keywords the keywords the document selects
     * @return the rewritten document
     */
    public static String withSelectedKeywords(String content, Collection<String> keywords) {
        try {
            JsonNode root = CONTENT_MAPPER.readTree(content);
            if (!root.isObject()) {
                throw new IllegalArgumentException("Planner content is not a JSON object: " + content);
            }
            ArrayNode array = ((ObjectNode) root).putArray("selectedKeywords");
            keywords.forEach(array::add);
            return CONTENT_MAPPER.writeValueAsString(root);
        } catch (JacksonException e) {
            throw new IllegalArgumentException("Planner content is not JSON: " + content, e);
        }
    }

    public static class UserBuilder {
        private Long id;
        private UUID publicId;
        private String email = uniqueEmail("test@example.com");
        private AuthProviderType provider = AuthProviderType.GOOGLE;
        private String providerId = "google-" + UUID.randomUUID();
        private String usernameEpithet = "W_CORP";
        private String usernameSuffix = uniqueSuffix("");
        private UserRole role = UserRole.NORMAL;

        private UserBuilder() {
        }

        public UserBuilder id(Long id) {
            this.id = id;
            return this;
        }

        private UserBuilder publicId(UUID publicId) {
            this.publicId = publicId;
            return this;
        }

        public UserBuilder email(String email) {
            this.email = email;
            return this;
        }

        public UserBuilder provider(AuthProviderType provider) {
            this.provider = provider;
            return this;
        }

        public UserBuilder providerId(String providerId) {
            this.providerId = providerId;
            return this;
        }

        public UserBuilder usernameEpithet(String usernameEpithet) {
            this.usernameEpithet = usernameEpithet;
            return this;
        }

        public UserBuilder usernameSuffix(String usernameSuffix) {
            this.usernameSuffix = usernameSuffix;
            return this;
        }

        public UserBuilder role(UserRole role) {
            this.role = role;
            return this;
        }

        public User build() {
            return User.builder()
                    .id(id)
                    .publicId(publicId)
                    .email(email)
                    .provider(provider)
                    .providerId(providerId)
                    .usernameEpithet(usernameEpithet)
                    .usernameSuffix(usernameSuffix)
                    .role(role)
                    .build();
        }

        public User save(UserRepository userRepository) {
            return userRepository.save(build());
        }
    }

    /**
     * Fluent aggregate builder: assembles the planner core plus its content,
     * publication, and moderation satellites in one call chain.
     */
    public static class PlannerBuilder {
        private Supplier<Long> ownerId;
        private UUID id = UUID.randomUUID();
        private String title = "Test Planner";
        private String category = "5F";
        private PlannerStatus status;
        private String content = VALID_CONTENT;
        private Integer schemaVersion = 1;
        private Integer contentVersion = 6;
        private PlannerType plannerType = PlannerType.MIRROR_DUNGEON;
        private Set<String> selectedKeywords;
        private boolean published;
        private Instant firstPublishedAt;
        private Instant takenDownAt;
        private int upvotes;
        private long syncVersion = 1L;
        private UUID deviceId;

        private PlannerBuilder(User owner) {
            this.ownerId = owner::getId;
        }

        public PlannerBuilder ownerId(Long ownerId) {
            this.ownerId = () -> ownerId;
            return this;
        }

        public PlannerBuilder id(UUID id) {
            this.id = id;
            return this;
        }

        public PlannerBuilder title(String title) {
            this.title = title;
            return this;
        }

        public PlannerBuilder category(String category) {
            this.category = category;
            return this;
        }

        public PlannerBuilder status(PlannerStatus status) {
            this.status = status;
            return this;
        }

        public PlannerBuilder content(String content) {
            this.content = content;
            return this;
        }

        public PlannerBuilder schemaVersion(Integer schemaVersion) {
            this.schemaVersion = schemaVersion;
            return this;
        }

        public PlannerBuilder contentVersion(Integer contentVersion) {
            this.contentVersion = contentVersion;
            return this;
        }

        public PlannerBuilder plannerType(PlannerType plannerType) {
            this.plannerType = plannerType;
            return this;
        }

        public PlannerBuilder selectedKeywords(Set<String> selectedKeywords) {
            this.selectedKeywords = selectedKeywords;
            return this;
        }

        public PlannerBuilder published(boolean published) {
            this.published = published;
            return this;
        }

        public PlannerBuilder firstPublishedAt(Instant firstPublishedAt) {
            this.firstPublishedAt = firstPublishedAt;
            return this;
        }

        public PlannerBuilder takenDownAt(Instant takenDownAt) {
            this.takenDownAt = takenDownAt;
            return this;
        }

        public PlannerBuilder upvotes(int upvotes) {
            this.upvotes = upvotes;
            return this;
        }

        public PlannerBuilder deviceId(UUID deviceId) {
            this.deviceId = deviceId;
            return this;
        }

        public PlannerBuilder syncVersion(long syncVersion) {
            this.syncVersion = syncVersion;
            return this;
        }

        public StoredPlanner build() {
            String document = selectedKeywords == null ? content : withSelectedKeywords(content, selectedKeywords);
            UUID plannerId = id;
            Instant stamp = Instant.now().truncatedTo(ChronoUnit.MICROS);
            Publication publication = published
                    ? new Publication.Published(firstPublishedAt != null ? firstPublishedAt : stamp)
                    : Publication.unlisted(firstPublishedAt);
            return new StoredPlanner(plannerId, ownerId.get(), plannerType, stamp,
                    new StoredContent(title, status != null ? status
                            : (published ? PlannerStatus.SAVED : PlannerStatus.DRAFT),
                            category, PlannerKeywords.fromContent(document).asSet(), document, schemaVersion,
                            contentVersion, syncVersion, Device.of(deviceId), stamp),
                    publication, NotificationSetting.ON, new Listing.Listed(), Takedown.of(takenDownAt));
        }

        public StoredPlanner save(PlannerSeeds plannerSeeds) {
            return PlannerRows.insert(plannerSeeds, build());
        }

        public StoredPlanner savePublished(PlannerSeeds plannerSeeds, PlannerStatsRepository statsRepository,
                PlannerCatalogService catalogService) {
            published = true;
            StoredPlanner planner = save(plannerSeeds);
            statsRepository.save(PlannerStats.builder()
                    .plannerId(planner.id())
                    .upvotes(upvotes)
                    .build());
            addToCatalog(catalogService, planner);
            return planner;
        }
    }

    public static String generateAccessToken(JwtTokenService jwtTokenService, User user) {
        return jwtTokenService.generateAccessToken(user.getId(), user.getRole());
    }
}
