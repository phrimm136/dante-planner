package org.danteplanner.backend.architecture;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

import jakarta.servlet.ServletRequest;
import jakarta.servlet.http.Cookie;

import com.tngtech.archunit.core.domain.AccessTarget;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.domain.JavaField;
import com.tngtech.archunit.core.domain.JavaFieldAccess;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import org.danteplanner.backend.shared.failure.ReadResult;
import org.danteplanner.backend.shared.lock.LockOrder;
import org.danteplanner.backend.shared.security.SpringContextAdapter;

import static org.assertj.core.api.Assertions.assertThat;

class DecisionPurityTest {

    private static final String ROOT = "org.danteplanner.backend";

    private static final String COMMAND_OUTCOME = ROOT + ".shared.failure.CommandOutcome";

    private static final String FIXTURE_PACKAGE = "org.danteplanner.fixture.decisionpurity";

    private static final String PROJECT = "org.danteplanner";

    private static final String OUTCOME_SUFFIX = "Outcome";

    private static final Set<String> CONTEXT_READS = Set.of("viewer", "requestValue", "transactionScope", "readBoundary");

    private static final String PROOF_LIVENESS_READ = "live";

    private static final Pattern DERIVED_READ = Pattern.compile("(find|read|get|query|search|stream|count|exists)([A-Z].*)?");

    private static final Pattern LOCKING_SQL =
            Pattern.compile("(?i)\\bFOR\\s+(UPDATE|SHARE)\\b|\\bLOCK\\s+IN\\s+SHARE\\s+MODE\\b");

    private static final Pattern RESULT_SET_READ = Pattern.compile("get.*|next|wasNull");

    private static final Pattern GETTER = Pattern.compile("(get|is)[A-Z].*");

    private static final Pattern STATE_CHANGING_REQUEST_GETTER = Pattern.compile(
            "get(Session|InputStream|Reader|Part|Parts|AsyncContext|Parameter|ParameterMap|ParameterNames|ParameterValues)");

    private static final Set<String> BREAKER_READS = Set.of("getName", "getState");

    private static final Set<String> JDBC_TEMPLATES = Set.of(
            "org.springframework.jdbc.core.JdbcTemplate",
            "org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate");

    private static final String READ_RESULT_FIXTURE_PACKAGE = "org.danteplanner.fixture.readresult";

    private static final JavaClasses READ_RESULT_FIXTURE_CLASSES =
            new ClassFileImporter().importPackages(READ_RESULT_FIXTURE_PACKAGE);

    private static final String DECRYPTION_FIXTURE_PACKAGE = "org.danteplanner.fixture.decryption";

    private static final JavaClasses DECRYPTION_FIXTURE_CLASSES =
            new ClassFileImporter().importPackages(DECRYPTION_FIXTURE_PACKAGE);

    private static final String PURE_OWNER_FIXTURE_PACKAGE = "org.danteplanner.fixture.pureowner";

    private static final Map<String, Set<String>> PURE_OWNER_OFFENDERS = offendersIn(
            new ClassFileImporter().importPackages(PURE_OWNER_FIXTURE_PACKAGE), PURE_OWNER_FIXTURE_PACKAGE);

    private static final JavaClasses MAIN_CLASSES = ImportedClasses.production();

    private static final JavaClasses FIXTURE_CLASSES = new ClassFileImporter().importPackages(FIXTURE_PACKAGE);

    @Test
    void decision_WhenItReachesAnEffect_IsNamed() {
        assertThat(offendersIn(MAIN_CLASSES, ROOT))
                .as("a method returning a sealed type or an enum is a decision and reaches no effect; "
                        + "return the decision from a pure method and let the caller perform the effect, "
                        + "or make the result a command outcome (implements CommandOutcome, named *Outcome)")
                .isEmpty();
    }

    @Test
    void outcome_WhenNameAndMarkerDisagree_IsNamed() {
        assertThat(unpairedIn(MAIN_CLASSES, ROOT))
                .as("a type declaring CommandOutcome ends in Outcome, and a sealed type or enum ending in "
                        + "Outcome implements CommandOutcome")
                .isEmpty();
    }

    @Test
    void waitingDecision_WhenTheRuleRunsOverTheFixture_IsNamedWithTheWait() {
        assertThat(offendersIn(FIXTURE_CLASSES, FIXTURE_PACKAGE).get("Decider.decide"))
                .contains("jdk java.util.concurrent.CountDownLatch.await");
    }

    @Test
    void monitorWait_WhenTheRuleRunsOverTheFixture_IsNamed() {
        assertThat(offendersIn(FIXTURE_CLASSES, FIXTURE_PACKAGE))
                .containsEntry("MonitorWaiter.decide", Set.of("jdk java.lang.Object.wait"));
    }

    @Test
    void overriddenMethod_WhenTheRuleRunsOverTheFixture_IsWalkedIntoTheOverride() {
        assertThat(offendersIn(FIXTURE_CLASSES, FIXTURE_PACKAGE))
                .containsEntry("BaseCaller.decide", Set.of("port Port.isOpen"));
    }

    @Test
    void inheritedImplementation_WhenTheRuleRunsOverTheFixture_IsWalked() {
        assertThat(offendersIn(FIXTURE_CLASSES, FIXTURE_PACKAGE))
                .containsEntry("AskerCaller.decide", Set.of("port Port.isOpen"));
    }

    @Test
    void portReadingDecision_WhenTheRuleRunsOverTheFixture_IsNamedWithThePort() {
        assertThat(offendersIn(FIXTURE_CLASSES, FIXTURE_PACKAGE))
                .containsEntry("PortReader.decide", Set.of("port Port.isOpen"));
    }

    @Test
    void resultChain_WhenTheRuleRunsOverTheFixture_IsNamedWithTheEffectInItsLambda() {
        Map<String, Set<String>> offenders = offendersIn(FIXTURE_CLASSES, PROJECT);

        assertThat(offenders).containsEntry("ChainedPortReader.chain", Set.of("port Port.isOpen"));
        assertThat(offenders).doesNotContainKey("ChainedPortReader.pureChain");
    }

