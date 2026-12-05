package org.danteplanner.backend.architecture;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.BaseStream;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import com.tngtech.archunit.core.domain.AccessTarget;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.domain.JavaConstructorCall;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.core.domain.JavaMethodReference;
import com.tngtech.archunit.core.domain.JavaModifier;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.BasicInterpreter;
import org.objectweb.asm.tree.analysis.BasicValue;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.Interpreter;
import org.objectweb.asm.tree.analysis.Value;

import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

import tools.jackson.databind.JsonNode;

import org.danteplanner.backend.shared.failure.Option;

final class ReceiverOrigins {

    static final Map<String, Integer> STATIC_MUTATOR_TARGETS = Map.ofEntries(
            Map.entry("java.util.Arrays.sort", 0), Map.entry("java.util.Arrays.parallelSort", 0),
            Map.entry("java.util.Arrays.fill", 0), Map.entry("java.util.Arrays.setAll", 0),
            Map.entry("java.util.Arrays.parallelSetAll", 0), Map.entry("java.util.Arrays.parallelPrefix", 0),
            Map.entry("java.util.Collections.sort", 0), Map.entry("java.util.Collections.shuffle", 0),
            Map.entry("java.util.Collections.reverse", 0), Map.entry("java.util.Collections.swap", 0),
            Map.entry("java.util.Collections.fill", 0), Map.entry("java.util.Collections.rotate", 0),
            Map.entry("java.util.Collections.addAll", 0), Map.entry("java.util.Collections.copy", 0),
            Map.entry("java.util.Collections.replaceAll", 0), Map.entry("java.util.Collections.list", 0),
            Map.entry("java.lang.System.arraycopy", 2));

    private static final Set<String> BORROWED_ARGUMENTS = Set.of(
            "java.util.regex.Matcher.appendReplacement(java.lang.StringBuilder, java.lang.String)#0",
            "java.util.regex.Matcher.appendTail(java.lang.StringBuilder)#0",
            "java.lang.String.getChars(int, int, char[], int)#2",
            "java.util.Base64$Encoder.encode(byte[], byte[])#1",
            "java.util.ArrayList.toArray(java.lang.Object[])#0",
            "java.util.List.toArray(java.lang.Object[])#0",
            "tools.jackson.databind.ObjectMapper.writeValue(java.io.Writer, java.lang.Object)#0",
            "java.lang.Object.equals(java.lang.Object)#0",
            "java.util.Collection.contains(java.lang.Object)#0",
            "java.util.Collection.containsAll(java.util.Collection)#0",
            "java.util.List.indexOf(java.lang.Object)#0",
            "java.util.Map.containsKey(java.lang.Object)#0",
            "java.util.Map.containsValue(java.lang.Object)#0",
            "java.util.Map.get(java.lang.Object)#0");

    // Library methods whose specification promises a new object.
    private static final Set<String> FRESH_FACTORIES = Set.of(
            "java/util/EnumSet.allOf", "java/util/EnumSet.noneOf", "java/util/EnumSet.copyOf",
            "java/util/EnumSet.of", "java/util/EnumSet.range", "java/util/EnumSet.complementOf",
            "java/util/HashMap.newHashMap", "java/util/HashSet.newHashSet",
            "java/util/LinkedHashMap.newLinkedHashMap", "java/util/LinkedHashSet.newLinkedHashSet",
            "java/util/regex/Pattern.matcher",
            "tools/jackson/databind/JsonNode.deepCopy", "tools/jackson/databind/node/ContainerNode.deepCopy",
            "tools/jackson/databind/node/ObjectNode.deepCopy", "tools/jackson/databind/node/ArrayNode.deepCopy",
            "tools/jackson/databind/ObjectMapper.createObjectNode", "tools/jackson/databind/ObjectMapper.createArrayNode",
            "tools/jackson/databind/json/JsonMapper.createObjectNode",
            "tools/jackson/databind/json/JsonMapper.createArrayNode",
            "tools/jackson/databind/ObjectMapper.readTree", "tools/jackson/databind/json/JsonMapper.readTree",
            "tools/jackson/databind/ObjectReader.readTree",
            "tools/jackson/databind/node/JsonNodeFactory.objectNode",
            "tools/jackson/databind/node/JsonNodeFactory.arrayNode",
            "tools/jackson/databind/json/JsonMapper.builder",
            "tools/jackson/databind/json/JsonMapper.builderWithJackson2Defaults",
            "tools/jackson/databind/json/JsonMapper$Builder.build",
            "io/jsonwebtoken/Jwts.builder", "io/jsonwebtoken/Jwts.parser", "io/jsonwebtoken/JwtParserBuilder.build",
            "com/networknt/schema/SchemaValidatorsConfig.builder",
            "com/networknt/schema/SchemaValidatorsConfig$Builder.build",
            "io/lettuce/core/RedisURI.builder", "io/lettuce/core/RedisURI$Builder.build",
            "org/jsoup/safety/Safelist.none", "org/springframework/http/ProblemDetail.forStatus",
            "java/security/MessageDigest.getInstance", "javax/crypto/Cipher.getInstance",
            "javax/crypto/Mac.getInstance",
            "javax/crypto/KeyGenerator.getInstance");

    // The enhanced for statement calls iterator() once per loop, so an Iterable that handed out a shared
    // iterator would already break nested loops over the same object.
    private static final Map<String, List<Class<?>>> FRESH_ITERATORS = Map.of(
            "iterator", List.of(Iterable.class), "spliterator", List.of(Iterable.class),
            "listIterator", List.of(Collection.class), "descendingIterator", List.of(Collection.class));

    private static final Set<String> CURSOR_MOVES = Set.of(
            "next", "previous", "hasNext", "hasPrevious", "nextIndex", "previousIndex", "forEachRemaining",
            "tryAdvance", "trySplit", "estimateSize", "characteristics", "getExactSizeIfKnown", "hasCharacteristics",
            "getComparator", "nextElement", "hasMoreElements", "asIterator", "nextInt", "nextLong", "nextDouble");

    private static final Set<String> BACKED_SETS = Set.of(
            "java/util/Collections.newSetFromMap", "java/util/Collections.newSequencedSetFromMap");

    private static final Set<String> READ_OUTS = Set.of(
            "path", "get", "required", "requiredAt", "at", "findValue", "findParent", "findPath", "getFirst",
            "getLast", "getValue", "first", "last", "peek", "peekFirst", "peekLast", "element",
            "getBody");

    private static final Set<String> VIEWS = Set.of(
            "elements", "values", "keySet", "subList", "headMap", "tailMap", "subMap", "headSet", "tailSet",
            "subSet", "descendingMap", "descendingSet", "descendingKeySet", "reversed", "navigableKeySet",
            "sequencedKeySet", "sequencedValues");

    private static final Set<String> ENTRY_VIEWS = Set.of("entrySet", "sequencedEntrySet", "properties");

    private static final Set<String> ELEMENT_RESULTS = Set.of(
            "put", "putIfAbsent", "replace", "remove", "set", "poll", "pollFirst", "pollLast", "pop", "removeFirst",
            "removeLast", "compute", "computeIfAbsent", "computeIfPresent", "merge", "pollFirstEntry",
            "pollLastEntry", "putFirst", "putLast", "putObject", "putArray", "withObject", "withArray",
            "withObjectProperty", "withArrayProperty", "addObject", "addArray", "insertObject", "insertArray");

    private static final Set<String> DEFAULTING = Set.of("getOrDefault");

    private static final Set<String> STATIC_CHOICES = Set.of(
            "java/util/Objects.requireNonNullElse", "java/util/Objects.requireNonNullElseGet");

    private static final Set<String> OPTIONAL_CHOICES = Set.of("orElse");

    private static final Set<String> ENTRY_READ_OUTS = Set.of(
            "firstEntry", "lastEntry", "floorEntry", "ceilingEntry", "higherEntry", "lowerEntry");

    private static final List<Class<?>> ITERATOR_TYPES = List.of(Iterator.class);

    private static final Set<String> IMMUTABLE_TYPES = Set.of(
            "java/lang/String", "java/lang/Integer", "java/lang/Long", "java/lang/Short", "java/lang/Byte",
            "java/lang/Character", "java/lang/Boolean", "java/lang/Double", "java/lang/Float", "java/lang/Class",
            "java/math/BigDecimal", "java/math/BigInteger", "java/util/UUID", "java/time/Instant",
            "java/time/Duration", "java/time/LocalDate", "java/time/LocalDateTime", "java/time/OffsetDateTime",
            "java/time/ZonedDateTime");

    private static final Set<String> ELEMENT_MOVES = Set.of("next", "previous", "nextElement");

    private static final List<Class<?>> PART_TYPES = List.of(
            Collection.class, Map.class, Map.Entry.class, Iterator.class, JsonNode.class, ErrorResponseException.class,
            ProblemDetail.class);

    private static final List<Class<?>> STREAM_TYPES = List.of(BaseStream.class);

    private static final List<Class<?>> COLLECTION_TYPES = List.of(Collection.class);

    private static final List<Class<?>> ITERABLE_TYPES = List.of(Iterable.class);

    private static final Set<String> STREAM_KEEPS = Set.of(
            "filter", "peek", "sorted", "distinct", "limit", "skip", "takeWhile", "dropWhile", "sequential",
            "parallel", "unordered", "onClose");

    private static final Set<String> STREAM_SOURCES = Set.of("stream", "parallelStream");

    private static final Set<String> ELEMENT_RUNNERS = Set.of(
            "map", "flatMap", "filter", "peek", "forEach", "forEachOrdered", "anyMatch", "allMatch", "noneMatch",
            "takeWhile", "dropWhile");

    private static final String STREAM_SUPPORT = "java/util/stream/StreamSupport.stream";

    private static final String STREAM_OF = "java/util/stream/Stream.of";

    private static final String STREAM_OF_ONE = "(Ljava/lang/Object;)Ljava/util/stream/Stream;";

    private static final String STREAM_EMPTY = "java/util/stream/Stream.empty";

    private static final List<Class<?>> STORE_TYPES = List.of(Collection.class, Map.class, Map.Entry.class,
            JsonNode.class);

    private static final String OBJECT = "java/lang/Object";

    private static final String CONSTRUCTOR = "<init>";

    private static final String PROJECT = "org/danteplanner/";

    static final Set<String> ARGUMENT_KEEPERS = Set.of(
            "java.util.ArrayList.<init>(java.util.Collection)#0", "java.util.HashMap.<init>(java.util.Map)#0",
            "java.util.HashSet.<init>(java.util.Collection)#0",
            "java.util.LinkedHashSet.<init>(java.util.Collection)#0", "java.util.TreeMap.<init>(java.util.Map)#0",
            "java.util.TreeSet.<init>(java.util.Collection)#0", "java.util.List.addAll(java.util.Collection)#0",
            "java.util.Set.addAll(java.util.Collection)#0", "java.util.Map.putAll(java.util.Map)#0",
            "java.util.Arrays.asList(java.lang.Object[])#0", "java.util.List.of(java.lang.Object[])#0",
            "java.util.Set.of(java.lang.Object[])#0", "java.util.Map.ofEntries(java.util.Map$Entry[])#0",
            "java.util.stream.Stream.of(java.lang.Object[])#0",
            "java.util.Collections.newSetFromMap(java.util.Map)#0",
            "java.util.Collections.unmodifiableList(java.util.List)#0",
            "java.util.Collections.unmodifiableMap(java.util.Map)#0",
            "java.util.Collections.unmodifiableSet(java.util.Set)#0",
            "tools.jackson.databind.node.ObjectNode.set(java.lang.String, tools.jackson.databind.JsonNode)#1",
            "tools.jackson.databind.node.ArrayNode.add(tools.jackson.databind.JsonNode)#0",
            "org.springframework.data.domain.PageImpl.<init>(java.util.List, "
                    + "org.springframework.data.domain.Pageable, long)#0",
            "org.springframework.security.authentication.UsernamePasswordAuthenticationToken.<init>("
                    + "java.lang.Object, java.lang.Object, java.util.Collection)#2",
            "org.springframework.data.redis.listener.RedisMessageListenerContainer.addMessageListener("
                    + "org.springframework.data.redis.connection.MessageListener, java.util.Collection)#1",
            "io.jsonwebtoken.JwtBuilder.claims(java.util.Map)#0");