    @Test
    void threadLocalAccessor_WhenTheRuleRunsOverTheFixture_IsAllowedButABranchingReadIsNamed() {
        Map<String, Set<String>> offenders = offendersIn(FIXTURE_CLASSES, FIXTURE_PACKAGE);

        assertThat(offenders).doesNotContainKeys("WindowHolder.window", "WindowHolder.fromWindow");
        assertThat(offenders).containsEntry("WindowHolder.windowOrClosed",
                Set.of("jdk java.lang.ThreadLocal.get", "static-field WindowHolder.HOLDER"));
    }

    @Test
    void command_WhenTheRuleRunsOverTheFixture_MayWait() {
        assertThat(offendersIn(FIXTURE_CLASSES, FIXTURE_PACKAGE))
                .containsOnlyKeys("Decider.decide", "PortReader.decide", "WindowHolder.windowOrClosed",
                        "Ledger.counted", "PublicPortReader.decide", "ClockReader.decide", "FutureReader.decide",
                        "Minter.decide", "Cache.decide", "Tally.decide", "Seen.decide", "Slots.decide",
                        "Pool.decide", "MonitorWaiter.decide", "BaseCaller.decide",
                        "AskerCaller.decide", "Unsigner.decide", "Saver.decide", "Row.getStatus");
    }

    @Test
    void branchFreeWrite_WhenTheRuleRunsOverTheFixture_IsNamed() {
        assertThat(offendersIn(FIXTURE_CLASSES, FIXTURE_PACKAGE)).containsEntry("Saver.decide", Set.of("port Store.save"));
    }

    @Test
    void libraryEnumSwitch_WhenTheRuleRunsOverTheFixture_IsPure() {
        assertThat(offendersIn(FIXTURE_CLASSES, FIXTURE_PACKAGE))
                .doesNotContainKeys("LibraryEnumSwitch.decide", "LibraryEnumSwitch.lookUp");
    }

    @Test
    void authentication_WhenTheRuleRunsOverTheFixture_IsPureToReadAndAnEffectToChange() {
        Map<String, Set<String>> offenders = offendersIn(FIXTURE_CLASSES, FIXTURE_PACKAGE);

        assertThat(offenders).doesNotContainKey("Signer.decide");
        assertThat(offenders).containsEntry("Unsigner.decide",
                Set.of("external org.springframework.security.core.Authentication.setAuthenticated"));
    }

    @Test
    void clockWaitOrRandom_WhenTheRuleRunsOverTheFixture_IsNamedWhileValuesStayPure() {
        Map<String, Set<String>> offenders = offendersIn(FIXTURE_CLASSES, FIXTURE_PACKAGE);

        assertThat(offenders).containsEntry("ClockReader.decide", Set.of("jdk java.time.Clock.instant"));
        assertThat(offenders).containsEntry("FutureReader.decide", Set.of("jdk java.util.concurrent.Future.get"));
        assertThat(offenders).containsEntry("Minter.decide", Set.of("jdk java.util.UUID.randomUUID"));
        assertThat(offenders).doesNotContainKey("PureValues.decide");
    }

    @Test
    void sharedState_WhenTheRuleRunsOverTheFixture_IsNamedForAnyHolderButAPersistedRow() {
        Map<String, Set<String>> offenders = offendersIn(FIXTURE_CLASSES, FIXTURE_PACKAGE);

        assertThat(offenders).containsEntry("Cache.decide",
                Set.of("bean-field Cache.entries", "jdk java.util.concurrent.ConcurrentHashMap.isEmpty"));
        assertThat(offenders).containsEntry("Tally.decide", Set.of("static-field Tally.count"));
        assertThat(offenders).containsEntry("Row.getStatus", Set.of("instance-field Row.status"));
        assertThat(offenders).doesNotContainKey("PersistedRow.getStatus");
    }

    @Test
    void beanField_WhenTheRuleRunsOverTheFixture_NamesOnlyAMutableHolder() {
        Map<String, Set<String>> offenders = offendersIn(FIXTURE_CLASSES, FIXTURE_PACKAGE);

        assertThat(offenders).doesNotContainKey("Ledger.priced");
        assertThat(offenders).containsEntry("Ledger.counted",
                Set.of("bean-field Ledger.counts", "jdk java.util.concurrent.ConcurrentHashMap.isEmpty"));
    }

    @Test
    void finalStaticHolder_WhenTheRuleRunsOverTheFixture_IsNamedOnlyWhenSomethingMutatesIt() {
        Map<String, Set<String>> offenders = offendersIn(FIXTURE_CLASSES, FIXTURE_PACKAGE);

        assertThat(offenders).doesNotContainKey("Ranks.decide");
        assertThat(offenders).containsEntry("Seen.decide", Set.of("static-field Seen.BY_NAME"));
        assertThat(offenders).containsEntry("Slots.decide", Set.of("static-field Slots.USED"));
    }

    @Test
    void staticCollection_WhenTheRuleRunsOverTheFixture_IsJudgedByItsValue() {
        Map<String, Set<String>> offenders = offendersIn(FIXTURE_CLASSES, FIXTURE_PACKAGE);

        assertThat(offenders).doesNotContainKey("Vocabulary.decide");
        assertThat(offenders).containsEntry("Pool.decide",
                Set.of("mutation java.util.Set.retainAll", "static-field Pool.NAMES"));
    }

    @Test
    void equalsOnASealedInterface_WhenTheRuleRunsOverTheFixture_IsWalkedOntoItsRecords() {
        assertThat(offendersIn(FIXTURE_CLASSES, FIXTURE_PACKAGE)).doesNotContainKey("Comparer.same");
    }