    private static final Set<String> COPYING_STORES = Set.of("<init>", "addAll", "putAll", "setAll");

    private static final Map<String, Set<String>> READERS_BY_OWNER = new ConcurrentHashMap<>();

    private static final Map<AbstractInsnNode, AbstractInsnNode> CONTENTS = new ConcurrentHashMap<>();

    private static final Map<AbstractInsnNode, AbstractInsnNode> CONTENT_OWNERS = new ConcurrentHashMap<>();

    private static final List<AbstractInsnNode> PLACEHOLDERS = IntStream.range(0, 32)
            .<AbstractInsnNode>mapToObj(index -> new LabelNode())
            .toList();

    private static final String TO_COLLECTION = "java/util/stream/Collectors.toCollection";

    private static final String COLLECTORS = "java/util/stream/Collectors";

    private static final String COLLECT = "java/util/stream/Stream.collect";

    private static final String COLLECT_DESCRIPTOR = "(Ljava/util/stream/Collector;)Ljava/lang/Object;";

    private static final Set<String> STREAMS = Set.of(
            "java/util/stream/Stream", "java/util/stream/IntStream", "java/util/stream/LongStream",
            "java/util/stream/DoubleStream");

    private static final String SUPPLIER_FIRST = "(Ljava/util/function/Supplier;";

    private static final String NULL_CHECK = "java/util/Objects.requireNonNull";

    private static final String NULL_CHECK_FIRST = "(Ljava/lang/Object;";

    private static final String LAMBDA_METAFACTORY = "java/lang/invoke/LambdaMetafactory";

    private static final String LAMBDA_PREFIX = "lambda$";

    private static final List<Class<?>> LAMBDA_RUNNERS = List.of(
            Iterable.class, Map.class, Iterator.class, Optional.class, BaseStream.class, Option.class);

    private static final Map<String, Optional<Class<?>>> CLASSES = new ConcurrentHashMap<>();

    private static final Set<Integer> INSTANCE_HANDLES = Set.of(
            Opcodes.H_INVOKEVIRTUAL, Opcodes.H_INVOKEINTERFACE, Opcodes.H_INVOKESPECIAL);

    private static final Map<String, Optional<ClassMethods>> BY_CLASS = new ConcurrentHashMap<>();

    private static final ReceiverOrigins UNREADABLE = new ReceiverOrigins(Map.of(), Set.of());

    private static final int RECURSION_ROUNDS = 4;

    private static final Map<String, String> PRIMITIVE_DESCRIPTORS = Stream.of(
                    Type.VOID_TYPE, Type.BOOLEAN_TYPE, Type.CHAR_TYPE, Type.BYTE_TYPE, Type.SHORT_TYPE,
                    Type.INT_TYPE, Type.FLOAT_TYPE, Type.LONG_TYPE, Type.DOUBLE_TYPE)
            .collect(Collectors.toUnmodifiableMap(Type::getClassName, Type::getDescriptor));

    private final Map<CallSite, Operands> calls;

    private final Set<ArraySite> sharedArrayStores;

    private ReceiverOrigins(Map<CallSite, Operands> calls, Set<ArraySite> sharedArrayStores) {
        this.calls = calls;
        this.sharedArrayStores = sharedArrayStores;
    }

    enum Receiver {
        FRESH, SHARED, NONE, CURSOR;

        private Receiver and(Receiver other) {
            return this == other ? this : SHARED;
        }
    }

    sealed interface ReceiverOrigin extends Value {

        @Override
        default int getSize() {
            return 1;
        }

        record Fresh(Set<AbstractInsnNode> news) implements ReceiverOrigin {
        }

        record Shared(int size) implements ReceiverOrigin {

            @Override
            public int getSize() {
                return size;
            }
        }

        record Lambda(InvokeDynamicInsnNode site, List<ReceiverOrigin> captured) implements ReceiverOrigin {
        }

        record ConstructorReference() implements ReceiverOrigin {
        }

        record FreshCollector() implements ReceiverOrigin {
        }

        record MethodReference(InvokeDynamicInsnNode site, List<ReceiverOrigin> captured) implements ReceiverOrigin {
        }

        record Cursor(ReceiverOrigin backing) implements ReceiverOrigin {
        }

        record Part(Set<AbstractInsnNode> news) implements ReceiverOrigin {
        }

        record StreamOf(ReceiverOrigin element) implements ReceiverOrigin {
        }

        record SeededLambda(String owner, String key, int tag, List<ReceiverOrigin> captured)
                implements ReceiverOrigin {
        }

        record Nothing() implements ReceiverOrigin {
        }

        record Entries(Set<AbstractInsnNode> news) implements ReceiverOrigin {
        }

        record Lost(Set<AbstractInsnNode> news) implements ReceiverOrigin {
        }

        record Constant() implements ReceiverOrigin {
        }
    }

    sealed interface SeedSlot {

        record SharedSlot() implements SeedSlot {
        }

        record Group(int index) implements SeedSlot {
        }

        record LambdaSlot(String owner, String key, int tag, List<SeedSlot> captured) implements SeedSlot {
        }
    }

    record CallSite(String owner, String name, String parameters, int line) {
    }

    record ArraySite(int line) {
    }

    private record Operands(Receiver receiver, List<Receiver> arguments, List<SeedSlot> seed) {

        private Operands and(Operands other) {
            List<SeedSlot> seeds = seed.equals(other.seed) ? seed : List.of();
            if (arguments.size() != other.arguments.size()) {
                int size = Math.max(arguments.size(), other.arguments.size());
                return new Operands(receiver.and(other.receiver), Collections.nCopies(size, Receiver.SHARED), seeds);
            }
            List<Receiver> both = IntStream.range(0, arguments.size())
                    .mapToObj(index -> arguments.get(index).and(other.arguments.get(index)))
                    .toList();
            return new Operands(receiver.and(other.receiver), both, seeds);
        }
    }

    private record Callee(ClassMethods owner, MethodNode method) {

        private String key() {
            return method.name + method.desc;
        }
    }

    private record Implementation(Callee callee, int tag, List<ReceiverOrigin> captured) {
    }

    private record Seeds(List<SeedSlot> slots, List<Set<AbstractInsnNode>> groups) {
    }

    private record Summary(Set<AbstractInsnNode> letGo, ReceiverOrigin returned,
            Map<AbstractInsnNode, Set<AbstractInsnNode>> holds, Map<String, List<List<ReceiverOrigin>>> invocations) {
    }

    private record Analysis(Map<CallSite, Operands> calls, Set<ArraySite> sharedArrayStores,
            Set<AbstractInsnNode> letGo, ReceiverOrigin returned, Map<AbstractInsnNode, Set<AbstractInsnNode>> holds,
            Map<String, List<List<ReceiverOrigin>>> invocations) {
    }

    private record Invocation(int index, List<ReceiverOrigin> operands) {
    }

    private record LambdaUses(Set<InvokeDynamicInsnNode> runDuringTheirCall,
            Map<AbstractInsnNode, List<InvokeDynamicInsnNode>> passedAt,
            Map<InvokeDynamicInsnNode, ReceiverOrigin> elements, Set<InvokeDynamicInsnNode> merged) {
    }

    private static final Analysis OPTIMISTIC = new Analysis(Map.of(), Set.of(), Set.of(),
            new ReceiverOrigin.Shared(1), Map.of(), Map.of());

    private record ClassMethods(String owner, boolean isFinal, Map<String, MethodNode> methods,
            Map<String, Analysis> analyses) {
    }

    static ReceiverOrigins of(JavaCodeUnit unit, List<SeedSlot> seed) {
        Optional<ClassMethods> owner = classMethods(unit.getOwner().getName());
        String key = unit.getName() + descriptor(unit);
        return owner.filter(methods -> methods.methods().containsKey(key))
                .flatMap(methods -> analysisOf(methods, key, seed, Map.of()))
                .map(analysis -> new ReceiverOrigins(analysis.calls(), analysis.sharedArrayStores()))
                .orElse(UNREADABLE);
    }

    List<SeedSlot> seedOf(JavaAccess<?> access) {
        return siteOf(access).map(calls::get).map(Operands::seed).orElse(List.of());
    }

    Receiver receiverOf(JavaAccess<?> access) {
        if (access instanceof JavaConstructorCall) {
            return Receiver.NONE;
        }
        Receiver unmatched = isStaticTarget(access) ? Receiver.NONE : Receiver.SHARED;
        return siteOf(access).map(site -> calls.containsKey(site) ? calls.get(site).receiver() : unmatched)
                .orElse(Receiver.NONE);
    }

    boolean isFreshArgument(JavaAccess<?> access, int index) {
        return argumentOf(access, index) == Receiver.FRESH;
    }

    Receiver argumentOf(JavaAccess<?> access, int index) {
        return siteOf(access).map(calls::get)
                .filter(operands -> index < operands.arguments().size())
                .map(operands -> operands.arguments().get(index))
                .orElse(Receiver.SHARED);
    }

    boolean storesIntoSharedArray() {
        return !sharedArrayStores.isEmpty();
    }

    private static boolean isStaticTarget(JavaAccess<?> access) {
        return access.getTarget() instanceof AccessTarget.CodeUnitAccessTarget target
                && target.resolveMember().map(member -> member.getModifiers().contains(JavaModifier.STATIC))
                        .orElse(false);
    }

    private static Optional<CallSite> siteOf(JavaAccess<?> access) {
        if (!(access instanceof JavaMethodCall || access instanceof JavaMethodReference
                || access instanceof JavaConstructorCall)
                || !(access.getTarget() instanceof AccessTarget.CodeUnitAccessTarget target)) {
            return Optional.empty();
        }
        String parameters = target.getRawParameterTypes().stream()
                .map(ReceiverOrigins::descriptor)
                .collect(Collectors.joining("", "(", ")"));
        return Optional.of(new CallSite(access.getTargetOwner().getName(), access.getName(), parameters,
                access.getLineNumber()));
    }

    private static Optional<ClassMethods> classMethods(String className) {
        return BY_CLASS.computeIfAbsent(className, ReceiverOrigins::read);
    }