    @Test
    void functionalInterface_WhenTheRuleRunsOverTheFixture_IsAPortOnlyWhenPublic() {
        Map<String, Set<String>> offenders = offendersIn(FIXTURE_CLASSES, FIXTURE_PACKAGE);

        assertThat(offenders).doesNotContainKey("RuleRunner.decide");
        assertThat(offenders).containsEntry("PublicPortReader.decide", Set.of("port PublicReads.read"));
    }

    @Test
    void readResultLookup_WhenItOnlyReadsARepositoryOrJdbc_IsAllowed() {
        assertThat(offendersIn(READ_RESULT_FIXTURE_CLASSES, READ_RESULT_FIXTURE_PACKAGE))
                .doesNotContainKeys("MarkedReader.lookup", "MarkedJdbcReader.lookup");
    }

    @Test
    void readResultLookup_WhenItAlsoWritesOrLogs_IsNamedWithTheEffect() {
        assertThat(offendersIn(READ_RESULT_FIXTURE_CLASSES, READ_RESULT_FIXTURE_PACKAGE))
                .containsEntry("MarkedWriter.lookup", Set.of("port ReadResultRepository.save"))
                .containsEntry("MarkedLogger.lookup", Set.of("log"))
                .containsEntry("MarkedModifier.lookup", Set.of("port ReadResultRepository.findAndTouch"))
                .containsEntry("MarkedJdbcWriter.lookup",
                        Set.of("external org.springframework.jdbc.core.JdbcTemplate.update"));
    }

    @Test
    void optionLookup_WhenItOnlyReadsARepository_IsAllowedButAWriteOrALogIsNamed() {
        assertThat(offendersIn(READ_RESULT_FIXTURE_CLASSES, PROJECT))
                .doesNotContainKey("OptionReader.lookup")
                .containsEntry("OptionWriter.lookup", Set.of("port ReadResultRepository.save"))
                .containsEntry("OptionLogger.lookup", Set.of("log"));
    }

    @Test
    void repositoryCall_WhenItIsAPlainQuery_IsARead() {
        assertThat(offendersIn(READ_RESULT_FIXTURE_CLASSES, PROJECT)).doesNotContainKey("QueryReader.lookup");
    }

    @Test
    void repositoryCall_WhenAFindNamedDefaultFragmentOrQueryWritesLocksOrDeletes_IsNamed() {
        assertThat(offendersIn(READ_RESULT_FIXTURE_CLASSES, PROJECT))
                .containsEntry("DefaultMethodWriter.lookup", Set.of("port ReadResultRepository.save"))
                .containsEntry("ForUpdateReader.lookup", Set.of("port ReadResultRepository.findLockedByName"))
                .containsEntry("LockAnnotatedReader.lookup", Set.of("port ReadResultRepository.findWithLockByName"))
                .containsEntry("DerivedDeleter.lookup", Set.of("port ReadResultRepository.deleteByName"))
                .containsEntry("FragmentWriter.lookup", Set.of("port ReadResultRepository.save"));
    }

    @Test
    void unmarkedSealedLookup_WhenItReadsARepository_IsStillNamed() {
        assertThat(offendersIn(READ_RESULT_FIXTURE_CLASSES, READ_RESULT_FIXTURE_PACKAGE))
                .containsEntry("UnmarkedReader.lookup", Set.of("port ReadResultRepository.findByName"));
    }

    @Test
    void readResultEnumLookup_WhenItOnlyReadsARepository_IsAllowed() {
        assertThat(offendersIn(READ_RESULT_FIXTURE_CLASSES, READ_RESULT_FIXTURE_PACKAGE))
                .doesNotContainKey("MarkedEnumReader.lookup");
    }

    @Test
    void readResultEnumLookup_WhenItAlsoWritesOrLogs_IsNamedWithTheEffect() {
        assertThat(offendersIn(READ_RESULT_FIXTURE_CLASSES, READ_RESULT_FIXTURE_PACKAGE))
                .containsEntry("MarkedEnumWriter.lookup", Set.of("port ReadResultRepository.save"))
                .containsEntry("MarkedEnumLogger.lookup", Set.of("log"));
    }

    @Test
    void unmarkedEnumLookup_WhenItReadsARepository_IsStillNamed() {
        assertThat(offendersIn(READ_RESULT_FIXTURE_CLASSES, READ_RESULT_FIXTURE_PACKAGE))
                .containsEntry("UnmarkedEnumReader.lookup", Set.of("port ReadResultRepository.existsByName"));
    }

    @Test
    void readResultLookup_WhenItReadsARequestCookieAThreadLocalOrABreakerState_IsAllowed() {
        assertThat(offendersIn(READ_RESULT_FIXTURE_CLASSES, PROJECT))
                .doesNotContainKeys("CookieReader.lookup", "ThreadLocalReader.lookup", "BreakerReader.lookup");
    }

    @Test
    void readResultLookup_WhenItAlsoSetsAThreadLocalWritesTheResponseOpensASessionOrTripsABreaker_IsNamed() {
        assertThat(offendersIn(READ_RESULT_FIXTURE_CLASSES, PROJECT))
                .containsEntry("ThreadLocalWriter.lookup", Set.of("jdk java.lang.ThreadLocal.set"))
                .containsEntry("ResponseWriter.lookup",
                        Set.of("external jakarta.servlet.http.HttpServletResponse.setHeader"))
                .containsEntry("SessionOpener.lookup",
                        Set.of("external jakarta.servlet.http.HttpServletRequest.getSession"))
                .containsEntry("BreakerTripper.lookup",
                        Set.of("external io.github.resilience4j.circuitbreaker.CircuitBreaker.transitionToOpenState"));
    }

    @Test
    void readResultLookup_WhenItReadsADeclaredMutableField_IsNamedButAnUndeclaredCopiedListIsNot() {
        assertThat(offendersIn(READ_RESULT_FIXTURE_CLASSES, PROJECT))
                .doesNotContainKey("CopiedReader.lookup")
                .containsEntry("DeclaredReader.lookup", Set.of("bean-field DeclaredReader.names"));
    }

    @Test
    void unmarkedSealedLookup_WhenItReadsARequestCookie_IsStillNamed() {
        assertThat(offendersIn(READ_RESULT_FIXTURE_CLASSES, READ_RESULT_FIXTURE_PACKAGE))
                .containsEntry("UnmarkedCookieReader.lookup", Set.of(
                        "external jakarta.servlet.http.HttpServletRequest.getCookies",
                        "external jakarta.servlet.http.Cookie.getValue"));
    }

    @Test
    void decryption_WhenADecisionOnlyDecryptsWithAGivenIv_IsPure() {
        assertThat(offendersIn(DECRYPTION_FIXTURE_CLASSES, DECRYPTION_FIXTURE_PACKAGE))
                .doesNotContainKey("Decrypter.decide");
    }

    @Test
    void randomness_WhenADecisionDrawsAnIvOrLetsTheCipherDrawIt_IsNamed() {
        assertThat(offendersIn(DECRYPTION_FIXTURE_CLASSES, DECRYPTION_FIXTURE_PACKAGE))
                .containsEntry("RandomDrawer.decide",
                        Set.of("external java.security.SecureRandom.<init>", "external java.security.SecureRandom.nextBytes"))
                .containsEntry("IvDrawingEncrypter.decide", Set.of("external javax.crypto.Cipher.init"));
    }