    private static Optional<ClassMethods> read(String className) {
        String resource = className.replace('.', '/') + ".class";
        ClassNode owner = new ClassNode();
        try (InputStream bytes = ReceiverOrigins.class.getClassLoader().getResourceAsStream(resource)) {
            if (bytes == null) {
                return Optional.empty();
            }
            new ClassReader(bytes).accept(owner, ClassReader.SKIP_FRAMES);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Map<String, MethodNode> methods = owner.methods.stream()
                .filter(method -> method.instructions.size() > 0)
                .collect(Collectors.toUnmodifiableMap(method -> method.name + method.desc, method -> method));
        return Optional.of(new ClassMethods(owner.name, (owner.access & Opcodes.ACC_FINAL) != 0, methods,
                new ConcurrentHashMap<>()));
    }

    private static Optional<Analysis> analysisOf(ClassMethods owner, String key, List<SeedSlot> seed,
            Map<String, Assumption> inProgress) {
        String cacheKey = key + seed;
        String id = owner.owner() + "." + cacheKey;
        Optional<Analysis> known = Optional.ofNullable(owner.analyses().get(cacheKey));
        if (known.isPresent()) {
            return known;
        }
        if (inProgress.containsKey(id)) {
            Assumption assumption = inProgress.get(id);
            assumption.used = true;
            return Optional.of(assumption.analysis);
        }
        MethodNode method = owner.methods().get(key);
        Set<Assumption> outerUnused = inProgress.values().stream()
                .filter(assumption -> !assumption.used)
                .collect(Collectors.toSet());
        Assumption assumption = new Assumption(OPTIMISTIC);
        Analysis analysis = OPTIMISTIC;
        boolean converged = false;
        for (int round = 0; round < RECURSION_ROUNDS && !converged; round++) {
            Map<String, Assumption> deeper = new HashMap<>(inProgress);
            deeper.put(id, assumption);
            analysis = analyze(owner, method, seeded(method, seed), Set.of(), deeper);
            converged = !assumption.used || sameSummary(analysis, assumption.analysis);
            assumption = new Assumption(analysis);
        }
        if (!converged) {
            Analysis unseeded = seed.isEmpty()
                    ? analysis
                    : analysisOf(owner, key, List.of(), inProgress).orElse(analysis);
            Set<AbstractInsnNode> letGo = new HashSet<>(unseeded.letGo());
            letGo.addAll(PLACEHOLDERS);
            analysis = new Analysis(unseeded.calls(), unseeded.sharedArrayStores(), Set.copyOf(letGo),
                    new ReceiverOrigin.Shared(1), Map.of(), unseeded.invocations());
        }
        if (outerUnused.stream().noneMatch(outer -> outer.used)) {
            owner.analyses().putIfAbsent(cacheKey, analysis);
        }
        return Optional.of(analysis);
    }

    private static boolean sameSummary(Analysis first, Analysis second) {
        return placeholders(first.letGo()).equals(placeholders(second.letGo()))
                && first.returned().equals(second.returned()) && first.holds().equals(second.holds());
    }

    private static Set<AbstractInsnNode> placeholders(Set<AbstractInsnNode> news) {
        return news.stream().filter(node -> !isOwn(node)).collect(Collectors.toSet());
    }

    private static final class Assumption {

        private final Analysis analysis;

        private boolean used;

        private Assumption(Analysis analysis) {
            this.analysis = analysis;
        }
    }

    private static Map<Integer, ReceiverOrigin> seeded(MethodNode method, List<SeedSlot> seed) {
        Map<Integer, ReceiverOrigin> captured = new HashMap<>();
        List<Integer> sizes = new ArrayList<>();
        if ((method.access & Opcodes.ACC_STATIC) == 0) {
            sizes.add(1);
        }
        Stream.of(Type.getArgumentTypes(method.desc)).forEach(type -> sizes.add(type.getSize()));
        int local = 0;
        for (int operand = 0; operand < sizes.size(); operand++) {
            int slot = local;
            if (operand < seed.size()) {
                valueOf(seed.get(operand)).ifPresent(value -> captured.put(slot, value));
            }
            local += sizes.get(operand);
        }
        if (method.name.equals(CONSTRUCTOR) && !captured.containsKey(0)) {
            captured.put(0, new ReceiverOrigin.Fresh(Set.of(new LabelNode())));
        }
        return captured;
    }

    private static Optional<ReceiverOrigin> valueOf(SeedSlot slot) {
        return switch (slot) {
            case SeedSlot.SharedSlot shared -> Optional.empty();
            case SeedSlot.Group group -> Optional.of(new ReceiverOrigin.Part(Set.of(PLACEHOLDERS.get(group.index()))));
            case SeedSlot.LambdaSlot lambda -> Optional.of(new ReceiverOrigin.SeededLambda(lambda.owner(),
                    lambda.key(), lambda.tag(), lambda.captured().stream()
                            .map(captured -> valueOf(captured).orElse(new ReceiverOrigin.Shared(1)))
                            .toList()));
        };
    }

    private static Optional<Callee> resolve(MethodInsnNode call) {
        if (!call.owner.startsWith(PROJECT)) {
            return Optional.empty();
        }
        return classMethods(call.owner.replace('/', '.')).flatMap(owner -> Optional
                .ofNullable(owner.methods().get(call.name + call.desc))
                .filter(method -> owner.isFinal() || call.name.equals(CONSTRUCTOR)
                        || (method.access & (Opcodes.ACC_STATIC | Opcodes.ACC_PRIVATE | Opcodes.ACC_FINAL)) != 0)
                .map(method -> new Callee(owner, method)));
    }

    private static Optional<Implementation> implementationOf(ReceiverOrigin value) {
        return switch (value) {
            case ReceiverOrigin.Lambda lambda -> implementation(lambda.site())
                    .flatMap(target -> implementationOf(target.getOwner(), target.getName() + target.getDesc(),
                            target.getTag(), lambda.captured()));
            case ReceiverOrigin.MethodReference reference -> implementation(reference.site())
                    .flatMap(target -> implementationOf(target.getOwner(), target.getName() + target.getDesc(),
                            target.getTag(), reference.captured()));
            case ReceiverOrigin.SeededLambda seeded ->
                    implementationOf(seeded.owner(), seeded.key(), seeded.tag(), seeded.captured());
            default -> Optional.empty();
        };
    }

    private static Optional<Implementation> implementationOf(String owner, String key, int tag,
            List<ReceiverOrigin> captured) {
        if (!owner.startsWith(PROJECT) || tag == Opcodes.H_NEWINVOKESPECIAL) {
            return Optional.empty();
        }
        return classMethods(owner.replace('/', '.'))
                .flatMap(methods -> Optional.ofNullable(methods.methods().get(key))
                        .map(method -> new Implementation(new Callee(methods, method), tag, captured)));
    }

    private static Optional<List<ReceiverOrigin>> invocation(Implementation found, List<ReceiverOrigin> arguments) {
        MethodNode method = found.callee().method();
        int expected = Type.getArgumentTypes(method.desc).length + ((method.access & Opcodes.ACC_STATIC) == 0 ? 1 : 0);
        List<ReceiverOrigin> operands = new ArrayList<>(found.captured());
        operands.addAll(arguments);
        return operands.size() == expected ? Optional.of(operands) : Optional.empty();
    }

    private static Optional<Summary> summarize(Callee callee, List<ReceiverOrigin> operands, AbstractInsnNode site,
            Map<String, Assumption> inProgress) {
        Seeds seeds = seedsOf(operands, Set.of());
        return analysisOf(callee.owner(), callee.key(), seeds.slots(), inProgress).map(analysis -> {
            Set<AbstractInsnNode> letGo = mapNews(analysis.letGo().stream()
                    .filter(node -> !isOwn(node))
                    .collect(Collectors.toSet()), seeds, site);
            operands.stream()
                    .filter(ReceiverOrigin.Lost.class::isInstance)
                    .forEach(lost -> letGo.addAll(freshNews(lost)));
            Map<AbstractInsnNode, Set<AbstractInsnNode>> holds = new HashMap<>();
            analysis.holds().forEach((holder, held) -> {
                Set<AbstractInsnNode> heldNews = mapNews(held, seeds, site);
                mapNews(Set.of(holder), seeds, site).forEach(news ->
                        holds.computeIfAbsent(news, any -> new HashSet<>()).addAll(heldNews));
            });
            Map<String, List<List<ReceiverOrigin>>> invocations = new HashMap<>();
            analysis.invocations().forEach((implementation, calls) -> invocations.put(implementation, calls.stream()
                    .map(invoked -> invoked.stream().map(value -> mapValue(value, seeds, site)).toList())
                    .toList()));
            return new Summary(letGo, mapValue(analysis.returned(), seeds, site), holds, invocations);
        });
    }

    private static Optional<Summary> summarizeImplementation(ReceiverOrigin value, List<ReceiverOrigin> arguments,
            AbstractInsnNode site, Map<String, Assumption> inProgress) {
        return implementationOf(value).flatMap(found -> invocation(found, arguments)
                .flatMap(operands -> summarize(found.callee(), operands, site, inProgress)));
    }

    private static Set<AbstractInsnNode> mapNews(Set<AbstractInsnNode> news, Seeds seeds, AbstractInsnNode site) {
        Set<AbstractInsnNode> mapped = new HashSet<>();
        for (AbstractInsnNode node : news) {
            mapped.addAll(mapNode(node, seeds, site));
        }
        return mapped;
    }

    private static Set<AbstractInsnNode> mapNode(AbstractInsnNode node, Seeds seeds, AbstractInsnNode site) {
        if (CONTENT_OWNERS.containsKey(node)) {
            return contentsOf(mapNode(CONTENT_OWNERS.get(node), seeds, site));
        }
        int group = PLACEHOLDERS.indexOf(node);
        if (group >= 0) {
            return group < seeds.groups().size() ? seeds.groups().get(group) : Set.of();
        }
        return Set.of(site);
    }

    private static ReceiverOrigin mapValue(ReceiverOrigin value, Seeds seeds, AbstractInsnNode site) {
        return switch (value) {
            case ReceiverOrigin.Fresh fresh -> {
                Set<AbstractInsnNode> mapped = mapNews(fresh.news(), seeds, site);
                yield mapped.isEmpty() ? new ReceiverOrigin.Shared(1)
                        : fresh.news().stream().anyMatch(news -> !isOwn(news))
                                ? new ReceiverOrigin.Part(mapped)
                                : new ReceiverOrigin.Fresh(mapped);
            }
            case ReceiverOrigin.Part part -> {
                Set<AbstractInsnNode> mapped = mapNews(part.news(), seeds, site);
                yield mapped.isEmpty() ? new ReceiverOrigin.Shared(1) : new ReceiverOrigin.Part(mapped);
            }
            case ReceiverOrigin.StreamOf stream -> new ReceiverOrigin.StreamOf(mapValue(stream.element(), seeds, site));
            case ReceiverOrigin.Entries entries -> {
                Set<AbstractInsnNode> mapped = mapNews(entries.news(), seeds, site);
                yield mapped.isEmpty() ? new ReceiverOrigin.Shared(1) : new ReceiverOrigin.Entries(mapped);
            }
            case ReceiverOrigin.Lost lost -> {
                Set<AbstractInsnNode> mapped = mapNews(lost.news(), seeds, site);
                yield mapped.isEmpty() ? new ReceiverOrigin.Shared(1) : new ReceiverOrigin.Lost(mapped);
            }
            case ReceiverOrigin.Cursor cursor -> new ReceiverOrigin.Cursor(mapValue(cursor.backing(), seeds, site));
            case ReceiverOrigin.SeededLambda lambda -> new ReceiverOrigin.SeededLambda(lambda.owner(), lambda.key(),
                    lambda.tag(), lambda.captured().stream().map(captured -> mapValue(captured, seeds, site)).toList());
            case ReceiverOrigin.Constant constant -> constant;
            case ReceiverOrigin.Nothing nothing -> nothing;
            default -> new ReceiverOrigin.Shared(value.getSize());
        };
    }

    private static Seeds seedsOf(List<ReceiverOrigin> operands, Set<AbstractInsnNode> escaped) {
        Map<Set<AbstractInsnNode>, Integer> groups = new LinkedHashMap<>();
        List<SeedSlot> slots = operands.stream().map(value -> slotOf(value, escaped, groups)).toList();
        return slots.stream().allMatch(SeedSlot.SharedSlot.class::isInstance)
                ? new Seeds(List.of(), List.of())
                : new Seeds(slots, List.copyOf(groups.keySet()));
    }

    private static SeedSlot slotOf(ReceiverOrigin value, Set<AbstractInsnNode> escaped,
            Map<Set<AbstractInsnNode>, Integer> groups) {
        Set<AbstractInsnNode> news = partNews(value);
        if (!news.isEmpty()) {
            boolean fresh = news.stream().noneMatch(escaped::contains)
                    && (groups.containsKey(news) || groups.size() < PLACEHOLDERS.size());
            return fresh ? new SeedSlot.Group(groups.computeIfAbsent(news, key -> groups.size()))
                    : new SeedSlot.SharedSlot();
        }
        return implementationOf(value)
                .<SeedSlot>map(found -> new SeedSlot.LambdaSlot(found.callee().owner().owner(), found.callee().key(),
                        found.tag(), found.captured().stream().map(captured -> slotOf(captured, escaped, groups))
                                .toList()))
                .orElse(new SeedSlot.SharedSlot());
    }

    private static AbstractInsnNode contentsOf(AbstractInsnNode owner) {
        return CONTENTS.computeIfAbsent(owner, any -> {
            AbstractInsnNode contents = new LabelNode();
            CONTENT_OWNERS.put(contents, owner);
            return contents;
        });
    }

    private static Set<AbstractInsnNode> contentsOf(Set<AbstractInsnNode> owners) {
        return owners.stream().map(ReceiverOrigins::contentsOf).collect(Collectors.toSet());
    }

    private static AbstractInsnNode rootOf(AbstractInsnNode node) {
        AbstractInsnNode current = node;
        while (CONTENT_OWNERS.containsKey(current)) {
            current = CONTENT_OWNERS.get(current);
        }
        return current;
    }

    private static boolean isOwn(AbstractInsnNode node) {
        return !PLACEHOLDERS.contains(rootOf(node));
    }

    private static Set<AbstractInsnNode> partNews(ReceiverOrigin value) {
        return switch (value) {
            case ReceiverOrigin.Fresh fresh -> fresh.news();
            case ReceiverOrigin.Part part -> part.news();
            case ReceiverOrigin.Entries entries -> entries.news();
            default -> Set.of();
        };
    }

    private static Set<AbstractInsnNode> elementNews(ReceiverOrigin container) {
        return container instanceof ReceiverOrigin.Entries entries
                ? entries.news()
                : contentsOf(partNews(container));
    }

    private static Analysis analyze(ClassMethods owner, MethodNode method, Map<Integer, ReceiverOrigin> captured,
            Set<AbstractInsnNode> escapedOnEntry, Map<String, Assumption> inProgress) {
        OriginInterpreter interpreter = new OriginInterpreter(owner.owner(), captured, inProgress);
        EdgeRecordingAnalyzer analyzer = new EdgeRecordingAnalyzer(interpreter, method.instructions.size());
        Frame<ReceiverOrigin>[] frames;
        try {
            frames = analyzer.analyze(owner.owner(), method);
        } catch (AnalyzerException e) {
            throw new IllegalStateException("cannot analyze " + owner.owner() + "." + method.name + method.desc, e);
        }
        AbstractInsnNode[] instructions = method.instructions.toArray();
        LambdaUses lambdas = lambdaUses(instructions, frames, interpreter.mergedReferences);
        Set<InvokeDynamicInsnNode> onFreshReceivers = referencesOnAFreshSupply(instructions, frames,
                interpreter.mergedReferences);
        Map<AbstractInsnNode, Set<AbstractInsnNode>> letGoByBody = new HashMap<>();
        for (InvokeDynamicInsnNode site : lambdas.runDuringTheirCall()) {
            letGoByBody.put(site, body(owner, site)
                    .map(body -> analyze(owner, body, bodyContext(site, frames[method.instructions.indexOf(site)],
                            lambdas), Set.of(), inProgress).letGo())
                    .orElse(Set.of()));
        }
        Map<AbstractInsnNode, Set<AbstractInsnNode>> holds = new HashMap<>();
        List<Set<AbstractInsnNode>> letGo = new ArrayList<>();
        for (int index = 0; index < instructions.length; index++) {
            letGo.add(frames[index] == null
                    ? Set.of()
                    : letGoAt(instructions[index], frames[index], lambdas, letGoByBody, holds, inProgress));
        }
        List<Set<AbstractInsnNode>> escapedBefore = escapedBefore(instructions, frames, analyzer.successors, letGo,
                allocations(frames), escapedOnEntry, holds);
        Map<String, List<Invocation>> invocations = invocations(instructions, frames, inProgress);
        Map<CallSite, Operands> calls = new HashMap<>();
        Set<ArraySite> stores = new HashSet<>();
        List<ReceiverOrigin> returns = new ArrayList<>();
        int line = 0;
        for (int index = 0; index < instructions.length; index++) {
            AbstractInsnNode instruction = instructions[index];
            Frame<ReceiverOrigin> frame = frames[index];
            if (instruction instanceof LineNumberNode number) {
                line = number.line;
            }
            if (frame == null) {
                continue;
            }
            Set<AbstractInsnNode> escaped = escapedBefore.get(index);
            if (instruction.getOpcode() == Opcodes.ARETURN) {
                returns.add(returnable(frame.getStack(frame.getStackSize() - 1), escaped));
            }
            if (instruction instanceof MethodInsnNode call) {
                int arguments = Type.getArgumentTypes(call.desc).length;
                Receiver receiver = call.getOpcode() == Opcodes.INVOKESTATIC
                        ? Receiver.NONE
                        : target(frame.getStack(frame.getStackSize() - arguments - 1), call.name, escaped);
                CallSite site = new CallSite(call.owner.replace('/', '.'), call.name, parameters(call.desc), line);
                List<SeedSlot> seed = resolve(call).isPresent()
                        ? seedsOf(consumedOperands(call, frame), escaped).slots()
                        : List.of();
                calls.merge(site, new Operands(receiver, argumentOrigins(stackTop(frame, arguments), escaped), seed),
                        Operands::and);
            } else if (instruction instanceof InvokeDynamicInsnNode dynamic && implementation(dynamic).isPresent()) {
                Handle target = implementation(dynamic).get();
                List<ReceiverOrigin> capturedValues = stackTop(frame, Type.getArgumentTypes(dynamic.desc).length);
                Receiver receiver = !INSTANCE_HANDLES.contains(target.getTag())
                        ? Receiver.NONE
                        : !capturedValues.isEmpty()
                                ? target(capturedValues.getFirst(), target.getName(), escaped)
                                : onFreshReceivers.contains(dynamic) ? Receiver.FRESH : Receiver.SHARED;
                CallSite site = new CallSite(target.getOwner().replace('/', '.'), target.getName(),
                        parameters(target.getDesc()), line);
                calls.merge(site, new Operands(receiver, List.of(), List.of()), Operands::and);
                Map<Integer, ReceiverOrigin> context = lambdas.runDuringTheirCall().contains(dynamic)
                        ? bodyContext(dynamic, frame, lambdas)
                        : Map.of();
                Set<AbstractInsnNode> bodyEntry = lambdas.runDuringTheirCall().contains(dynamic)
                        ? escapedWhereRun(dynamic, escaped, lambdas, method, escapedBefore)
                        : Set.of();
                List<Invocation> invoked = invocations.getOrDefault(
                        target.getOwner() + "." + target.getName() + target.getDesc(), List.of());
                List<Analysis> bodies = body(owner, dynamic).stream()
                        .flatMap(body -> lambdas.runDuringTheirCall().contains(dynamic) || invoked.isEmpty()
                                ? Stream.of(analyze(owner, body, context, bodyEntry, inProgress))
                                : invoked.stream().flatMap(invocation -> analysisOf(owner, body.name + body.desc,
                                        seedsOf(invocation.operands(), escapedBefore.get(invocation.index())).slots(),
                                        inProgress).stream()))
                        .toList();
                for (Analysis body : bodies) {
                    body.calls().forEach((bodySite, operands) -> calls.merge(bodySite, operands, Operands::and));
                    stores.addAll(body.sharedArrayStores());
                }
            } else if (isArrayStore(instruction.getOpcode())
                    && receiver(frame.getStack(frame.getStackSize() - 3), escaped) == Receiver.SHARED) {
                stores.add(new ArraySite(line));
            }
        }
        Set<AbstractInsnNode> allLetGo = letGo.stream().flatMap(Set::stream).collect(Collectors.toSet());
        ReceiverOrigin returned = returns.stream().reduce(interpreter::merge).orElse(new ReceiverOrigin.Shared(1));
        Map<String, List<List<ReceiverOrigin>>> invoked = new HashMap<>();
        invocations.forEach((implementation, found) -> invoked.put(implementation,
                found.stream().map(Invocation::operands).toList()));
        return new Analysis(Map.copyOf(calls), Set.copyOf(stores), Set.copyOf(allLetGo), returned, Map.copyOf(holds),
                Map.copyOf(invoked));
    }

    private static Map<String, List<Invocation>> invocations(AbstractInsnNode[] instructions,
            Frame<ReceiverOrigin>[] frames, Map<String, Assumption> inProgress) {
        Map<String, List<Invocation>> invocations = new HashMap<>();
        for (int index = 0; index < instructions.length; index++) {
            if (frames[index] == null || !(instructions[index] instanceof MethodInsnNode call)) {
                continue;
            }
            int at = index;
            List<ReceiverOrigin> operands = consumedOperands(call, frames[index]);
            if (call.getOpcode() != Opcodes.INVOKESTATIC
                    && operands.getFirst() instanceof ReceiverOrigin.SeededLambda seeded) {
                List<ReceiverOrigin> invokedWith = new ArrayList<>(seeded.captured());
                invokedWith.addAll(operands.subList(1, operands.size()));
                invocations.computeIfAbsent(seeded.owner() + "." + seeded.key(), any -> new ArrayList<>())
                        .add(new Invocation(at, invokedWith));
                summarizeImplementation(seeded, operands.subList(1, operands.size()), call, inProgress)
                        .ifPresent(summary -> addInvocations(invocations, summary, at));
            }
            if (runsLambdas(call.owner)) {
                ReceiverOrigin element = elementOf(call, frames[index]).orElse(new ReceiverOrigin.Shared(1));
                for (ReceiverOrigin argument : stackTop(frames[index], Type.getArgumentTypes(call.desc).length)) {
                    if (argument instanceof ReceiverOrigin.SeededLambda seeded) {
                        List<ReceiverOrigin> invokedWith = new ArrayList<>(seeded.captured());
                        invokedWith.add(element);
                        invocations.computeIfAbsent(seeded.owner() + "." + seeded.key(), any -> new ArrayList<>())
                                .add(new Invocation(at, invokedWith));
                    }
                }
            }
            resolve(call).flatMap(callee -> summarize(callee, operands, call, inProgress))
                    .ifPresent(summary -> addInvocations(invocations, summary, at));
        }
        return invocations;
    }

    private static void addInvocations(Map<String, List<Invocation>> invocations, Summary summary, int index) {
        summary.invocations().forEach((implementation, calls) -> calls.forEach(operands ->
                invocations.computeIfAbsent(implementation, any -> new ArrayList<>())
                        .add(new Invocation(index, operands))));
    }

    private static ReceiverOrigin returnable(ReceiverOrigin value, Set<AbstractInsnNode> escaped) {
        boolean ownEscaped = freshNews(value).stream()
                .anyMatch(news -> isOwn(news) && escaped.contains(news));
        return ownEscaped ? new ReceiverOrigin.Shared(1) : value;
    }

    private static Set<AbstractInsnNode> escapedWhereRun(InvokeDynamicInsnNode site, Set<AbstractInsnNode> atCreation,
            LambdaUses lambdas, MethodNode method, List<Set<AbstractInsnNode>> escapedBefore) {
        Set<AbstractInsnNode> escaped = new HashSet<>(atCreation);
        lambdas.passedAt().forEach((runner, passed) -> {
            if (passed.contains(site)) {
                escaped.addAll(escapedBefore.get(method.instructions.indexOf(runner)));
            }
        });
        return escaped;
    }

    private static Map<Integer, ReceiverOrigin> bodyContext(InvokeDynamicInsnNode site, Frame<ReceiverOrigin> frame,
            LambdaUses lambdas) {
        Map<Integer, ReceiverOrigin> context = capturedAt(site, frame);
        int local = stackTop(frame, Type.getArgumentTypes(site.desc).length).stream()
                .mapToInt(ReceiverOrigin::getSize)
                .sum();
        Optional.ofNullable(lambdas.elements().get(site)).ifPresent(element -> context.put(local, element));
        return context;
    }

    private static Optional<Handle> implementation(InvokeDynamicInsnNode dynamic) {
        return dynamic.bsm.getOwner().equals(LAMBDA_METAFACTORY) && dynamic.bsmArgs.length > 1
                && dynamic.bsmArgs[1] instanceof Handle target
                ? Optional.of(target)
                : Optional.empty();
    }

    private static Optional<MethodNode> body(ClassMethods owner, InvokeDynamicInsnNode site) {
        return implementation(site)
                .filter(target -> target.getOwner().equals(owner.owner()) && target.getName().startsWith(LAMBDA_PREFIX))
                .map(target -> owner.methods().get(target.getName() + target.getDesc()));
    }

    private static Map<Integer, ReceiverOrigin> capturedAt(InvokeDynamicInsnNode site, Frame<ReceiverOrigin> frame) {
        Map<Integer, ReceiverOrigin> captured = new HashMap<>();
        int local = 0;
        for (ReceiverOrigin value : stackTop(frame, Type.getArgumentTypes(site.desc).length)) {
            captured.put(local, value);
            local += value.getSize();
        }
        return captured;
    }

    private static Optional<ReceiverOrigin> elementOf(MethodInsnNode call, Frame<ReceiverOrigin> frame) {
        if (call.getOpcode() == Opcodes.INVOKESTATIC) {
            return Optional.empty();
        }
        ReceiverOrigin receiver = frame.getStack(frame.getStackSize() - Type.getArgumentTypes(call.desc).length - 1);
        if (receiver instanceof ReceiverOrigin.StreamOf stream && ELEMENT_RUNNERS.contains(call.name)) {
            return Optional.of(stream.element());
        }
        if (call.name.equals("forEach") && isA(call.owner, ITERABLE_TYPES)
                && receiver instanceof ReceiverOrigin.Lost lost) {
            return Optional.of(new ReceiverOrigin.Lost(contentsOf(lost.news())));
        }
        if (call.name.equals("forEach") && isA(call.owner, ITERABLE_TYPES) && !partNews(receiver).isEmpty()) {
            return Optional.of(new ReceiverOrigin.Part(elementNews(receiver)));
        }
        return Optional.empty();
    }

    private static LambdaUses lambdaUses(AbstractInsnNode[] instructions, Frame<ReceiverOrigin>[] frames,
            Set<InvokeDynamicInsnNode> merged) {
        Set<InvokeDynamicInsnNode> used = new HashSet<>();
        Set<InvokeDynamicInsnNode> disqualified = new HashSet<>(merged);
        Map<AbstractInsnNode, List<InvokeDynamicInsnNode>> passedAt = new HashMap<>();
        Map<InvokeDynamicInsnNode, ReceiverOrigin> elements = new HashMap<>();
        for (int index = 0; index < instructions.length; index++) {
            AbstractInsnNode instruction = instructions[index];
            Frame<ReceiverOrigin> frame = frames[index];
            if (frame == null) {
                continue;
            }
            List<ReceiverOrigin> runDuring = List.of();
            List<ReceiverOrigin> otherwise = List.of();
            Optional<ReceiverOrigin> element = Optional.empty();
            if (instruction instanceof MethodInsnNode call) {
                int arguments = Type.getArgumentTypes(call.desc).length;
                List<ReceiverOrigin> passed = stackTop(frame, arguments);
                if (runsLambdas(call.owner)) {
                    runDuring = passed;
                    element = elementOf(call, frame);
                } else {
                    otherwise = passed;
                }
                if (call.getOpcode() != Opcodes.INVOKESTATIC) {
                    otherwise = new ArrayList<>(otherwise);
                    otherwise.add(frame.getStack(frame.getStackSize() - arguments - 1));
                }
            } else if (instruction instanceof InvokeDynamicInsnNode dynamic) {
                otherwise = stackTop(frame, Type.getArgumentTypes(dynamic.desc).length);
            } else if (releasesTop(instruction.getOpcode())) {
                otherwise = List.of(frame.getStack(frame.getStackSize() - 1));
            }
            for (ReceiverOrigin value : runDuring) {
                if (value instanceof ReceiverOrigin.Lambda lambda) {
                    used.add(lambda.site());
                    passedAt.computeIfAbsent(instruction, call -> new ArrayList<>()).add(lambda.site());
                    element.ifPresent(origin -> elements.merge(lambda.site(), origin,
                            (first, second) -> first.equals(second) ? first : new ReceiverOrigin.Shared(1)));
                }
            }
            for (ReceiverOrigin value : otherwise) {
                if (value instanceof ReceiverOrigin.Lambda lambda) {
                    disqualified.add(lambda.site());
                }
            }
        }
        used.removeAll(disqualified);
        Map<AbstractInsnNode, List<InvokeDynamicInsnNode>> qualifyingPasses = new HashMap<>();
        passedAt.forEach((call, sites) -> qualifyingPasses.put(call,
                sites.stream().filter(used::contains).toList()));
        elements.keySet().retainAll(used);
        return new LambdaUses(Set.copyOf(used), qualifyingPasses, Map.copyOf(elements), Set.copyOf(merged));
    }

    private static Set<InvokeDynamicInsnNode> referencesOnAFreshSupply(AbstractInsnNode[] instructions,
            Frame<ReceiverOrigin>[] frames, Set<InvokeDynamicInsnNode> merged) {
        Set<InvokeDynamicInsnNode> references = new HashSet<>();
        Set<InvokeDynamicInsnNode> disqualified = new HashSet<>(merged);
        for (int index = 0; index < instructions.length; index++) {
            Frame<ReceiverOrigin> frame = frames[index];
            if (frame == null) {
                continue;
            }
            List<ReceiverOrigin> consumed = consumedOperands(instructions[index], frame);
            int accumulatorsFrom = consumed.size() - 2;
            boolean freshSupply = isThreeArgumentCollect(instructions[index])
                    && consumed.get(consumed.size() - 3) instanceof ReceiverOrigin.ConstructorReference;
            for (int position = 0; position < consumed.size(); position++) {
                if (consumed.get(position) instanceof ReceiverOrigin.MethodReference reference) {
                    (freshSupply && position >= accumulatorsFrom ? references : disqualified).add(reference.site());
                }
            }
        }
        references.removeAll(disqualified);
        return references;
    }

    private static boolean isThreeArgumentCollect(AbstractInsnNode instruction) {
        return instruction instanceof MethodInsnNode call && STREAMS.contains(call.owner)
                && call.name.equals("collect") && call.desc.startsWith(SUPPLIER_FIRST)
                && Type.getArgumentTypes(call.desc).length == 3;
    }

    private static List<ReceiverOrigin> consumedOperands(AbstractInsnNode instruction, Frame<ReceiverOrigin> frame) {
        if (instruction instanceof MethodInsnNode call) {
            int operands = Type.getArgumentTypes(call.desc).length
                    + (call.getOpcode() == Opcodes.INVOKESTATIC ? 0 : 1);
            return stackTop(frame, operands);
        }
        if (instruction instanceof InvokeDynamicInsnNode dynamic) {
            return stackTop(frame, Type.getArgumentTypes(dynamic.desc).length);
        }
        if (releasesTop(instruction.getOpcode())) {
            return List.of(frame.getStack(frame.getStackSize() - 1));
        }
        return List.of();
    }

    private static boolean releasesTop(int opcode) {
        return opcode == Opcodes.PUTFIELD || opcode == Opcodes.PUTSTATIC || opcode == Opcodes.ARETURN
                || opcode == Opcodes.ATHROW || isArrayStore(opcode);
    }

    private static boolean runsLambdas(String internalOwner) {
        return internalOwner.equals(COLLECTORS) || isA(internalOwner, LAMBDA_RUNNERS);
    }

    private static boolean isA(String internalOwner, List<Class<?>> types) {
        return classNamed(internalOwner)
                .filter(type -> types.stream().anyMatch(supertype -> supertype.isAssignableFrom(type)))
                .isPresent();
    }

    private static Optional<Class<?>> classNamed(String internalOwner) {
        return CLASSES.computeIfAbsent(internalOwner, owner -> {
            try {
                return Optional.of(Class.forName(owner.replace('/', '.'), false,
                        ReceiverOrigins.class.getClassLoader()));
            } catch (ClassNotFoundException | LinkageError e) {
                return Optional.empty();
            }
        });
    }

    private static Set<AbstractInsnNode> allocations(Frame<ReceiverOrigin>[] frames) {
        Set<AbstractInsnNode> allocations = new HashSet<>();
        for (Frame<ReceiverOrigin> frame : frames) {
            if (frame != null) {
                slots(frame).forEach(value -> allocations.addAll(freshNews(value)));
            }
        }
        return allocations;
    }

    private static Stream<ReceiverOrigin> slots(Frame<ReceiverOrigin> frame) {
        return Stream.concat(IntStream.range(0, frame.getLocals()).mapToObj(frame::getLocal),
                IntStream.range(0, frame.getStackSize()).mapToObj(frame::getStack));
    }

    private static List<Set<AbstractInsnNode>> escapedBefore(AbstractInsnNode[] instructions,
            Frame<ReceiverOrigin>[] frames, List<Set<Integer>> successors, List<Set<AbstractInsnNode>> letGo,
            Set<AbstractInsnNode> allocations, Set<AbstractInsnNode> escapedOnEntry,
            Map<AbstractInsnNode, Set<AbstractInsnNode>> holds) {
        List<Set<AbstractInsnNode>> before = new ArrayList<>(Collections.nCopies(instructions.length, null));
        Deque<Integer> pending = new ArrayDeque<>();
        before.set(0, closed(new HashSet<>(escapedOnEntry), holds));
        pending.push(0);
        while (!pending.isEmpty()) {
            int index = pending.pop();
            Set<AbstractInsnNode> after = new HashSet<>(before.get(index));
            AbstractInsnNode instruction = instructions[index];
            if (allocations.contains(instruction) && frames[index] != null && slots(frames[index])
                    .noneMatch(value -> freshNews(value).contains(instruction))) {
                after.remove(instruction);
            }
            after.addAll(letGo.get(index));
            closed(after, holds);
            for (int successor : successors.get(index)) {
                Set<AbstractInsnNode> known = before.get(successor);
                if (known == null) {
                    before.set(successor, new HashSet<>(after));
                    pending.push(successor);
                } else if (known.addAll(after)) {
                    pending.push(successor);
                }
            }
        }
        return before.stream().map(escaped -> escaped == null ? Set.<AbstractInsnNode>of() : escaped).toList();
    }

    private static Set<AbstractInsnNode> closed(Set<AbstractInsnNode> escaped,
            Map<AbstractInsnNode, Set<AbstractInsnNode>> holds) {
        Deque<AbstractInsnNode> pending = new ArrayDeque<>(escaped);
        while (!pending.isEmpty()) {
            AbstractInsnNode next = pending.pop();
            Set<AbstractInsnNode> reached = new HashSet<>(holds.getOrDefault(next, Set.of()));
            Optional.ofNullable(CONTENTS.get(next)).ifPresent(reached::add);
            for (AbstractInsnNode held : reached) {
                if (escaped.add(held)) {
                    pending.push(held);
                }
            }
        }
        return escaped;
    }

    private static Set<AbstractInsnNode> letGoAt(AbstractInsnNode instruction, Frame<ReceiverOrigin> frame,
            LambdaUses lambdas, Map<AbstractInsnNode, Set<AbstractInsnNode>> letGoByBody,
            Map<AbstractInsnNode, Set<AbstractInsnNode>> holds, Map<String, Assumption> inProgress) {
        if (instruction.getOpcode() == Opcodes.AASTORE) {
            Set<AbstractInsnNode> array = partNews(frame.getStack(frame.getStackSize() - 3));
            ReceiverOrigin value = frame.getStack(frame.getStackSize() - 1);
            if (!array.isEmpty()) {
                return keep(contentsOf(array), freshNews(value), isMutableValue(value), holds);
            }
            return freshNews(value);
        }
        if (instruction.getOpcode() == Opcodes.PUTFIELD) {
            Set<AbstractInsnNode> holder = partNews(frame.getStack(frame.getStackSize() - 2));
            Set<AbstractInsnNode> value = freshNews(frame.getStack(frame.getStackSize() - 1));
            if (holder.isEmpty()) {
                return value;
            }
            return keep(contentsOf(holder), value, holdsParts(Type.getType(((FieldInsnNode) instruction).desc))
                    && isMutableValue(frame.getStack(frame.getStackSize() - 1)), holds);
        }
        if (instruction instanceof MethodInsnNode call) {
            List<ReceiverOrigin> operands = consumedOperands(call, frame);
            Optional<Summary> summary = resolve(call)
                    .flatMap(callee -> summarize(callee, operands, call, inProgress));
            if (summary.isEmpty() && call.getOpcode() != Opcodes.INVOKESTATIC
                    && operands.getFirst() instanceof ReceiverOrigin.SeededLambda) {
                summary = summarizeImplementation(operands.getFirst(), operands.subList(1, operands.size()), call,
                        inProgress);
            }
            if (summary.isPresent()) {
                summary.get().holds().forEach((holder, held) ->
                        holds.computeIfAbsent(holder, any -> new HashSet<>()).addAll(held));
                return summary.get().letGo();
            }
        }
        Set<AbstractInsnNode> kept = new HashSet<>();
        if (instruction instanceof MethodInsnNode call) {
            kept.addAll(stores(call, frame, holds, inProgress));
        }
        Set<AbstractInsnNode> news = escapingValues(instruction, frame, lambdas).stream()
                .flatMap(value -> freshNews(value).stream())
                .collect(Collectors.toSet());
        news.addAll(kept);
        lambdas.passedAt().getOrDefault(instruction, List.of())
                .forEach(site -> news.addAll(letGoByBody.getOrDefault(site, Set.of())));
        if (instruction instanceof MethodInsnNode call && runsLambdas(call.owner)) {
            ReceiverOrigin element = elementOf(call, frame).orElse(new ReceiverOrigin.Shared(1));
            for (ReceiverOrigin argument : stackTop(frame, Type.getArgumentTypes(call.desc).length)) {
                if (argument instanceof ReceiverOrigin.SeededLambda) {
                    news.addAll(summarizeImplementation(argument, List.of(element), call, inProgress)
                            .map(Summary::letGo)
                            .orElse(freshNews(argument)));
                }
            }
        }
        return news;
    }

    private static List<ReceiverOrigin> escapingValues(AbstractInsnNode instruction, Frame<ReceiverOrigin> frame,
            LambdaUses lambdas) {
        int top = frame.getStackSize() - 1;
        int opcode = instruction.getOpcode();
        if (opcode == Opcodes.PUTSTATIC || (isArrayStore(opcode) && opcode != Opcodes.AASTORE)) {
            return List.of(frame.getStack(top));
        }
        if (opcode == Opcodes.ARETURN && implementationOf(frame.getStack(top)).isPresent()) {
            return List.of(frame.getStack(top));
        }
        if (instruction instanceof MethodInsnNode call) {
            String key = call.owner + "." + call.name;
            if ((key.equals(NULL_CHECK) && call.desc.startsWith(NULL_CHECK_FIRST)) || BACKED_SETS.contains(key)
                    || key.equals(STREAM_SUPPORT) || storesIntoOwnContainer(call, frame)) {
                return List.of();
            }
            List<ReceiverOrigin> arguments = stackTop(frame, Type.getArgumentTypes(call.desc).length);
            String method = key.replace('/', '.');
            int target = call.getOpcode() == Opcodes.INVOKESTATIC
                    ? STATIC_MUTATOR_TARGETS.getOrDefault(method, -1)
                    : -1;
            if (target >= 0 && target < arguments.size() && !partNews(arguments.get(target)).isEmpty()) {
                return List.of();
            }
            boolean runner = runsLambdas(call.owner);
            return IntStream.range(0, arguments.size())
                    .filter(index -> index != target && !isBorrowed(call, index))
                    .mapToObj(arguments::get)
                    .filter(argument -> !runner || !(argument instanceof ReceiverOrigin.Lambda
                            || argument instanceof ReceiverOrigin.SeededLambda))
                    .toList();
        }
        if (instruction instanceof InvokeDynamicInsnNode dynamic && lambdas.merged().contains(dynamic)) {
            return stackTop(frame, Type.getArgumentTypes(dynamic.desc).length);
        }
        return List.of();
    }

    private static Set<AbstractInsnNode> keep(Set<AbstractInsnNode> contents, Set<AbstractInsnNode> stored,
            boolean mutable, Map<AbstractInsnNode, Set<AbstractInsnNode>> holds) {
        if (stored.isEmpty()) {
            return mutable ? contents : Set.of();
        }
        contents.forEach(node -> holds.computeIfAbsent(node, any -> new HashSet<>()).addAll(stored));
        stored.forEach(node -> holds.computeIfAbsent(node, any -> new HashSet<>()).addAll(contents));
        return Set.of();
    }

    private static boolean isMutableValue(ReceiverOrigin value) {
        return !(value instanceof ReceiverOrigin.Constant || value instanceof ReceiverOrigin.Nothing);
    }

    private static boolean holdsParts(Type type) {
        return (type.getSort() == Type.OBJECT || type.getSort() == Type.ARRAY)
                && (internalName(type).equals(OBJECT) || isA(internalName(type), PART_TYPES));
    }

    private static String internalName(Type type) {
        return type.getSort() == Type.OBJECT || type.getSort() == Type.ARRAY ? type.getInternalName() : "";
    }

    private static boolean storesIntoOwnContainer(MethodInsnNode call, Frame<ReceiverOrigin> frame) {
        return !storeHolder(call, frame).isEmpty();
    }

    private static Set<AbstractInsnNode> storeHolder(MethodInsnNode call, Frame<ReceiverOrigin> frame) {
        if (call.getOpcode() == Opcodes.INVOKESTATIC || call.owner.startsWith(PROJECT)) {
            return Set.of();
        }
        ReceiverOrigin receiver = consumedOperands(call, frame).getFirst();
        if (receiver instanceof ReceiverOrigin.Cursor cursor) {
            return isA(call.owner, ITERATOR_TYPES) && isStore(call) ? partNews(cursor.backing()) : Set.of();
        }
        return isA(call.owner, STORE_TYPES) ? partNews(receiver) : Set.of();
    }

    private static boolean isStore(MethodInsnNode call) {
        return !readersOf(call.owner).contains(call.name) && !CURSOR_MOVES.contains(call.name);
    }

    private static Set<String> readersOf(String internalOwner) {
        return READERS_BY_OWNER.computeIfAbsent(internalOwner, owner -> {
            Set<String> readers = new HashSet<>(Effects.OBJECT_READERS);
            Effects.READERS.forEach((type, names) -> classNamed(type.replace('.', '/'))
                    .filter(supertype -> isA(owner, List.of(supertype)))
                    .ifPresent(supertype -> readers.addAll(names)));
            return Set.copyOf(readers);
        });
    }

    private static Set<AbstractInsnNode> stores(MethodInsnNode call, Frame<ReceiverOrigin> frame,
            Map<AbstractInsnNode, Set<AbstractInsnNode>> holds, Map<String, Assumption> inProgress) {
        if (call.owner.startsWith(PROJECT)) {
            return Set.of();
        }
        Type[] types = Type.getArgumentTypes(call.desc);
        List<ReceiverOrigin> arguments = stackTop(frame, types.length);
        if (call.getOpcode() == Opcodes.INVOKESTATIC) {
            int target = STATIC_MUTATOR_TARGETS.getOrDefault((call.owner + "." + call.name).replace('/', '.'), -1);
            if (target < 0 || target >= arguments.size()) {
                return Set.of();
            }
            return storeInto(arguments.get(target), call, types, arguments, target, true, holds, inProgress);
        }
        ReceiverOrigin receiver = consumedOperands(call, frame).getFirst();
        boolean cursor = receiver instanceof ReceiverOrigin.Cursor;
        ReceiverOrigin holder = receiver instanceof ReceiverOrigin.Cursor iterator ? iterator.backing() : receiver;
        boolean storeType = cursor ? isA(call.owner, ITERATOR_TYPES) : isA(call.owner, STORE_TYPES);
        if (!storeType || !isStore(call)) {
            return Set.of();
        }
        return storeInto(holder, call, types, arguments, -1, COPYING_STORES.contains(call.name), holds, inProgress);
    }

    private static Set<AbstractInsnNode> storeInto(ReceiverOrigin holder, MethodInsnNode call, Type[] types,
            List<ReceiverOrigin> arguments, int skipped, boolean copying,
            Map<AbstractInsnNode, Set<AbstractInsnNode>> holds, Map<String, Assumption> inProgress) {
        if (holder instanceof ReceiverOrigin.Lost lost) {
            return lost.news();
        }
        if (partNews(holder).isEmpty()) {
            return Set.of();
        }
        Set<AbstractInsnNode> contents = contentsOf(partNews(holder));
        Set<AbstractInsnNode> letGo = new HashSet<>();
        for (int index = 0; index < types.length; index++) {
            ReceiverOrigin argument = arguments.get(index);
            int sort = types[index].getSort();
            if (index == skipped || (sort != Type.OBJECT && sort != Type.ARRAY) || !isMutableValue(argument)) {
                continue;
            }
            if (implementationOf(argument).isPresent()
                    || (argument instanceof ReceiverOrigin.Shared && isFunctional(types[index]))) {
                letGo.addAll(storeResult(contents, argument, call, holds, inProgress));
                continue;
            }
            if (partNews(argument).isEmpty()) {
                letGo.addAll(contents);
                letGo.addAll(freshNews(argument));
                continue;
            }
            boolean copies = copying && (sort == Type.ARRAY || isA(internalName(types[index]), PART_TYPES));
            letGo.addAll(keep(contents, copies ? contentsOf(partNews(argument)) : partNews(argument), true, holds));
        }
        return letGo;
    }

    private static Set<AbstractInsnNode> storeResult(Set<AbstractInsnNode> contents, ReceiverOrigin function,
            MethodInsnNode call, Map<AbstractInsnNode, Set<AbstractInsnNode>> holds,
            Map<String, Assumption> inProgress) {
        Optional<Implementation> found = implementationOf(function);
        if (found.isEmpty()) {
            return contents;
        }
        Type returned = Type.getReturnType(found.get().callee().method().desc);
        if (returned.getSort() != Type.OBJECT && returned.getSort() != Type.ARRAY) {
            return Set.of();
        }
        MethodNode method = found.get().callee().method();
        int parameters = Type.getArgumentTypes(method.desc).length + ((method.access & Opcodes.ACC_STATIC) == 0 ? 1 : 0)
                - found.get().captured().size();
        List<ReceiverOrigin> inputs = Collections.nCopies(Math.max(parameters, 0), new ReceiverOrigin.Shared(1));
        Optional<ReceiverOrigin> result = invocation(found.get(), inputs)
                .flatMap(operands -> summarize(found.get().callee(), operands, call, inProgress))
                .map(Summary::returned);
        if (result.isEmpty()) {
            return contents;
        }
        ReceiverOrigin value = result.get();
        if (!isMutableValue(value)) {
            return Set.of();
        }
        boolean owned = value instanceof ReceiverOrigin.Fresh
                || (value instanceof ReceiverOrigin.Part part && contents.containsAll(part.news()));
        if (!owned) {
            return contents;
        }
        return keep(contents, partNews(value), true, holds);
    }

    private static boolean isFunctional(Type type) {
        return type.getSort() == Type.OBJECT && type.getInternalName().startsWith("java/util/function/");
    }

    private static List<ReceiverOrigin> stackTop(Frame<ReceiverOrigin> frame, int count) {
        int size = frame.getStackSize();
        return IntStream.range(size - count, size).mapToObj(frame::getStack).toList();
    }

    private static List<Receiver> argumentOrigins(List<ReceiverOrigin> values, Set<AbstractInsnNode> escaped) {
        return values.stream()
                .map(value -> value instanceof ReceiverOrigin.Cursor ? Receiver.CURSOR : receiver(value, escaped))
                .toList();
    }

    private static Set<AbstractInsnNode> freshNews(ReceiverOrigin value) {
        return switch (value) {
            case ReceiverOrigin.Fresh fresh -> fresh.news();
            case ReceiverOrigin.Part part -> part.news();
            case ReceiverOrigin.Entries entries -> entries.news();
            case ReceiverOrigin.Lost lost -> lost.news();
            case ReceiverOrigin.Cursor cursor -> freshNews(cursor.backing());
            case ReceiverOrigin.StreamOf stream -> freshNews(stream.element());
            case ReceiverOrigin.Lambda lambda -> capturedNews(lambda.captured());
            case ReceiverOrigin.MethodReference reference -> capturedNews(reference.captured());
            case ReceiverOrigin.SeededLambda seeded -> capturedNews(seeded.captured());
            default -> Set.of();
        };
    }

    private static Set<AbstractInsnNode> capturedNews(List<ReceiverOrigin> captured) {
        return captured.stream().flatMap(value -> freshNews(value).stream()).collect(Collectors.toSet());
    }

    private static Receiver target(ReceiverOrigin value, String method, Set<AbstractInsnNode> escaped) {
        if (value instanceof ReceiverOrigin.Cursor cursor) {
            return CURSOR_MOVES.contains(method) ? Receiver.FRESH : receiver(cursor.backing(), escaped);
        }
        return receiver(value, escaped);
    }

    private static Receiver receiver(ReceiverOrigin value, Set<AbstractInsnNode> escaped) {
        Set<AbstractInsnNode> news = partNews(value);
        return !news.isEmpty() && news.stream().noneMatch(escaped::contains) ? Receiver.FRESH : Receiver.SHARED;
    }

    private static boolean isBorrowed(MethodInsnNode call, int index) {
        String signature = "." + call.name + Stream.of(Type.getArgumentTypes(call.desc))
                .map(Type::getClassName)
                .collect(Collectors.joining(", ", "(", ")")) + "#" + index;
        return BORROWED_ARGUMENTS.stream()
                .filter(entry -> entry.endsWith(signature))
                .map(entry -> entry.substring(0, entry.length() - signature.length()))
                .flatMap(owner -> classNamed(owner.replace('.', '/')).stream())
                .anyMatch(owner -> isA(call.owner, List.of(owner)));
    }

    private static String parameters(String descriptor) {
        return descriptor.substring(0, descriptor.indexOf(')') + 1);
    }

    private static boolean isArrayStore(int opcode) {
        return opcode >= Opcodes.IASTORE && opcode <= Opcodes.SASTORE;
    }

    private static String descriptor(JavaCodeUnit unit) {
        return unit.getRawParameterTypes().stream()
                .map(ReceiverOrigins::descriptor)
                .collect(Collectors.joining("", "(", ")")) + descriptor(unit.getRawReturnType());
    }

    private static String descriptor(JavaClass type) {
        if (type.isArray()) {
            return type.getName().replace('.', '/');
        }
        return PRIMITIVE_DESCRIPTORS.getOrDefault(type.getName(), "L" + type.getName().replace('.', '/') + ";");
    }

    private static final class EdgeRecordingAnalyzer extends Analyzer<ReceiverOrigin> {

        private final List<Set<Integer>> successors;

        private EdgeRecordingAnalyzer(OriginInterpreter interpreter, int size) {
            super(interpreter);
            this.successors = IntStream.range(0, size).<Set<Integer>>mapToObj(index -> new HashSet<>()).toList();
        }

        @Override
        protected void newControlFlowEdge(int instruction, int successor) {
            successors.get(instruction).add(successor);
        }

        @Override
        protected boolean newControlFlowExceptionEdge(int instruction, int successor) {
            successors.get(instruction).add(successor);
            return true;
        }
    }

    private static final class OriginInterpreter extends Interpreter<ReceiverOrigin> {

        private final BasicInterpreter basic = new BasicInterpreter();

        private final String owner;

        private final Map<Integer, ReceiverOrigin> captured;

        private final Map<String, Assumption> inProgress;

        private final Set<InvokeDynamicInsnNode> mergedReferences = new HashSet<>();

        private OriginInterpreter(String owner, Map<Integer, ReceiverOrigin> captured, Map<String, Assumption> inProgress) {
            super(Opcodes.ASM9);
            this.owner = owner;
            this.captured = captured;
            this.inProgress = inProgress;
        }

        @Override
        public ReceiverOrigin newValue(Type type) {
            if (type == null) {
                return new ReceiverOrigin.Shared(1);
            }
            if (type.getSort() == Type.OBJECT && IMMUTABLE_TYPES.contains(type.getInternalName())) {
                return new ReceiverOrigin.Constant();
            }
            return type.getSort() == Type.VOID ? null : new ReceiverOrigin.Shared(type.getSize());
        }

        @Override
        public ReceiverOrigin newParameterValue(boolean isInstanceMethod, int local, Type type) {
            return captured.getOrDefault(local, newValue(type));
        }

        @Override
        public ReceiverOrigin newOperation(AbstractInsnNode instruction) throws AnalyzerException {
            if (instruction.getOpcode() == Opcodes.NEW) {
                return new ReceiverOrigin.Fresh(Set.of(instruction));
            }
            if (instruction.getOpcode() == Opcodes.ACONST_NULL) {
                return new ReceiverOrigin.Nothing();
            }
            if (instruction instanceof LdcInsnNode constant
                    && (constant.cst instanceof String || constant.cst instanceof Type)) {
                return new ReceiverOrigin.Constant();
            }
            return shared(basic.newOperation(instruction));
        }

        @Override
        public ReceiverOrigin copyOperation(AbstractInsnNode instruction, ReceiverOrigin value) {
            return value;
        }

        @Override
        public ReceiverOrigin unaryOperation(AbstractInsnNode instruction, ReceiverOrigin value)
                throws AnalyzerException {
            return switch (instruction.getOpcode()) {
                case Opcodes.CHECKCAST -> IMMUTABLE_TYPES.contains(((TypeInsnNode) instruction).desc)
                        ? new ReceiverOrigin.Constant()
                        : value instanceof ReceiverOrigin.Part && !isA(((TypeInsnNode) instruction).desc, PART_TYPES)
                                ? new ReceiverOrigin.Shared(1)
                                : value;
                case Opcodes.NEWARRAY, Opcodes.ANEWARRAY -> new ReceiverOrigin.Fresh(Set.of(instruction));
                case Opcodes.GETFIELD -> fieldOf((FieldInsnNode) instruction, value);
                default -> shared(basic.unaryOperation(instruction, BasicValue.REFERENCE_VALUE));
            };
        }

        private ReceiverOrigin fieldOf(FieldInsnNode field, ReceiverOrigin holder) {
            Type type = Type.getType(field.desc);
            boolean holdsParts = type.getSort() == Type.OBJECT
                    && (type.getInternalName().equals(OBJECT) || isA(type.getInternalName(), PART_TYPES));
            if (holdsParts && holder instanceof ReceiverOrigin.Lost lost) {
                return new ReceiverOrigin.Lost(contentsOf(lost.news()));
            }
            return holdsParts && !partNews(holder).isEmpty()
                    ? new ReceiverOrigin.Part(contentsOf(partNews(holder)))
                    : newValue(type);
        }

        @Override
        public ReceiverOrigin binaryOperation(AbstractInsnNode instruction, ReceiverOrigin value1,
                ReceiverOrigin value2) throws AnalyzerException {
            return shared(basic.binaryOperation(instruction, BasicValue.REFERENCE_VALUE, BasicValue.REFERENCE_VALUE));
        }

        @Override
        public ReceiverOrigin ternaryOperation(AbstractInsnNode instruction, ReceiverOrigin value1,
                ReceiverOrigin value2, ReceiverOrigin value3) {
            return null;
        }

        @Override
        public ReceiverOrigin naryOperation(AbstractInsnNode instruction, List<? extends ReceiverOrigin> values) {
            if (instruction.getOpcode() == Opcodes.MULTIANEWARRAY) {
                return new ReceiverOrigin.Fresh(Set.of(instruction));
            }
            if (instruction instanceof InvokeDynamicInsnNode dynamic) {
                return implementation(dynamic).map(target -> lambdaValue(dynamic, target, List.copyOf(values)))
                        .orElseGet(() -> newValue(Type.getReturnType(dynamic.desc)));
            }
            MethodInsnNode call = (MethodInsnNode) instruction;
            String key = call.owner + "." + call.name;
            List<ReceiverOrigin> operands = List.copyOf(values);
            if (key.equals(NULL_CHECK) && call.desc.startsWith(NULL_CHECK_FIRST)) {
                return values.getFirst();
            }
            if (BACKED_SETS.contains(key)) {
                return partNews(values.getFirst()).isEmpty() ? new ReceiverOrigin.Shared(1) : values.getFirst();
            }
            if (FRESH_FACTORIES.contains(key)) {
                return new ReceiverOrigin.Fresh(Set.of(instruction));
            }
            if (call.getOpcode() != Opcodes.INVOKESTATIC && FRESH_ITERATORS.containsKey(call.name)
                    && isA(call.owner, FRESH_ITERATORS.get(call.name))) {
                return new ReceiverOrigin.Cursor(values.getFirst());
            }
            Type returnType = Type.getReturnType(call.desc);
            if (returnType.getSort() == Type.OBJECT && IMMUTABLE_TYPES.contains(returnType.getInternalName())) {
                return new ReceiverOrigin.Constant();
            }
            Optional<Summary> summary = resolve(call)
                    .flatMap(callee -> summarize(callee, operands, instruction, inProgress));
            if (summary.isEmpty() && call.getOpcode() != Opcodes.INVOKESTATIC
                    && values.getFirst() instanceof ReceiverOrigin.SeededLambda) {
                summary = summarizeImplementation(values.getFirst(), operands.subList(1, operands.size()), instruction,
                        inProgress);
            }
            if (summary.isPresent() && (returnType.getSort() == Type.OBJECT || returnType.getSort() == Type.ARRAY)) {
                return summary.get().returned();
            }
            if (summary.isPresent()) {
                return newValue(returnType);
            }
            Optional<ReceiverOrigin> choice = choiceOf(call, operands);
            if (choice.isPresent()) {
                return choice.get();
            }
            Optional<ReceiverOrigin> stream = streamOf(call, operands);
            if (stream.isPresent()) {
                return stream.get();
            }
            if (call.getOpcode() != Opcodes.INVOKESTATIC) {
                Optional<ReceiverOrigin> part = partOf(call, values.getFirst());
                if (part.isPresent()) {
                    return part.get();
                }
            }
            if (key.equals(TO_COLLECTION) && values.getFirst() instanceof ReceiverOrigin.ConstructorReference) {
                return new ReceiverOrigin.FreshCollector();
            }
            if (key.equals(COLLECT) && call.desc.equals(COLLECT_DESCRIPTOR)
                    && values.getLast() instanceof ReceiverOrigin.FreshCollector) {
                return new ReceiverOrigin.Fresh(Set.of(instruction));
            }
            return newValue(Type.getReturnType(call.desc));
        }

        private Optional<ReceiverOrigin> streamOf(MethodInsnNode call, List<ReceiverOrigin> operands) {
            String key = call.owner + "." + call.name;
            if (key.equals(STREAM_SUPPORT) && operands.getFirst() instanceof ReceiverOrigin.Cursor cursor
                    && cursor.backing() instanceof ReceiverOrigin.Lost lost) {
                return Optional.of(new ReceiverOrigin.StreamOf(new ReceiverOrigin.Lost(contentsOf(lost.news()))));
            }
            if (key.equals(STREAM_SUPPORT) && operands.getFirst() instanceof ReceiverOrigin.Cursor cursor
                    && !partNews(cursor.backing()).isEmpty()) {
                return Optional.of(new ReceiverOrigin.StreamOf(new ReceiverOrigin.Part(elementNews(cursor.backing()))));
            }
            if (key.equals(STREAM_EMPTY)) {
                return Optional.of(new ReceiverOrigin.StreamOf(new ReceiverOrigin.Nothing()));
            }
            if (key.equals(STREAM_OF) && call.desc.equals(STREAM_OF_ONE)) {
                return Optional.of(new ReceiverOrigin.StreamOf(partNews(operands.getFirst()).isEmpty()
                        ? new ReceiverOrigin.Shared(1)
                        : new ReceiverOrigin.Part(partNews(operands.getFirst()))));
            }
            if (call.getOpcode() == Opcodes.INVOKESTATIC) {
                return Optional.empty();
            }
            ReceiverOrigin receiver = operands.getFirst();
            if (STREAM_SOURCES.contains(call.name) && isA(call.owner, COLLECTION_TYPES)
                    && receiver instanceof ReceiverOrigin.Lost lost) {
                return Optional.of(new ReceiverOrigin.StreamOf(new ReceiverOrigin.Lost(contentsOf(lost.news()))));
            }
            if (STREAM_SOURCES.contains(call.name) && isA(call.owner, COLLECTION_TYPES)
                    && !partNews(receiver).isEmpty()) {
                return Optional.of(new ReceiverOrigin.StreamOf(new ReceiverOrigin.Part(elementNews(receiver))));
            }
            if (!(receiver instanceof ReceiverOrigin.StreamOf stream) || !isA(call.owner, STREAM_TYPES)) {
                return Optional.empty();
            }
            if (STREAM_KEEPS.contains(call.name)) {
                return Optional.of(stream);
            }
            if (call.name.equals("map") || call.name.equals("flatMap")) {
                ReceiverOrigin mapped = summarizeImplementation(operands.get(1), List.of(stream.element()), call,
                        inProgress)
                        .map(Summary::returned)
                        .orElse(new ReceiverOrigin.Shared(1));
                if (call.name.equals("map")) {
                    return Optional.of(new ReceiverOrigin.StreamOf(mapped));
                }
                return Optional.of(mapped instanceof ReceiverOrigin.StreamOf
                        ? mapped
                        : new ReceiverOrigin.StreamOf(new ReceiverOrigin.Shared(1)));
            }
            return Optional.empty();
        }

        private Optional<ReceiverOrigin> choiceOf(MethodInsnNode call, List<ReceiverOrigin> operands) {
            Type returned = Type.getReturnType(call.desc);
            if (returned.getSort() != Type.OBJECT && returned.getSort() != Type.ARRAY) {
                return Optional.empty();
            }
            String key = call.owner + "." + call.name;
            if (call.getOpcode() == Opcodes.INVOKESTATIC) {
                return STATIC_CHOICES.contains(key)
                        ? Optional.of(merge(operands.getFirst(), operands.size() > 1 && key.endsWith("NonNullElse")
                                ? operands.get(1)
                                : new ReceiverOrigin.Shared(1)))
                        : Optional.empty();
            }
            ReceiverOrigin receiver = operands.getFirst();
            if (OPTIONAL_CHOICES.contains(call.name) && call.owner.equals("java/util/Optional")) {
                return Optional.of(merge(new ReceiverOrigin.Shared(1), operands.getLast()));
            }
            if (!isA(call.owner, PART_TYPES)) {
                return Optional.empty();
            }
            ReceiverOrigin element = receiver instanceof ReceiverOrigin.Lost lost
                    ? new ReceiverOrigin.Lost(contentsOf(lost.news()))
                    : partNews(receiver).isEmpty()
                            ? new ReceiverOrigin.Shared(1)
                            : new ReceiverOrigin.Part(elementNews(receiver));
            if (DEFAULTING.contains(call.name)) {
                return Optional.of(merge(element, operands.getLast()));
            }
            return ELEMENT_RESULTS.contains(call.name) ? Optional.of(element) : Optional.empty();
        }

        private static Optional<ReceiverOrigin> partOf(MethodInsnNode call, ReceiverOrigin receiver) {
            Type returned = Type.getReturnType(call.desc);
            if (returned.getSort() != Type.OBJECT) {
                return Optional.empty();
            }
            if (receiver instanceof ReceiverOrigin.Lost lost) {
                boolean element = (READ_OUTS.contains(call.name) && isA(call.owner, PART_TYPES))
                        || ELEMENT_MOVES.contains(call.name);
                return Optional.of(new ReceiverOrigin.Lost(element ? contentsOf(lost.news()) : lost.news()));
            }
            if (receiver instanceof ReceiverOrigin.Cursor cursor && cursor.backing() instanceof ReceiverOrigin.Lost lost) {
                return ELEMENT_MOVES.contains(call.name)
                        ? Optional.of(new ReceiverOrigin.Lost(contentsOf(lost.news())))
                        : Optional.empty();
            }
            if (receiver instanceof ReceiverOrigin.Cursor cursor) {
                Set<AbstractInsnNode> backing = partNews(cursor.backing());
                boolean holdsParts = returned.getInternalName().equals(OBJECT)
                        || isA(returned.getInternalName(), PART_TYPES);
                return ELEMENT_MOVES.contains(call.name) && holdsParts && !backing.isEmpty()
                        ? Optional.of(new ReceiverOrigin.Part(elementNews(cursor.backing())))
                        : Optional.empty();
            }
            Set<AbstractInsnNode> news = partNews(receiver);
            if (news.isEmpty()) {
                return Optional.empty();
            }
            boolean container = isA(call.owner, PART_TYPES);
            if (container && ENTRY_VIEWS.contains(call.name)) {
                return Optional.of(new ReceiverOrigin.Entries(news));
            }
            if (container && ENTRY_READ_OUTS.contains(call.name)) {
                return Optional.of(new ReceiverOrigin.Part(news));
            }
            if (container && VIEWS.contains(call.name)) {
                return Optional.of(receiver);
            }
            boolean readOut = READ_OUTS.contains(call.name) && container;
            if (!readOut && returned.getInternalName().equals(call.owner)) {
                return Optional.of(receiver);
            }
            boolean holdsParts = returned.getInternalName().equals(OBJECT) || isA(returned.getInternalName(), PART_TYPES);
            return readOut && holdsParts ? Optional.of(new ReceiverOrigin.Part(elementNews(receiver))) : Optional.empty();
        }

        private ReceiverOrigin lambdaValue(InvokeDynamicInsnNode dynamic, Handle target, List<ReceiverOrigin> values) {
            if (target.getTag() == Opcodes.H_NEWINVOKESPECIAL) {
                return new ReceiverOrigin.ConstructorReference();
            }
            if (target.getOwner().equals(owner) && target.getName().startsWith(LAMBDA_PREFIX)) {
                return new ReceiverOrigin.Lambda(dynamic, values);
            }
            return new ReceiverOrigin.MethodReference(dynamic, values);
        }

        @Override
        public void returnOperation(AbstractInsnNode instruction, ReceiverOrigin value, ReceiverOrigin expected) {
        }

        @Override
        public ReceiverOrigin merge(ReceiverOrigin value1, ReceiverOrigin value2) {
            if (value1.equals(value2) || value2 instanceof ReceiverOrigin.Nothing) {
                return value1;
            }
            if (value1 instanceof ReceiverOrigin.Nothing) {
                return value2;
            }
            if (value1 instanceof ReceiverOrigin.Fresh first && value2 instanceof ReceiverOrigin.Fresh second) {
                Set<AbstractInsnNode> news = new HashSet<>(first.news());
                news.addAll(second.news());
                return new ReceiverOrigin.Fresh(Set.copyOf(news));
            }
            if (value1 instanceof ReceiverOrigin.Entries first && value2 instanceof ReceiverOrigin.Entries second) {
                Set<AbstractInsnNode> news = new HashSet<>(first.news());
                news.addAll(second.news());
                return new ReceiverOrigin.Entries(Set.copyOf(news));
            }
            if (value1 instanceof ReceiverOrigin.Cursor first && value2 instanceof ReceiverOrigin.Cursor second) {
                return new ReceiverOrigin.Cursor(merge(first.backing(), second.backing()));
            }
            boolean entries = value1 instanceof ReceiverOrigin.Entries || value2 instanceof ReceiverOrigin.Entries;
            if (!entries && !partNews(value1).isEmpty() && !partNews(value2).isEmpty()) {
                Set<AbstractInsnNode> news = new HashSet<>(partNews(value1));
                news.addAll(partNews(value2));
                return new ReceiverOrigin.Part(Set.copyOf(news));
            }
            if (value1 instanceof ReceiverOrigin.StreamOf first && value2 instanceof ReceiverOrigin.StreamOf second) {
                return new ReceiverOrigin.StreamOf(merge(first.element(), second.element()));
            }
            for (ReceiverOrigin value : List.of(value1, value2)) {
                if (value instanceof ReceiverOrigin.Lambda lambda) {
                    mergedReferences.add(lambda.site());
                }
                if (value instanceof ReceiverOrigin.MethodReference reference) {
                    mergedReferences.add(reference.site());
                }
            }
            Set<AbstractInsnNode> lost = new HashSet<>(freshNews(value1));
            lost.addAll(freshNews(value2));
            if (!lost.isEmpty()) {
                return new ReceiverOrigin.Lost(Set.copyOf(lost));
            }
            return new ReceiverOrigin.Shared(value1.getSize() == value2.getSize() ? value1.getSize() : 1);
        }

        private static ReceiverOrigin shared(BasicValue value) {
            return value == null ? null : new ReceiverOrigin.Shared(value.getSize());
        }
    }
}