    @Test
    void ioExceptionMessage_WhenADecisionReadsIt_IsPure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("MessageReader.decide");
    }

    @Test
    void uri_WhenADecisionParsesOne_IsPure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("UriReader.decide");
    }

    @Test
    void springStringUtils_WhenADecisionCallsThem_ArePure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("TextChecker.decide");
    }

    @Test
    void ipAddressMatcher_WhenADecisionBuildsAndMatchesOne_IsPure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("RangeMatcher.decide");
    }

    @Test
    void ipAddressMatcherRequestOverload_WhenADecisionMatchesARequest_IsNamed() {
        assertThat(PURE_OWNER_OFFENDERS).containsEntry("RequestRangeMatcher.decide",
                Set.of("external org.springframework.security.web.util.matcher.IpAddressMatcher.matches"));
    }

    @Test
    void jsoupClean_WhenADecisionCleansAString_IsPure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("HtmlCleaner.decide");
    }

    @Test
    void jsoupConnect_WhenADecisionOpensAConnection_IsNamed() {
        assertThat(PURE_OWNER_OFFENDERS).containsEntry("HtmlFetcher.decide", Set.of("external org.jsoup.Jsoup.connect"));
    }

    @Test
    void redisUriBuilder_WhenADecisionBuildsAUri_IsPure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("RedisUriBuilder.decide");
    }

    @Test
    void redisStandaloneConfigurationConstructor_WhenADecisionBuildsOne_IsPure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("RedisConfigurationCreator.decide");
    }

    @Test
    void redisStandaloneConfigurationSetter_WhenADecisionCallsItOnAConfigurationItBuilt_IsPure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("RedisConfigurationBuilder.decide");
    }

    @Test
    void hikariConfigSetters_WhenADecisionCallsThemOnAReceivedConfig_AreNamed() {
        assertThat(PURE_OWNER_OFFENDERS).containsEntry("PoolConfigurer.decide", Set.of(
                "external com.zaxxer.hikari.HikariConfig.setPassword",
                "external com.zaxxer.hikari.HikariConfig.setPoolName"));
    }

    @Test
    void dataSourcePropertiesGetters_WhenADecisionReadsThem_ArePure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("PropertiesReader.decide");
    }

    @Test
    void hikariConfigConstructorAndPool_WhenADecisionCallsThem_AreNamed() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("PoolConfigCreator.decide", Set.of("external com.zaxxer.hikari.HikariConfig.<init>"))
                .containsEntry("PoolOpener.decide", Set.of("external com.zaxxer.hikari.HikariDataSource.<init>"));
    }

    @Test
    void cookieConstructor_WhenADecisionBuildsOne_IsPure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("CookieCreator.decide");
    }

    @Test
    void pageRequest_WhenADecisionBuildsOneOrRefusesThePage_IsPure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("PageBuilder.decide");
    }

    @Test
    void annotationAttribute_WhenADecisionReadsIt_IsPure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("LabelReader.decide");
    }

    @Test
    void localList_WhenADecisionBuildsAndAddsToIt_IsPure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("LocalListBuilder.decide");
    }

    @Test
    void handedList_WhenADecisionAddsToIt_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("HandedListFiller.decide", Set.of("mutation java.util.List.add"));
    }

    @Test
    void handedStringBuilder_WhenADecisionAppendsToIt_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("HandedTextAppender.decide", Set.of("mutation java.lang.StringBuilder.append"));
    }

    @Test
    void localStringBuilder_WhenADecisionAppendsAndReadsIt_IsPure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("LocalTextJoiner.decide");
    }

    @Test
    void localArray_WhenADecisionStoresIntoIt_IsPure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("LocalArrayFiller.decide");
    }

    @Test
    void handedArray_WhenADecisionStoresIntoIt_IsNamedAsAnArrayWrite() {
        assertThat(PURE_OWNER_OFFENDERS).containsEntry("HandedArrayWriter.decide", Set.of("array-write"));
    }

    @Test
    void localList_WhenStoredInAFieldBeforeTheAdd_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS).containsEntry("FieldListAdder.decide",
                Set.of("field-write FieldListAdder.names", "mutation java.util.List.add"));
    }

    @Test
    void localList_WhenPassedToAnotherMethodBeforeTheAdd_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("PassedListAdder.decide", Set.of("mutation java.util.List.add"));
    }

    @Test
    void localList_WhenALambdaRunByForEachAddsToIt_IsPure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("LambdaListFiller.decide");
    }

    @Test
    void handedList_WhenALambdaRunByForEachAddsToIt_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("HandedLambdaFiller.decide", Set.of("mutation java.util.List.add"));
    }

    @Test
    void localList_WhenALambdaThatAddsToItIsHandedElsewhere_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("StoredLambdaFiller.decide", Set.of("mutation java.util.List.add"));
    }

    @Test
    void freshFactoryResults_WhenADecisionFillsThem_ArePure() {
        assertThat(PURE_OWNER_OFFENDERS)
                .doesNotContainKeys("EnumSetFiller.decide", "CollectedSetNarrower.decide", "BackedSetWalker.decide");
    }

    @Test
    void callResult_WhenItIsAViewOfAHandedList_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("SubListAdder.decide", Set.of("mutation java.util.List.add"));
    }

    @Test
    void loopAllocation_WhenEachIterationBuildsAndHandsOnItsOwnList_IsPure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("LoopAllocator.decide");
    }

    @Test
    void loopAllocation_WhenTheSameListIsAddedToAfterItsHandOff_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("LoopHandedOffAdder.decide", Set.of("mutation java.util.List.add"));
    }

    @Test
    void staticSortTarget_WhenTheListIsAddedToAfterTheSort_IsPure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("SortedThenAdded.decide");
    }

    @Test
    void localList_WhenBuiltOnEveryBranchAndAddedInALoop_IsPure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("BranchedListBuilder.decide");
    }

    @Test
    void list_WhenALocalAndAHandedOneMerge_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("MergedListAdder.decide", Set.of("mutation java.util.List.add"));
    }

    @Test
    void localList_WhenFilledAndThenWrappedInTheResult_IsPure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("WrappedListBuilder.decide");
    }

    @Test
    void varargsArray_WhenADecisionFillsAndPassesIt_IsPure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("VarargsFormatter.decide");
    }

    @Test
    void boundReference_WhenItAddsToAHandedList_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("BoundReferenceFiller.decide", Set.of("mutation java.util.List.add"));
    }

    @Test
    void boundReference_WhenItAddsToALocalList_IsPure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("LocalReferenceFiller.decide");
    }

    @Test
    void unboundReference_WhenACollectorAppendsToItsOwnBuilder_IsPure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("UnboundReferenceCollector.decide");
    }

    @Test
    void arrayFiller_WhenALocalListFillsAHandedArray_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("HandedArrayFiller.decide", Set.of("mutation java.util.List.toArray"));
    }

    @Test
    void arrayFiller_WhenAListFillsALocalArray_IsPure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("LocalArrayCopier.decide");
    }

    @Test
    void handedIterator_WhenADecisionAdvancesIt_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("HandedIteratorAdvancer.decide", Set.of("mutation java.util.Iterator.next"));
    }

    @Test
    void defaultLocale_WhenADecisionSetsIt_IsNamed() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("DefaultLocaleSetter.decide", Set.of("jdk java.util.Locale.setDefault"));
    }

    @Test
    void defaultLocale_WhenADecisionReadsIt_IsNamed() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("DefaultLocaleReader.decide", Set.of("jdk java.util.Locale.getDefault"));
    }

    @Test
    void base64Encode_WhenItWritesIntoAHandedArray_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("HandedArrayEncoder.decide", Set.of("mutation java.util.Base64$Encoder.encode"));
    }

    @Test
    void appendReplacement_WhenItWritesIntoAHandedBuilder_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS).containsEntry("HandedBuilderReplacer.decide",
                Set.of("mutation java.util.regex.Matcher.appendReplacement"));
    }

    @Test
    void appendReplacement_WhenItWritesIntoALocalBuilder_IsPure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("LocalBuilderReplacer.decide");
    }

    @Test
    void getOrDefault_WhenTheDefaultIsHanded_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("HandedDefaultEditor.decide", Set.of("mutation java.util.List.add"));
    }

    @Test
    void runDuringLambda_WhenAHandedElementIsStoredBetweenItsCreationAndItsRun_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("EarlyLambdaElementEditor.decide", Set.of("mutation java.util.List.add"));
    }

    @Test
    void runDuringLambda_WhenEveryElementIsBuiltLocally_IsPure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("InlineLambdaElementEditor.decide");
    }

    @Test
    void getOrDefault_WhenTheDefaultIsBuiltLocally_IsPure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("LocalDefaultEditor.decide");
    }

    @Test
    void computeIfAbsent_WhenTheFunctionReturnsAHandedElement_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("ComputedHandedElementEditor.decide", Set.of("mutation java.util.List.add"));
    }

    @Test
    void collectionsAddAll_WhenItStoresAHandedElement_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("StaticAddedElementEditor.decide", Set.of("mutation java.util.List.add"));
    }

    @Test
    void put_WhenALocalListIsStoredAndEdited_IsPure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("PutLocalElementEditor.decide");
    }

    @Test
    void entrySet_WhenMergedWithAHandedSetBeforeASetValue_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS).containsEntry("EntrySetChoice.decide",
                Set.of("mutation java.util.Map$Entry.setValue", "mutation java.util.List.add"));
    }

    @Test
    void view_WhenAHandedElementStoredThroughItIsEdited_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("ViewStoredElementEditor.decide", Set.of("mutation java.util.List.add"));
    }

    @Test
    void listIterator_WhenAHandedElementAddedThroughItIsEdited_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("ListIteratorStoredElementEditor.decide", Set.of("mutation java.util.List.add"));
    }

    @Test
    void mapEntry_WhenAHandedValueSetThroughItIsEdited_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("EntryStoredElementEditor.decide", Set.of("mutation java.util.List.add"));
    }

    @Test
    void shallowCopy_WhenADecisionEditsAnElementItShares_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("ShallowCopyElementEditor.decide", Set.of("mutation java.util.List.add"));
    }

    @Test
    void localList_WhenAHandedElementStoredInItIsEdited_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("StoredHandedElementEditor.decide", Set.of("mutation java.util.List.add"));
    }

    @Test
    void record_WhenADecisionEditsTheHandedListItWraps_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("RecordFieldEditor.decide", Set.of("mutation java.util.List.add"));
    }

    @Test
    void objectMapperUpdate_WhenItWritesIntoAHandedObject_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS).containsEntry("HandedObjectUpdater.decide",
                Set.of("mutation tools.jackson.databind.ObjectMapper.updateValue"));
    }

    @Test
    void objectMapperWrite_WhenItWritesIntoAHandedGenerator_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS).containsEntry("HandedGeneratorWriter.decide",
                Set.of("mutation tools.jackson.databind.ObjectMapper.writeValue"));
    }

    @Test
    void messageDigest_WhenADecisionUpdatesAHandedOne_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("HandedDigestUpdater.decide", Set.of("mutation java.security.MessageDigest.update"));
    }

    @Test
    void cipher_WhenADecisionInitializesAHandedOne_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("HandedCipherInitializer.decide", Set.of("mutation javax.crypto.Cipher.init"));
    }

    @Test
    void recursiveHandOff_WhenItsSummaryDoesNotSettleWithinTheRoundLimit_LetsEveryArgumentGo() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("RotatingHandOff.decide", Set.of("mutation java.util.List.add"));
    }

    @Test
    void seededLambda_WhenAHelperAppliesItToAChildOfALocalDeepCopy_IsPure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("CopiedChildLambdaEditor.decide");
    }

    @Test
    void seededLambda_WhenAHelperAppliesItToAChildOfAHandedNode_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS).containsEntry("HandedChildLambdaEditor.decide",
                Set.of("mutation tools.jackson.databind.node.ObjectNode.put"));
    }

    @Test
    void streamElements_WhenADecisionEditsChildrenOfALocalDeepCopy_ArePure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("CopiedChildrenStreamer.decide");
    }

    @Test
    void streamElements_WhenADecisionEditsChildrenOfAHandedNode_AreNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS).containsEntry("HandedChildrenStreamer.decide",
                Set.of("mutation tools.jackson.databind.node.ObjectNode.put"));
    }

    @Test
    void constructor_WhenItFillsItsOwnBody_IsPure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("FilledProblemBuilder.decide");
    }

    @Test
    void constructor_WhenItLeaksThisBeforeFillingItsBody_IsNamedAtTheMutationAfterTheLeak() {
        assertThat(PURE_OWNER_OFFENDERS).containsEntry("LeakingProblemBuilder.decide",
                Set.of("mutation org.springframework.http.ProblemDetail.setDetail"));
    }

    @Test
    void jacksonNode_WhenADecisionPutsIntoAHandedOne_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS).containsEntry("HandedNodePutter.decide",
                Set.of("mutation tools.jackson.databind.node.ObjectNode.put"));
    }

    @Test
    void jacksonChild_WhenAHelperEditsAChildOfALocalDeepCopy_IsPure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("CopiedChildEditor.decide");
    }

    @Test
    void jacksonChild_WhenAHelperEditsAChildOfAHandedNode_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS).containsEntry("HandedChildEditor.decide",
                Set.of("mutation tools.jackson.databind.node.ObjectNode.put"));
    }

    @Test
    void builderChain_WhenADecisionBuildsAFreshToken_IsPure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("FreshTokenBuilder.decide");
    }

    @Test
    void builder_WhenADecisionChangesAHandedOne_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS).containsEntry("HandedBuilderMutator.decide",
                Set.of("mutation io.jsonwebtoken.JwtBuilder.subject"));
    }

    @Test
    void thirdPartyType_WhenTheTableDoesNotNameIt_IsNamedAsExternal() {
        assertThat(PURE_OWNER_OFFENDERS).containsEntry("UnlistedLibraryCaller.decide",
                Set.of("external tools.jackson.core.JsonPointer.compile"));
    }

    @Test
    void jsonMapperWriter_WhenADecisionSerializesIntoALocalStringWriter_IsPure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("JsonMapperSerializer.decide");
    }

    @Test
    void claims_WhenADecisionReadsThemThroughMapAndTheirOwnGetter_ArePure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("ClaimsReader.decide");
    }

    @Test
    void writerArgument_WhenADecisionSerializesIntoAHandedWriter_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS).containsEntry("HandedWriterSerializer.decide",
                Set.of("mutation tools.jackson.databind.ObjectMapper.writeValue"));
    }

    @Test
    void writerArgument_WhenADecisionSerializesIntoALocalStringWriter_IsPure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("LocalWriterSerializer.decide");
    }

    @Test
    void pathArgument_WhenAPureOwnerTakesIt_IsNamedAsIo() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("PathSerializer.decide", Set.of("io tools.jackson.databind.ObjectMapper.writeValue"));
    }

    @Test
    void digestOverload_WhenItWritesIntoAHandedArray_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("HandedDigestOutput.decide", Set.of("mutation java.security.MessageDigest.digest"));
    }

    @Test
    void base64BufferOverload_WhenItConsumesAHandedBuffer_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("HandedBufferEncoder.decide", Set.of("mutation java.util.Base64$Encoder.encode"));
    }

    @Test
    void stringGetChars_WhenItWritesIntoAHandedArray_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("HandedCharsCopier.decide", Set.of("mutation java.lang.String.getChars"));
    }

    @Test
    void handedSpliterator_WhenADecisionAdvancesIt_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS).containsEntry("HandedSpliteratorAdvancer.decide",
                Set.of("mutation java.util.Spliterator.tryAdvance"));
    }

    @Test
    void handedEnumeration_WhenADecisionTakesTheNextElement_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS).containsEntry("HandedEnumerationReader.decide",
                Set.of("mutation java.util.Enumeration.nextElement"));
    }

    @Test
    void collectionsList_WhenADecisionDrainsAHandedEnumeration_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("CollectionsListDrainer.decide", Set.of("mutation java.util.Collections.list"));
    }

    @Test
    void utilType_WhenTheTableDoesNotNameIt_IsNamedAsExternal() {
        assertThat(PURE_OWNER_OFFENDERS).containsEntry("UnlistedTypeFormatter.decide", Set.of(
                "external java.util.Formatter.<init>", "external java.util.Formatter.format",
                "external java.util.Formatter.toString"));
    }

    @Test
    void valueType_WhenADecisionReadsAHandedUuid_IsPure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("UuidPrinter.decide");
    }

    @Test
    void iteratorRemove_WhenTheIteratorWalksAHandedList_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("HandedIteratorRemover.decide", Set.of("mutation java.util.Iterator.remove"));
    }

    @Test
    void iteratorRemove_WhenTheIteratorWalksALocalList_IsPure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("LocalIteratorRemover.decide");
    }

    @Test
    void listIteratorSet_WhenTheIteratorWalksAHandedList_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("HandedListIteratorSetter.decide", Set.of("mutation java.util.ListIterator.set"));
    }

    @Test
    void forEachLoop_WhenADecisionReadsAHandedList_IsPure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("LoopReader.decide");
    }

    @Test
    void collectAccumulator_WhenTheReferenceIsAlsoInvokedOnAHandedList_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("StoredReferenceCollector.decide", Set.of("mutation java.util.List.add"));
    }

    @Test
    void unboundReference_WhenItClearsHandedLists_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("HandedListsClearer.decide", Set.of("mutation java.util.List.clear"));
    }

    @Test
    void staticSortReference_WhenItSortsHandedArrays_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("HandedArraysSorter.decide", Set.of("mutation java.util.Arrays.sort"));
    }

    @Test
    void handedStringBuilder_WhenADecisionAppendsACodePoint_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS).containsEntry("HandedCodePointAppender.decide",
                Set.of("mutation java.lang.StringBuilder.appendCodePoint"));
    }

    @Test
    void handedSequencedMap_WhenADecisionPutsFirst_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("HandedMapPrepender.decide", Set.of("mutation java.util.SequencedMap.putFirst"));
    }

    @Test
    void handedStringJoiner_WhenADecisionAddsToIt_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("HandedJoinerAdder.decide", Set.of("mutation java.util.StringJoiner.add"));
    }

    @Test
    void handedBitSet_WhenADecisionSetsABit_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("HandedBitSetter.decide", Set.of("mutation java.util.BitSet.set"));
    }

    @Test
    void staticReplaceAll_WhenADecisionReplacesInAHandedList_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("HandedListReplacer.decide", Set.of("mutation java.util.Collections.replaceAll"));
    }

    @Test
    void staticSort_WhenADecisionSortsAHandedList_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("HandedListSorter.decide", Set.of("mutation java.util.Collections.sort"));
    }

    @Test
    void staticSort_WhenADecisionSortsALocalList_IsPure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("LocalListSorter.decide");
    }

    @Test
    void arraycopy_WhenADecisionCopiesIntoAHandedArray_IsNamedAsAMutation() {
        assertThat(PURE_OWNER_OFFENDERS)
                .containsEntry("HandedArrayCopier.decide", Set.of("mutation java.lang.System.arraycopy"));
    }

    @Test
    void cookieSetter_WhenADecisionCallsItOnACookieItBuilt_IsPure() {
        assertThat(PURE_OWNER_OFFENDERS).doesNotContainKey("CookieBuilder.decide");
    }

    @Test
    void cookieSetter_WhenADecisionCallsItOnAHandedCookie_IsNamed() {
        assertThat(PURE_OWNER_OFFENDERS).containsEntry("HandedCookieConfigurer.decide",
                Set.of("external jakarta.servlet.http.Cookie.setDomain"));
    }

    @Test
    void unpairedOutcome_WhenTheRuleRunsOverTheFixture_IsNamedEitherWay() {
        assertThat(unpairedIn(FIXTURE_CLASSES, FIXTURE_PACKAGE))
                .containsExactly("BarOutcome", "Baz");
    }

    private static Map<String, Set<String>> offendersIn(JavaClasses classes, String within) {
        Map<String, Set<String>> offenders = new TreeMap<>();
        for (JavaClass clazz : classes) {
            for (JavaMethod method : clazz.getMethods()) {
                if (!isDecision(method, within) || isAccessor(method) || isContextRead(method)) {
                    continue;
                }
                Map<String, List<String>> effects = Effects.reachableFrom(method, within,
                        unit -> isAccessor(unit) || isContextRead(unit), permittedFor(method));
                if (!effects.isEmpty()) {
                    offenders.computeIfAbsent(clazz.getSimpleName() + "." + method.getName(), key -> new TreeSet<>())
                            .addAll(effects.keySet());
                }
            }
        }
        return offenders;
    }

    private static boolean isDecision(JavaMethod method, String within) {
        Set<JavaModifier> modifiers = method.getModifiers();
        if (modifiers.contains(JavaModifier.ABSTRACT) || modifiers.contains(JavaModifier.SYNTHETIC)
                || modifiers.contains(JavaModifier.BRIDGE)) {
            return false;
        }
        JavaClass returned = method.getRawReturnType();
        return returned.getPackageName().startsWith(within)
                && (returned.isEnum() || returned.reflect().isSealed())
                && !isCommandOutcome(returned);
    }

    private static Predicate<JavaAccess<?>> permittedFor(JavaMethod method) {
        return method.getRawReturnType().isAnnotatedWith(ReadResult.class)
                ? DecisionPurityTest::isRead
                : call -> false;
    }

    private static boolean isRead(JavaAccess<?> call) {
        if (call instanceof JavaFieldAccess field) {
            return isThreadLocalHolderRead(field);
        }
        JavaClass owner = call.getTargetOwner();
        String name = call.getName();
        if (JDBC_TEMPLATES.contains(owner.getFullName())) {
            return name.startsWith("query");
        }
        if (owner.isAssignableTo(ResultSet.class)) {
            return RESULT_SET_READ.matcher(name).matches();
        }
        if (owner.isAssignableTo(ThreadLocal.class)) {
            return name.equals("get");
        }
        if (owner.isAssignableTo(ServletRequest.class)) {
            return GETTER.matcher(name).matches() && !STATE_CHANGING_REQUEST_GETTER.matcher(name).matches();
        }
        if (owner.isAssignableTo(Cookie.class)) {
            return GETTER.matcher(name).matches();
        }
        if (owner.isAssignableTo(CircuitBreaker.class)) {
            return BREAKER_READS.contains(name);
        }
        return owner.isAssignableTo(Repository.class)
                && call.getTarget() instanceof AccessTarget.CodeUnitAccessTarget target
                && target.resolveMember().filter(DecisionPurityTest::isQueryRead).isPresent();
    }

    private static boolean isThreadLocalHolderRead(JavaFieldAccess access) {
        return access.getAccessType() == JavaFieldAccess.AccessType.GET
                && access.getTarget().resolveMember()
                        .filter(field -> field.getModifiers().contains(JavaModifier.FINAL))
                        .filter(field -> field.getRawType().isAssignableTo(ThreadLocal.class))
                        .isPresent();
    }

    private static boolean isQueryRead(JavaCodeUnit method) {
        if (!method.getModifiers().contains(JavaModifier.ABSTRACT) || !method.getOwner().isAssignableTo(Repository.class)
                || method.isAnnotatedWith(Modifying.class) || method.isAnnotatedWith(Lock.class)) {
            return false;
        }
        return method.tryGetAnnotationOfType(Query.class)
                .map(query -> !LOCKING_SQL.matcher(query.value()).find())
                .orElseGet(() -> DERIVED_READ.matcher(method.getName()).matches());
    }

    private static boolean isCommandOutcome(JavaClass type) {
        return type.getAllRawInterfaces().stream().anyMatch(inherited -> COMMAND_OUTCOME.equals(inherited.getFullName()));
    }

    private static Set<String> unpairedIn(JavaClasses classes, String within) {
        Set<String> unpaired = new TreeSet<>();
        for (JavaClass clazz : classes) {
            if (!clazz.getPackageName().startsWith(within)) {
                continue;
            }
            boolean declaresMarker = clazz.getRawInterfaces().stream()
                    .anyMatch(direct -> COMMAND_OUTCOME.equals(direct.getFullName()));
            boolean named = clazz.getSimpleName().endsWith(OUTCOME_SUFFIX);
            boolean decisionShaped = clazz.isEnum() || clazz.reflect().isSealed();
            if ((declaresMarker && !named) || (named && decisionShaped && !isCommandOutcome(clazz))) {
                unpaired.add(clazz.getSimpleName());
            }
        }
        return unpaired;
    }

    private static boolean isContextRead(JavaCodeUnit unit) {
        return (unit.getOwner().isEquivalentTo(SpringContextAdapter.class) && CONTEXT_READS.contains(unit.getName()))
                || (unit.getOwner().isEquivalentTo(LockOrder.Binding.class) && unit.getName().equals(PROOF_LIVENESS_READ));
    }

    private static boolean isAccessor(JavaCodeUnit unit) {
        if (!(unit instanceof JavaMethod method) || !method.getRawParameterTypes().isEmpty()) {
            return false;
        }
        BytecodeShape shape = shapeOf(method);
        return !shape.branches()
                && shape.calls().equals(List.of("java/lang/ThreadLocal.get"))
                && shape.staticReads().size() == 1
                && isStaticFinal(method.getOwner(), shape.staticReads().getFirst());
    }

    private static boolean isStaticFinal(JavaClass owner, String fieldName) {
        return owner.tryGetField(fieldName)
                .map(JavaField::getModifiers)
                .map(modifiers -> modifiers.contains(JavaModifier.STATIC) && modifiers.contains(JavaModifier.FINAL))
                .orElse(false);
    }

    private record BytecodeShape(List<String> calls, List<String> staticReads, boolean branches) {
    }

    private static BytecodeShape shapeOf(JavaMethod method) {
        String descriptor = Type.getMethodDescriptor(method.reflect());
        List<String> calls = new ArrayList<>();
        List<String> staticReads = new ArrayList<>();
        boolean[] branches = {false};
        String resource = "/" + method.getOwner().getName().replace('.', '/') + ".class";
        try (InputStream bytes = DecisionPurityTest.class.getResourceAsStream(resource)) {
            new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String desc, String signature,
                        String[] exceptions) {
                    if (!name.equals(method.getName()) || !desc.equals(descriptor)) {
                        return null;
                    }
                    return new MethodVisitor(Opcodes.ASM9) {
                        @Override
                        public void visitMethodInsn(int opcode, String owner, String callee, String calleeDesc,
                                boolean isInterface) {
                            calls.add(owner + "." + callee);
                        }

                        @Override
                        public void visitInvokeDynamicInsn(String callee, String calleeDesc, Handle bootstrap,
                                Object... arguments) {
                            calls.add("indy." + callee);
                        }

                        @Override
                        public void visitFieldInsn(int opcode, String owner, String field, String fieldDesc) {
                            if (opcode == Opcodes.GETSTATIC) {
                                staticReads.add(field);
                            } else {
                                calls.add("field." + field);
                            }
                        }

                        @Override
                        public void visitJumpInsn(int opcode, Label label) {
                            branches[0] = true;
                        }

                        @Override
                        public void visitTableSwitchInsn(int min, int max, Label dflt, Label... labels) {
                            branches[0] = true;
                        }

                        @Override
                        public void visitLookupSwitchInsn(Label dflt, int[] keys, Label[] labels) {
                            branches[0] = true;
                        }
                    };
                }
            }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return new BytecodeShape(List.copyOf(calls), List.copyOf(staticReads), branches[0]);
    }
}
