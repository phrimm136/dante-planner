package org.danteplanner.backend.architecture;

import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Reader;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.Buffer;
import java.nio.channels.Channel;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Arrays;
import java.util.Collection;
import java.util.Enumeration;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.Spliterator;
import java.util.stream.BaseStream;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

import com.tngtech.archunit.core.domain.AccessTarget;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaMember;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.MethodInsnNode;
import tools.jackson.databind.JsonNode;

import org.danteplanner.backend.shared.failure.Option;

final class LibraryTypes {

    static final String CONSTRUCTOR = "<init>";

    private static final Set<String> UNIVERSAL_DECLARERS = Set.of("java.lang.Object", "java.lang.Enum", "java.lang.Record");

    private static final Set<String> ENUM_COMPANIONS = Set.of("values", "valueOf");

    private static final List<String> PURE_PREFIXES = List.of(
            "java.lang.String", "java.lang.StringBuilder", "java.lang.Character", "java.lang.Integer",
            "java.lang.Long", "java.lang.Boolean", "java.lang.Math", "java.lang.Object",
            "java.lang.Enum", "java.lang.Record", "java.lang.Number", "java.lang.Double",
            "java.lang.CharSequence", "java.lang.Iterable", "java.lang.Comparable", "java.lang.Class",
            "java.lang.Throwable", "java.lang.Exception", "java.lang.RuntimeException",
            "java.lang.IllegalArgumentException", "java.lang.IllegalStateException",
            "java.lang.NullPointerException", "java.lang.UnsupportedOperationException",
            "java.lang.MatchException", "java.lang.runtime.", "java.lang.invoke.",
            "java.time.", "java.math.", "java.nio.charset.", "java.sql.SQLException",
            "java.io.IOException", "java.net.URI", "[");

    private static final Map<String, Set<String>> PURE_METHODS = Map.ofEntries(
            Map.entry("org.springframework.security.core.Authentication", Set.of(
                    "getPrincipal", "getName", "getAuthorities", "getDetails", "getCredentials", "isAuthenticated")),
            Map.entry("org.jsoup.Jsoup", Set.of("clean")),
            Map.entry("io.lettuce.core.RedisURI", Set.of("builder")),
            Map.entry("org.springframework.data.redis.connection.RedisStandaloneConfiguration", Set.of(CONSTRUCTOR)),
            Map.entry("org.springframework.boot.jdbc.autoconfigure.DataSourceProperties", Set.of(
                    "getUrl", "getUsername", "getPassword")),
            Map.entry("jakarta.servlet.http.Cookie", Set.of(CONSTRUCTOR)),
            Map.entry("java.io.StringWriter", Set.of(CONSTRUCTOR + "()")),
            Map.entry("org.springframework.security.web.util.matcher.IpAddressMatcher", Set.of(
                    CONSTRUCTOR + "(java.lang.String)", "matches(java.lang.String)")),
            Map.entry("javax.crypto.spec.GCMParameterSpec", Set.of(CONSTRUCTOR)),
            Map.entry("javax.crypto.spec.SecretKeySpec", Set.of(CONSTRUCTOR)),
            Map.entry("javax.crypto.AEADBadTagException", Set.of(CONSTRUCTOR)));

    private static final Set<String> EFFECTFUL_JDK = Set.of(
            "java.lang.Object.wait", "java.lang.Object.notify", "java.lang.Object.notifyAll",
            "java.lang.ThreadLocal.set", "java.lang.ThreadLocal.remove", "java.lang.ThreadLocal.get",
            "java.lang.Thread.sleep", "java.lang.System.nanoTime", "java.lang.System.currentTimeMillis",
            "java.util.Locale.getDefault", "java.util.Locale.setDefault",
            "java.util.UUID.randomUUID");

    private static final Set<Overload> EFFECTFUL_OVERLOADS = Set.of(
            new Overload("java.util.Date", CONSTRUCTOR, List.of()));

    private static final Set<String> EFFECTFUL_TYPES = Set.of("java.util.Random");

    private static final List<String> EFFECTFUL_PREFIXES = List.of("java.util.concurrent", "java.util.Timer");

    private static final String EFFECTFUL_NAME = "now";

    private static final String CLOCK = "java.time.Clock";

    private static final Set<String> CLOCK_FACTORIES = Arrays.stream(Clock.class.getMethods())
            .filter(method -> Modifier.isStatic(method.getModifiers()))
            .map(Method::getName)
            .collect(Collectors.toUnmodifiableSet());

    private static final String LOGGING_PACKAGE = "org.slf4j.";

    private static final String UTIL_PACKAGE = "java.util.";

    private static final List<String> FUNCTIONAL_PACKAGES = List.of("java.util.stream.", "java.util.function.");

    private static final Set<String> VALUE_TYPES = Set.of(
            "java.util.Optional", "java.util.OptionalInt", "java.util.OptionalLong", "java.util.OptionalDouble",
            "java.util.UUID", "java.util.Locale", "java.util.Currency", "java.util.HexFormat", "java.util.Objects",
            "java.util.Base64", "java.util.Base64$Encoder", "java.util.Base64$Decoder", "java.util.Comparator",
            "java.util.regex.Pattern",
            "tools.jackson.core.type.TypeReference",
            "tools.jackson.databind.node.JsonNodeType", "tools.jackson.core.JsonParser$NumberType",
            "tools.jackson.core.JacksonException", "tools.jackson.databind.BeanProperty",
            "tools.jackson.databind.deser.std.StdDeserializer", "tools.jackson.databind.deser.jdk.StringDeserializer",
            "com.networknt.schema.SchemaLocation",
            "com.networknt.schema.JsonSchema", "com.networknt.schema.ValidationMessage",
            "com.networknt.schema.JsonNodePath", "io.jsonwebtoken.Jws", "io.jsonwebtoken.JwtParser",
            "org.springframework.data.domain.PageRequest", "org.springframework.data.redis.connection.RedisPassword",
            "org.hibernate.exception.ConstraintViolationException", "org.springframework.web.method.HandlerMethod");

    private static final Set<String> STATEFUL_SUPERTYPES = Set.of(
            "java.util.Collection", "java.util.Map", "java.util.Map$Entry", "tools.jackson.databind.JsonNode",
            "tools.jackson.databind.ObjectMapper", "tools.jackson.databind.ObjectReader");

    private static final Set<String> STATEFUL_CLASSES = Set.of(
            "java.lang.StringBuilder", "java.util.StringJoiner", "java.util.BitSet", "java.util.Date",
            "java.util.regex.Matcher", "java.io.StringWriter", "org.springframework.http.ProblemDetail",
            "org.springframework.beans.TypeMismatchException", "org.springframework.web.ErrorResponseException",
            "tools.jackson.databind.InjectableValues$Std", "tools.jackson.databind.json.JsonMapper$Builder",
            "io.jsonwebtoken.JwtBuilder", "io.jsonwebtoken.JwtParserBuilder",
            "com.networknt.schema.SchemaValidatorsConfig$Builder", "io.lettuce.core.RedisURI$Builder",
            "io.lettuce.core.RedisURI", "org.jsoup.safety.Safelist", "com.networknt.schema.SchemaValidatorsConfig",
            "java.security.MessageDigest", "javax.crypto.Cipher", "javax.crypto.Mac",
            "javax.crypto.KeyGenerator");

    private static final List<Class<?>> CURSOR_TYPES = List.of(Iterator.class, Spliterator.class, Enumeration.class);

    private static final Set<String> CURSOR_CLASSES = Set.of(
            "java.util.Iterator", "java.util.ListIterator", "java.util.PrimitiveIterator",
            "java.util.PrimitiveIterator$OfInt", "java.util.PrimitiveIterator$OfLong",
            "java.util.PrimitiveIterator$OfDouble", "java.util.Spliterator", "java.util.Spliterator$OfInt",
            "java.util.Spliterator$OfLong", "java.util.Spliterator$OfDouble", "java.util.Spliterator$OfPrimitive",
            "java.util.Enumeration");

    private static final Set<String> OBJECT_READERS = Set.of("equals", "hashCode", "toString", "getClass");

    private static final Map<String, Set<String>> READERS = Map.ofEntries(
            Map.entry("java.util.Collection", Set.of(
                    "contains", "containsAll", "forEach", "isEmpty", "iterator", "parallelStream", "size",
                    "spliterator", "stream", "toArray")),
            Map.entry("java.util.SequencedCollection", Set.of("getFirst", "getLast", "reversed")),
            Map.entry("java.util.List", Set.of(
                    "get", "indexOf", "lastIndexOf", "listIterator", "subList")),
            Map.entry("java.util.SortedSet", Set.of(
                    "first", "last", "headSet", "tailSet", "subSet", "comparator")),
            Map.entry("java.util.NavigableSet", Set.of(
                    "ceiling", "floor", "higher", "lower", "descendingIterator", "descendingSet")),
            Map.entry("java.util.Queue", Set.of("peek", "element")),
            Map.entry("java.util.Deque", Set.of("peekFirst", "peekLast", "descendingIterator")),
            Map.entry("java.util.Vector", Set.of(
                    "elementAt", "elements", "firstElement", "lastElement", "capacity", "copyInto")),
            Map.entry("java.util.Stack", Set.of("search", "empty")),
            Map.entry("java.util.Map", Set.of(
                    "containsKey", "containsValue", "entrySet", "forEach", "get", "getOrDefault", "isEmpty",
                    "keySet", "size", "values")),
            Map.entry("java.util.SequencedMap", Set.of(
                    "firstEntry", "lastEntry", "reversed", "sequencedKeySet", "sequencedValues",
                    "sequencedEntrySet")),
            Map.entry("java.util.SortedMap", Set.of("firstKey", "lastKey", "headMap", "tailMap", "subMap", "comparator")),
            Map.entry("java.util.NavigableMap", Set.of(
                    "ceilingEntry", "ceilingKey", "floorEntry", "floorKey", "higherEntry", "higherKey", "lowerEntry",
                    "lowerKey", "descendingMap", "descendingKeySet", "navigableKeySet")),
            Map.entry("java.util.Hashtable", Set.of("contains", "elements", "keys")),
            Map.entry("java.util.Properties", Set.of("getProperty", "propertyNames", "stringPropertyNames")),
            Map.entry("java.util.Map$Entry", Set.of("getKey", "getValue")),
            Map.entry("java.util.Iterator", Set.of("hasNext")),
            Map.entry("java.util.ListIterator", Set.of("hasPrevious", "nextIndex", "previousIndex")),
            Map.entry("java.util.Spliterator", Set.of(
                    "estimateSize", "getExactSizeIfKnown", "characteristics", "hasCharacteristics", "getComparator")),
            Map.entry("java.util.Enumeration", Set.of("hasMoreElements")),
            Map.entry("java.lang.StringBuilder", Set.of(
                    "capacity", "charAt", "chars", "codePointAt", "codePointBefore", "codePointCount", "codePoints",
                    "compareTo", "indexOf", "lastIndexOf", "length", "offsetByCodePoints", "subSequence", "substring",
                    "getChars", "isEmpty")),
            Map.entry("java.util.StringJoiner", Set.of("length")),
            Map.entry("java.util.BitSet", Set.of(
                    "cardinality", "get", "intersects", "isEmpty", "length", "nextClearBit", "nextSetBit",
                    "previousClearBit", "previousSetBit", "size", "stream", "toByteArray", "toLongArray", "clone")),
            Map.entry("java.util.Date", Set.of("before", "after", "getTime", "toInstant", "compareTo", "clone")),
            Map.entry("java.util.regex.Matcher", Set.of(
                    "group", "groupCount", "start", "end", "pattern", "toMatchResult", "hitEnd", "requireEnd",
                    "regionStart", "regionEnd", "hasTransparentBounds", "hasAnchoringBounds", "namedGroups")),
            Map.entry("java.io.StringWriter", Set.of("getBuffer")),
            Map.entry("io.jsonwebtoken.Claims", Set.of(
                    "getAudience", "getExpiration", "getId", "getIssuedAt", "getIssuer", "getNotBefore", "getSubject")),
            Map.entry("tools.jackson.databind.JsonNode", Set.of(
                    "asBigInteger", "asBigIntegerOpt", "asBoolean", "asBooleanOpt", "asDecimal", "asDecimalOpt",
                    "asDouble", "asDoubleOpt", "asFloat", "asFloatOpt", "asInt", "asIntOpt", "asLong", "asLongOpt",
                    "asOptional", "asShort", "asShortOpt", "asString", "asStringOpt", "asText", "asToken", "at",
                    "bigIntegerValue", "bigIntegerValueOpt", "binaryValue", "booleanValue", "booleanValueOpt",
                    "canConvertToExactIntegral", "canConvertToInt", "canConvertToLong", "canConvertToShort",
                    "decimalValue", "decimalValueOpt", "deepCopy", "doubleValue", "doubleValueOpt",
                    "findParent", "findParents", "findPath", "findValue", "findValues", "findValuesAsString",
                    "floatValue", "floatValueOpt", "forEachEntry", "get", "getNodeType", "has", "hasNonNull",
                    "intValue", "intValueOpt", "isArray", "isBigDecimal", "isBigInteger", "isBinary", "isBoolean",
                    "isContainer", "isDouble", "isEmpty", "isFloat", "isFloatingPointNumber", "isInt",
                    "isIntegralNumber", "isLong", "isMissingNode", "isNull", "isNumber", "isObject", "isPojo",
                    "isShort", "isString", "isTextual", "isValueNode", "iterator", "longValue", "longValueOpt", "numberType",
                    "numberValue", "optional", "path", "properties", "propertyNames", "propertyStream", "require",
                    "requireNonNull", "required", "requiredAt", "shortValue",
                    "shortValueOpt", "size", "spliterator", "stringValue", "stringValueOpt", "textValue",
                    "toPrettyString", "valueStream", "values")),
            Map.entry("tools.jackson.databind.node.ContainerNode", Set.of(
                    "arrayNode", "binaryNode", "booleanNode", "missingNode", "nullNode", "numberNode", "objectNode",
                    "pojoNode", "rawValueNode", "stringNode")),
            Map.entry("org.springframework.http.ProblemDetail", Set.of(
                    "getStatus", "getDetail", "getTitle", "getType", "getInstance", "getProperties")),
            Map.entry("org.springframework.beans.TypeMismatchException", Set.of(
                    "getPropertyName", "getRequiredType", "getValue", "getMessage")),
            Map.entry("org.springframework.web.ErrorResponseException", Set.of(
                    "getHeaders", "getBody", "getStatusCode", "getMessage")),
            Map.entry("tools.jackson.databind.json.JsonMapper$Builder", Set.of("build")),
            Map.entry("io.jsonwebtoken.JwtBuilder", Set.of("compact")),
            Map.entry("io.jsonwebtoken.JwtParserBuilder", Set.of("build")),
            Map.entry("com.networknt.schema.SchemaValidatorsConfig$Builder", Set.of("build")),
            Map.entry("io.lettuce.core.RedisURI$Builder", Set.of("build")),
            Map.entry("tools.jackson.databind.ObjectMapper", Set.of(
                    "readTree", "readValue", "readValues", "readerFor", "reader", "writer", "writerFor", "writeValue",
                    "writeValueAsBytes", "writeValueAsString", "createObjectNode", "createArrayNode", "convertValue",
                    "valueToTree", "treeToValue", "updateValue", "readerForUpdating", "getTypeFactory",
                    "getNodeFactory", "rebuild", "registeredModules", "version")),
            Map.entry("tools.jackson.databind.ObjectReader", Set.of(
                    "readValue", "readValues", "readTree", "with", "without", "forType", "withValueToUpdate", "at",
                    "createObjectNode", "createArrayNode", "treeToValue")),
            Map.entry("java.security.MessageDigest", Set.of("getAlgorithm", "getProvider", "getDigestLength")),
            Map.entry("javax.crypto.Cipher", Set.of(
                    "getAlgorithm", "getProvider", "getBlockSize", "getOutputSize", "getIV", "getParameters")),
            Map.entry("javax.crypto.Mac", Set.of("getAlgorithm", "getProvider", "getMacLength")),
            Map.entry("javax.crypto.KeyGenerator", Set.of("getAlgorithm", "getProvider")),
            Map.entry("io.lettuce.core.RedisURI", Set.of(
                    "getHost", "getPort", "getDatabase", "getCredentialsProvider", "getTimeout", "toURI")));

    private static final List<Class<?>> WRITABLE_ARGUMENT_TYPES = List.of(
            Appendable.class, OutputStream.class, InputStream.class, Reader.class, Channel.class, Buffer.class);

    private static final List<Class<?>> FILE_SYSTEM_TYPES = List.of(File.class, Path.class);

    private static final Set<String> WRITABLE_ARGUMENT_CLASSES = Set.of(
            "tools.jackson.core.JsonGenerator", "tools.jackson.core.JsonParser");

    private static final List<ArgumentSite> ARGUMENT_USES = List.of(
            argument(ArgumentUse.READS, 0, "com.tngtech.archunit.core.importer.ClassFileImporter", "importClasses",
                    "java.lang.Class[]"),
            argument(ArgumentUse.READS, 0, "com.tngtech.archunit.lang.ArchRule", "check",
                    "com.tngtech.archunit.core.domain.JavaClasses"),
            argument(ArgumentUse.READS, 0, "io.jsonwebtoken.JwtBuilder", "expiration", "java.util.Date"),
            argument(ArgumentUse.READS, 0, "io.jsonwebtoken.JwtBuilder", "issuedAt", "java.util.Date"),
            argument(ArgumentUse.READS, 1, "io.lettuce.core.LettuceFutures", "awaitAll", "java.time.Duration",
                    "java.util.concurrent.Future[]"),
            argument(ArgumentUse.READS, 0, "io.lettuce.core.RedisURI$Builder", "withPassword", "char[]"),
            argument(ArgumentUse.READS, 1, "io.lettuce.core.StaticCredentialsProvider", "<init>", "java.lang.String",
                    "char[]"),
            argument(ArgumentUse.READS, 0, "io.lettuce.core.api.StatefulRedisConnection", "dispatch",
                    "java.util.Collection"),
            argument(ArgumentUse.READS, 2, "io.lettuce.core.api.async.RedisAsyncCommands", "evalsha",
                    "java.lang.String", "io.lettuce.core.ScriptOutputType", "java.lang.Object[]",
                    "java.lang.Object[]"),
            argument(ArgumentUse.READS, 3, "io.lettuce.core.api.async.RedisAsyncCommands", "evalsha",
                    "java.lang.String", "io.lettuce.core.ScriptOutputType", "java.lang.Object[]",
                    "java.lang.Object[]"),
            argument(ArgumentUse.READS, 1, "io.micrometer.core.instrument.MeterRegistry", "counter",
                    "java.lang.String", "java.lang.String[]"),
            argument(ArgumentUse.READS, 0, "java.lang.String", "<init>", "byte[]", "java.nio.charset.Charset"),
            argument(ArgumentUse.READS, 1, "java.lang.String", "format", "java.lang.String", "java.lang.Object[]"),
            argument(ArgumentUse.READS, 0, "java.lang.String", "formatted", "java.lang.Object[]"),
            argument(ArgumentUse.READS, 1, "java.nio.file.Files", "exists", "java.nio.file.Path",
                    "java.nio.file.LinkOption[]"),
            argument(ArgumentUse.READS, 1, "java.nio.file.Files", "isDirectory", "java.nio.file.Path",
                    "java.nio.file.LinkOption[]"),
            argument(ArgumentUse.READS, 1, "java.nio.file.Path", "of", "java.lang.String", "java.lang.String[]"),
            argument(ArgumentUse.READS, 1, "java.nio.file.Paths", "get", "java.lang.String", "java.lang.String[]"),
            argument(ArgumentUse.READS, 0, "java.security.MessageDigest", "digest", "byte[]"),
            argument(ArgumentUse.READS, 0, "java.security.MessageDigest", "isEqual", "byte[]", "byte[]"),
            argument(ArgumentUse.READS, 1, "java.security.MessageDigest", "isEqual", "byte[]", "byte[]"),
            argument(ArgumentUse.READS, 0, "java.security.spec.PKCS8EncodedKeySpec", "<init>", "byte[]"),
            argument(ArgumentUse.READS, 0, "java.security.spec.X509EncodedKeySpec", "<init>", "byte[]"),
            argument(ArgumentUse.READS, 0, "java.util.Arrays", "copyOfRange", "byte[]", "int", "int"),
            argument(ArgumentUse.READS, 0, "java.util.Arrays", "stream", "java.lang.Object[]"),
            argument(ArgumentUse.READS, 0, "java.util.Base64$Encoder", "encode", "byte[]", "byte[]"),
            argument(ArgumentUse.READS, 0, "java.util.Base64$Encoder", "encodeToString", "byte[]"),
            argument(ArgumentUse.READS, 0, "java.util.Collections", "max", "java.util.Collection"),
            argument(ArgumentUse.READS, 0, "java.util.Collections", "min", "java.util.Collection"),
            argument(ArgumentUse.READS, 0, "java.util.Date", "before", "java.util.Date"),
            argument(ArgumentUse.READS, 1, "java.util.Formatter", "format", "java.lang.String", "java.lang.Object[]"),
            argument(ArgumentUse.READS, 0, "java.util.List", "copyOf", "java.util.Collection"),
            argument(ArgumentUse.READS, 0, "java.util.Map", "copyOf", "java.util.Map"),
            argument(ArgumentUse.READS, 0, "java.util.Objects", "hash", "java.lang.Object[]"),
            argument(ArgumentUse.READS, 0, "java.util.Set", "copyOf", "java.util.Collection"),
            argument(ArgumentUse.READS, 0, "java.util.Set", "removeAll", "java.util.Collection"),
            argument(ArgumentUse.READS, 0, "java.util.Set", "retainAll", "java.util.Collection"),
            argument(ArgumentUse.READS, 0, "java.util.concurrent.CompletableFuture", "allOf",
                    "java.util.concurrent.CompletableFuture[]"),
            argument(ArgumentUse.READS, 0, "javax.crypto.Cipher", "doFinal", "byte[]"),
            argument(ArgumentUse.READS, 0, "javax.crypto.Mac", "doFinal", "byte[]"),
            argument(ArgumentUse.READS, 0, "javax.crypto.Mac", "update", "byte[]"),
            argument(ArgumentUse.READS, 1, "javax.crypto.spec.GCMParameterSpec", "<init>", "int", "byte[]"),
            argument(ArgumentUse.READS, 0, "javax.crypto.spec.SecretKeySpec", "<init>", "byte[]", "java.lang.String"),
            argument(ArgumentUse.READS, 0, "org.assertj.core.api.AbstractStringAssert", "contains",
                    "java.lang.CharSequence[]"),
            argument(ArgumentUse.READS, 0, "org.assertj.core.api.AbstractThrowableAssert", "satisfies",
                    "org.assertj.core.api.ThrowingConsumer[]"),
            argument(ArgumentUse.READS, 0, "org.assertj.core.api.Assertions", "assertThat", "java.util.Collection"),
            argument(ArgumentUse.READS, 0, "org.assertj.core.api.Assertions", "assertThat", "java.util.List"),
            argument(ArgumentUse.READS, 0, "org.assertj.core.api.ListAssert", "containsExactly", "java.lang.Object[]"),
            argument(ArgumentUse.READS, 1, "org.springframework.boot.SpringApplication", "run", "java.lang.Class",
                    "java.lang.String[]"),
            argument(ArgumentUse.READS, 1, "org.springframework.boot.web.servlet.FilterRegistrationBean", "<init>",
                    "jakarta.servlet.Filter", "org.springframework.boot.web.servlet.ServletRegistrationBean[]"),
            argument(ArgumentUse.READS, 0, "org.springframework.boot.web.servlet.FilterRegistrationBean",
                    "addUrlPatterns", "java.lang.String[]"),
            argument(ArgumentUse.READS, 0, "org.springframework.data.redis.connection.RedisScriptingCommands",
                    "scriptLoad", "byte[]"),
            argument(ArgumentUse.READS, 1, "org.springframework.data.redis.core.StringRedisTemplate", "execute",
                    "org.springframework.data.redis.core.script.RedisScript", "java.util.List", "java.lang.Object[]"),
            argument(ArgumentUse.READS, 2, "org.springframework.data.redis.core.StringRedisTemplate", "execute",
                    "org.springframework.data.redis.core.script.RedisScript", "java.util.List", "java.lang.Object[]"),
            argument(ArgumentUse.READS, 0, "org.springframework.data.support.PageableExecutionUtils", "getPage",
                    "java.util.List", "org.springframework.data.domain.Pageable", "java.util.function.LongSupplier"),
            argument(ArgumentUse.READS, 1, "org.springframework.http.client.ClientHttpRequestExecution", "execute",
                    "org.springframework.http.HttpRequest", "byte[]"),
            argument(ArgumentUse.READS, 1, "org.springframework.jdbc.core.JdbcOperations", "queryForList",
                    "java.lang.String", "java.lang.Object[]"),
            argument(ArgumentUse.READS, 2, "org.springframework.jdbc.core.JdbcTemplate", "query", "java.lang.String",
                    "org.springframework.jdbc.core.RowMapper", "java.lang.Object[]"),
            argument(ArgumentUse.READS, 2, "org.springframework.jdbc.core.JdbcTemplate", "queryForObject",
                    "java.lang.String", "java.lang.Class", "java.lang.Object[]"),
            argument(ArgumentUse.READS, 1, "org.springframework.jdbc.core.JdbcTemplate", "update", "java.lang.String",
                    "java.lang.Object[]"),
            argument(ArgumentUse.READS, 1, "org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate",
                    "query", "java.lang.String", "java.util.Map", "org.springframework.jdbc.core.RowMapper"),
            argument(ArgumentUse.READS, 0, "org.springframework.jdbc.datasource.SimpleDriverDataSource",
                    "setConnectionProperties", "java.util.Properties"),
            argument(ArgumentUse.READS, 0,
                    "org.springframework.security.config.annotation.web.configurers.AuthorizeHttpRequestsConfigurer$AuthorizationManagerRequestMatcherRegistry",
                    "dispatcherTypeMatchers", "jakarta.servlet.DispatcherType[]"),
            argument(ArgumentUse.READS, 0,
                    "org.springframework.security.config.annotation.web.configurers.AuthorizeHttpRequestsConfigurer$AuthorizationManagerRequestMatcherRegistry",
                    "requestMatchers", "java.lang.String[]"),
            argument(ArgumentUse.READS, 1,
                    "org.springframework.security.config.annotation.web.configurers.AuthorizeHttpRequestsConfigurer$AuthorizationManagerRequestMatcherRegistry",
                    "requestMatchers", "org.springframework.http.HttpMethod", "java.lang.String[]"),
            argument(ArgumentUse.READS, 0, "org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator",
                    "<init>", "org.springframework.security.oauth2.core.OAuth2TokenValidator[]"),
            argument(ArgumentUse.READS, 0, "org.springframework.util.Assert", "notEmpty", "java.util.Collection",
                    "java.lang.String"),
            argument(ArgumentUse.READS, 4, "org.springframework.web.client.RestTemplate", "exchange",
                    "java.lang.String", "org.springframework.http.HttpMethod", "org.springframework.http.HttpEntity",
                    "java.lang.Class", "java.lang.Object[]"),
            argument(ArgumentUse.READS, 3, "org.springframework.web.client.RestTemplate", "postForEntity",
                    "java.lang.String", "java.lang.Object", "java.lang.Class", "java.lang.Object[]"),
            argument(ArgumentUse.READS, 0, "org.springframework.web.cors.CorsConfiguration", "setAllowedHeaders",
                    "java.util.List"),
            argument(ArgumentUse.READS, 0, "org.springframework.web.cors.CorsConfiguration", "setAllowedMethods",
                    "java.util.List"),
            argument(ArgumentUse.READS, 0, "org.springframework.web.cors.CorsConfiguration", "setAllowedOrigins",
                    "java.util.List"),
            argument(ArgumentUse.READS, 0,
                    "org.springframework.web.servlet.config.annotation.InterceptorRegistration", "addPathPatterns",
                    "java.lang.String[]"),
            argument(ArgumentUse.READS, 1, "org.springframework.web.util.UriComponentsBuilder", "queryParam",
                    "java.lang.String", "java.lang.Object[]"),
            argument(ArgumentUse.READS, 0, "tools.jackson.databind.ObjectMapper", "readValue", "byte[]",
                    "java.lang.Class"),
            argument(ArgumentUse.READS, 0, "tools.jackson.databind.ObjectReader", "readValue",
                    "tools.jackson.databind.JsonNode"),
            argument(ArgumentUse.READS, 1, "tools.jackson.databind.JsonNode", "equals", "java.util.Comparator",
                    "tools.jackson.databind.JsonNode"),
            argument(ArgumentUse.READS, 0, "tools.jackson.databind.node.ObjectNode", "remove", "java.util.Collection"),
            argument(ArgumentUse.KEEPS, 0, "java.util.ArrayList", "<init>", "java.util.Collection"),
            argument(ArgumentUse.KEEPS, 0, "java.util.HashMap", "<init>", "java.util.Map"),
            argument(ArgumentUse.KEEPS, 0, "java.util.HashSet", "<init>", "java.util.Collection"),
            argument(ArgumentUse.KEEPS, 0, "java.util.LinkedHashSet", "<init>", "java.util.Collection"),
            argument(ArgumentUse.KEEPS, 0, "java.util.TreeMap", "<init>", "java.util.Map"),
            argument(ArgumentUse.KEEPS, 0, "java.util.TreeSet", "<init>", "java.util.Collection"),
            argument(ArgumentUse.KEEPS, 0, "java.util.List", "addAll", "java.util.Collection"),
            argument(ArgumentUse.KEEPS, 0, "java.util.Set", "addAll", "java.util.Collection"),
            argument(ArgumentUse.KEEPS, 0, "java.util.Map", "putAll", "java.util.Map"),
            argument(ArgumentUse.KEEPS, 0, "java.util.Arrays", "asList", "java.lang.Object[]"),
            argument(ArgumentUse.KEEPS, 0, "java.util.List", "of", "java.lang.Object[]"),
            argument(ArgumentUse.KEEPS, 0, "java.util.Set", "of", "java.lang.Object[]"),
            argument(ArgumentUse.KEEPS, 0, "java.util.Map", "ofEntries", "java.util.Map$Entry[]"),
            argument(ArgumentUse.KEEPS, 0, "java.util.stream.Stream", "of", "java.lang.Object[]"),
            argument(ArgumentUse.KEEPS, 0, "java.util.Collections", "newSetFromMap", "java.util.Map"),
            argument(ArgumentUse.KEEPS, 0, "java.util.Collections", "unmodifiableList", "java.util.List"),
            argument(ArgumentUse.KEEPS, 0, "java.util.Collections", "unmodifiableMap", "java.util.Map"),
            argument(ArgumentUse.KEEPS, 0, "java.util.Collections", "unmodifiableSet", "java.util.Set"),
            argument(ArgumentUse.KEEPS, 1, "tools.jackson.databind.node.ObjectNode", "set", "java.lang.String",
                    "tools.jackson.databind.JsonNode"),
            argument(ArgumentUse.KEEPS, 0, "tools.jackson.databind.node.ArrayNode", "add",
                    "tools.jackson.databind.JsonNode"),
            argument(ArgumentUse.KEEPS, 0, "org.springframework.data.domain.PageImpl", "<init>", "java.util.List",
                    "org.springframework.data.domain.Pageable", "long"),
            argument(ArgumentUse.KEEPS, 2,
                    "org.springframework.security.authentication.UsernamePasswordAuthenticationToken", "<init>",
                    "java.lang.Object", "java.lang.Object", "java.util.Collection"),
            argument(ArgumentUse.KEEPS, 1, "org.springframework.data.redis.listener.RedisMessageListenerContainer",
                    "addMessageListener", "org.springframework.data.redis.connection.MessageListener",
                    "java.util.Collection"),
            argument(ArgumentUse.KEEPS, 0, "io.jsonwebtoken.JwtBuilder", "claims", "java.util.Map"),
            argument(ArgumentUse.BORROWS, 0, "java.util.regex.Matcher", "appendReplacement",
                    "java.lang.StringBuilder", "java.lang.String"),
            argument(ArgumentUse.BORROWS, 0, "java.util.regex.Matcher", "appendTail", "java.lang.StringBuilder"),
            argument(ArgumentUse.BORROWS, 2, "java.lang.String", "getChars", "int", "int", "char[]", "int"),
            argument(ArgumentUse.BORROWS, 1, "java.util.Base64$Encoder", "encode", "byte[]", "byte[]"),
            argument(ArgumentUse.BORROWS, 0, "java.util.ArrayList", "toArray", "java.lang.Object[]"),
            argument(ArgumentUse.BORROWS, 0, "java.util.List", "toArray", "java.lang.Object[]"),
            argument(ArgumentUse.BORROWS, 0, "tools.jackson.databind.ObjectMapper", "writeValue", "java.io.Writer",
                    "java.lang.Object"),
            argument(ArgumentUse.BORROWS, 0, "java.lang.Object", "equals", "java.lang.Object"),
            argument(ArgumentUse.BORROWS, 0, "java.util.Collection", "contains", "java.lang.Object"),
            argument(ArgumentUse.BORROWS, 0, "java.util.Collection", "containsAll", "java.util.Collection"),
            argument(ArgumentUse.BORROWS, 0, "java.util.List", "indexOf", "java.lang.Object"),
            argument(ArgumentUse.BORROWS, 0, "java.util.Map", "containsKey", "java.lang.Object"),
            argument(ArgumentUse.BORROWS, 0, "java.util.Map", "containsValue", "java.lang.Object"),
            argument(ArgumentUse.BORROWS, 0, "java.util.Map", "get", "java.lang.Object"),
            argument(ArgumentUse.WRITES, 0, "tools.jackson.databind.ObjectMapper", "updateValue", "java.lang.Object",
                    "java.lang.Object"),
            argument(ArgumentUse.WRITES, 0, "tools.jackson.databind.ObjectMapper", "readerForUpdating",
                    "java.lang.Object"),
            argument(ArgumentUse.WRITES, 0, "tools.jackson.databind.ObjectReader", "withValueToUpdate",
                    "java.lang.Object"));

    private static final Map<String, List<ArgumentSite>> ARGUMENT_USES_BY_NAME = ARGUMENT_USES.stream()
            .collect(Collectors.collectingAndThen(Collectors.groupingBy(site -> site.overload().name(),
                    Collectors.toUnmodifiableList()), Map::copyOf));

    private static final String CIPHER = "javax.crypto.Cipher";

    private static final Set<String> PARAMETERIZED_INITS = Set.of(
            "init(int, java.security.Key, java.security.spec.AlgorithmParameterSpec)",
            "init(int, java.security.Key, java.security.AlgorithmParameters)");

    private static final Set<String> KEY_GENERATION = Set.of("javax.crypto.KeyGenerator.generateKey");

    private static final Set<String> STATIC_MUTATION_OWNERS = Set.of("java.util.Arrays", "java.util.Collections");

    private static final Set<String> STATIC_READERS = Set.of(
            "asList", "binarySearch", "compare", "compareUnsigned", "copyOf", "copyOfRange", "deepEquals",
            "deepHashCode", "deepToString", "equals", "hashCode", "mismatch", "spliterator", "stream", "toString",
            "asLifoQueue", "checkedCollection", "checkedList", "checkedMap", "checkedNavigableMap",
            "checkedNavigableSet", "checkedQueue", "checkedSet", "checkedSortedMap", "checkedSortedSet", "disjoint",
            "emptyEnumeration", "emptyIterator", "emptyList", "emptyListIterator", "emptyMap", "emptyNavigableMap",
            "emptyNavigableSet", "emptySet", "emptySortedMap", "emptySortedSet", "enumeration", "frequency",
            "indexOfSubList", "lastIndexOfSubList", "max", "min", "nCopies", "newSequencedSetFromMap",
            "newSetFromMap", "reverseOrder", "singleton", "singletonList", "singletonMap", "synchronizedCollection",
            "synchronizedList", "synchronizedMap", "synchronizedNavigableMap", "synchronizedNavigableSet",
            "synchronizedSet", "synchronizedSortedMap", "synchronizedSortedSet", "unmodifiableCollection",
            "unmodifiableList", "unmodifiableMap", "unmodifiableNavigableMap", "unmodifiableNavigableSet",
            "unmodifiableSequencedCollection", "unmodifiableSequencedMap", "unmodifiableSequencedSet",
            "unmodifiableSet", "unmodifiableSortedMap", "unmodifiableSortedSet");

    private static final Map<String, Set<String>> STATIC_HELPERS = Map.of(
            "org.springframework.util.Assert", Set.of(
                    "hasText", "hasLength", "isNull", "isTrue", "notEmpty", "notNull", "state", "isInstanceOf",
                    "isAssignable", "noNullElements", "doesNotContain"),
            "org.springframework.util.StringUtils", Set.of("hasText"),
            "io.jsonwebtoken.Jwts", Set.of("builder", "parser"),
            "com.networknt.schema.JsonSchemaFactory", Set.of("getInstance"));

    private static final Map<String, Integer> STATIC_MUTATOR_TARGETS = Map.ofEntries(
            Map.entry("java.util.Arrays.sort", 0), Map.entry("java.util.Arrays.parallelSort", 0),
            Map.entry("java.util.Arrays.fill", 0), Map.entry("java.util.Arrays.setAll", 0),
            Map.entry("java.util.Arrays.parallelSetAll", 0), Map.entry("java.util.Arrays.parallelPrefix", 0),
            Map.entry("java.util.Collections.sort", 0), Map.entry("java.util.Collections.shuffle", 0),
            Map.entry("java.util.Collections.reverse", 0), Map.entry("java.util.Collections.swap", 0),
            Map.entry("java.util.Collections.fill", 0), Map.entry("java.util.Collections.rotate", 0),
            Map.entry("java.util.Collections.addAll", 0), Map.entry("java.util.Collections.copy", 0),
            Map.entry("java.util.Collections.replaceAll", 0), Map.entry("java.util.Collections.list", 0),
            Map.entry("java.lang.System.arraycopy", 2));

    // Library methods whose specification promises a new object.
    private static final Set<String> FRESH_FACTORIES = Set.of(
                "java.util.EnumSet.allOf", "java.util.EnumSet.noneOf", "java.util.EnumSet.copyOf",
                "java.util.EnumSet.of", "java.util.EnumSet.range", "java.util.EnumSet.complementOf",
                "java.util.HashMap.newHashMap", "java.util.HashSet.newHashSet",
                "java.util.LinkedHashMap.newLinkedHashMap", "java.util.LinkedHashSet.newLinkedHashSet",
                "java.util.regex.Pattern.matcher", "tools.jackson.databind.JsonNode.deepCopy",
                "tools.jackson.databind.node.ContainerNode.deepCopy",
                "tools.jackson.databind.node.ObjectNode.deepCopy", "tools.jackson.databind.node.ArrayNode.deepCopy",
                "tools.jackson.databind.ObjectMapper.createObjectNode",
                "tools.jackson.databind.ObjectMapper.createArrayNode",
                "tools.jackson.databind.json.JsonMapper.createObjectNode",
                "tools.jackson.databind.json.JsonMapper.createArrayNode",
                "tools.jackson.databind.ObjectMapper.readTree", "tools.jackson.databind.json.JsonMapper.readTree",
                "tools.jackson.databind.ObjectReader.readTree",
                "tools.jackson.databind.node.JsonNodeFactory.objectNode",
                "tools.jackson.databind.node.JsonNodeFactory.arrayNode",
                "tools.jackson.databind.json.JsonMapper.builder",
                "tools.jackson.databind.json.JsonMapper.builderWithJackson2Defaults",
                "tools.jackson.databind.json.JsonMapper$Builder.build", "io.jsonwebtoken.Jwts.builder",
                "io.jsonwebtoken.Jwts.parser", "io.jsonwebtoken.JwtParserBuilder.build",
                "com.networknt.schema.SchemaValidatorsConfig.builder",
                "com.networknt.schema.SchemaValidatorsConfig$Builder.build", "io.lettuce.core.RedisURI.builder",
                "io.lettuce.core.RedisURI$Builder.build", "org.jsoup.safety.Safelist.none",
                "org.springframework.http.ProblemDetail.forStatus", "java.security.MessageDigest.getInstance",
                "javax.crypto.Cipher.getInstance", "javax.crypto.Mac.getInstance",
                "javax.crypto.KeyGenerator.getInstance");

    // The enhanced for statement calls iterator() once per loop, so an Iterable that handed out a shared
    // iterator would already break nested loops over the same object.
    private static final Map<String, Role> FRESH_ITERATORS = Map.of(
            "iterator", Role.ITERABLE, "spliterator", Role.ITERABLE,
            "listIterator", Role.COLLECTION, "descendingIterator", Role.COLLECTION);

    private static final Set<String> CURSOR_MOVES = Set.of(
            "next", "previous", "hasNext", "hasPrevious", "nextIndex", "previousIndex", "forEachRemaining",
            "tryAdvance", "trySplit", "estimateSize", "characteristics", "getExactSizeIfKnown", "hasCharacteristics",
            "getComparator", "nextElement", "hasMoreElements", "asIterator", "nextInt", "nextLong", "nextDouble");

    private static final Set<String> ELEMENT_MOVES = Set.of("next", "previous", "nextElement");

    private static final Set<String> BACKED_SETS = Set.of(
                "java.util.Collections.newSetFromMap", "java.util.Collections.newSequencedSetFromMap");

    private static final Set<String> STATIC_CHOICES = Set.of(
                "java.util.Objects.requireNonNullElse", "java.util.Objects.requireNonNullElseGet");

    private static final Set<String> OPTIONAL_CHOICES = Set.of("java.util.Optional.orElse");

    private static final Set<String> IMMUTABLE_TYPES = Set.of(
                "java.lang.String", "java.lang.Integer", "java.lang.Long", "java.lang.Short", "java.lang.Byte",
                "java.lang.Character", "java.lang.Boolean", "java.lang.Double", "java.lang.Float", "java.lang.Class",
                "java.math.BigDecimal", "java.math.BigInteger", "java.util.UUID", "java.time.Instant",
                "java.time.Duration", "java.time.LocalDate", "java.time.LocalDateTime", "java.time.OffsetDateTime",
                "java.time.ZonedDateTime");

    private static final Set<String> COPYING_STORES = Set.of("<init>", "addAll", "putAll", "setAll");

    private static final Set<String> STREAM_KEEPS = Set.of(
            "filter", "peek", "sorted", "distinct", "limit", "skip", "takeWhile", "dropWhile", "sequential",
            "parallel", "unordered", "onClose");

    private static final Set<String> STREAM_SOURCES = Set.of("stream", "parallelStream");

    private static final Set<String> ELEMENT_RUNNERS = Set.of(
            "map", "flatMap", "filter", "peek", "forEach", "forEachOrdered", "anyMatch", "allMatch", "noneMatch",
            "takeWhile", "dropWhile");

    private static final Set<String> STREAMS = Set.of(
            "java.util.stream.Stream", "java.util.stream.IntStream", "java.util.stream.LongStream",
            "java.util.stream.DoubleStream");

    private static final String STREAM = "java.util.stream.Stream";

    private static final String SPLITERATOR_STREAM = "java.util.stream.StreamSupport.stream";

    private static final String EMPTY_STREAM = "java.util.stream.Stream.empty";

    private static final String COLLECTORS = "java.util.stream.Collectors";

    private static final String TO_COLLECTION = COLLECTORS + ".toCollection";

    private static final String NULL_CHECK = "java.util.Objects.requireNonNull";

    private static final String OBJECT = "java.lang.Object";

    private static final String LAMBDA_METAFACTORY = "java.lang.invoke.LambdaMetafactory";

    private LibraryTypes() {
    }

    record Overload(String owner, String name, List<String> parameters) {

        static Overload of(JavaAccess<?> call) {
            List<String> parameters = call.getTarget() instanceof AccessTarget.CodeUnitAccessTarget target
                    ? target.getRawParameterTypes().stream().map(Overload::typeName).toList()
                    : List.of();
            return new Overload(judgedOwner(call).getName(), call.getName(), parameters);
        }

        static Overload of(MethodInsnNode call) {
            return new Overload(call.owner.replace('/', '.'), call.name,
                    Stream.of(Type.getArgumentTypes(call.desc)).map(Type::getClassName).toList());
        }

        String member() {
            return owner + "." + name;
        }

        String signature() {
            return name + "(" + String.join(", ", parameters) + ")";
        }

        private static String typeName(JavaClass type) {
            return Option.from(type.tryGetComponentType())
                    .fold(component -> typeName(component) + "[]", type::getName);
        }
    }

    enum ArgumentUse {
        READS, KEEPS, BORROWS, WRITES
    }

    @FunctionalInterface
    interface Lineage {

        boolean isA(String type);
    }

    sealed interface LibraryType {

        record Stateful(Set<String> readers) implements LibraryType {
        }

        record StaticMutator(Set<String> readers) implements LibraryType {
        }

        record StaticHelper(Set<String> readers) implements LibraryType {
        }

        record Value() implements LibraryType {
        }

        record UnlistedUtility() implements LibraryType {
        }

        record Unlisted() implements LibraryType {
        }
    }

    enum ContainerMember {
        READ_OUT("path", "get", "required", "requiredAt", "at", "findValue", "findParent", "findPath", "getFirst",
                "getLast", "getValue", "first", "last", "peek", "peekFirst", "peekLast", "element", "getBody"),
        ENTRY_READ_OUT("firstEntry", "lastEntry", "floorEntry", "ceilingEntry", "higherEntry", "lowerEntry"),
        VIEW("elements", "values", "keySet", "subList", "headMap", "tailMap", "subMap", "headSet", "tailSet",
                "subSet", "descendingMap", "descendingSet", "descendingKeySet", "reversed", "navigableKeySet",
                "sequencedKeySet", "sequencedValues"),
        ENTRY_VIEW("entrySet", "sequencedEntrySet", "properties"),
        ELEMENT_RESULT("put", "putIfAbsent", "replace", "remove", "set", "poll", "pollFirst", "pollLast", "pop",
                "removeFirst", "removeLast", "compute", "computeIfAbsent", "computeIfPresent", "merge",
                "pollFirstEntry", "pollLastEntry", "putFirst", "putLast", "putObject", "putArray", "withObject",
                "withArray", "withObjectProperty", "withArrayProperty", "addObject", "addArray", "insertObject",
                "insertArray"),
        DEFAULTING("getOrDefault");

        private final Set<String> names;

        ContainerMember(String... names) {
            this.names = Set.of(names);
        }
    }

    enum Role {
        PART(Collection.class, Map.class, Map.Entry.class, Iterator.class, JsonNode.class,
                ErrorResponseException.class, ProblemDetail.class),
        STORE(Collection.class, Map.class, Map.Entry.class, JsonNode.class),
        STREAM(BaseStream.class),
        COLLECTION(Collection.class),
        ITERABLE(Iterable.class),
        ITERATOR(Iterator.class),
        LAMBDA_RUNNER(Iterable.class, Map.class, Iterator.class, Optional.class, BaseStream.class, Option.class);

        private final List<Class<?>> types;

        Role(Class<?>... types) {
            this.types = List.of(types);
        }

        boolean admits(Lineage owner) {
            return types.stream().anyMatch(type -> owner.isA(type.getName()));
        }
    }

    record ArgumentSite(Overload overload, int position, ArgumentUse use) {
    }

    record Listing(Set<String> types, Set<String> members) {
    }

    static JavaClass judgedOwner(JavaAccess<?> call) {
        JavaClass owner = call.getTargetOwner();
        if (owner.isEnum() && ENUM_COMPANIONS.contains(call.getName())) {
            return Option.from(owner.getRawSuperclass()).fold(declarer -> declarer, () -> owner);
        }
        return Option.from(call.getTarget().resolveMember().map(JavaMember::getOwner))
                .filter(declarer -> UNIVERSAL_DECLARERS.contains(declarer.getName()))
                .fold(declarer -> declarer, () -> owner);
    }

    static LibraryType of(JavaClass owner) {
        return of(owner.getName(), owner::isAssignableTo);
    }

    static LibraryType of(String owner, Lineage lineage) {
        if (holdsState(owner, lineage)) {
            return new LibraryType.Stateful(readers(lineage));
        }
        if (STATIC_MUTATION_OWNERS.contains(owner)) {
            return new LibraryType.StaticMutator(STATIC_READERS);
        }
        if (STATIC_HELPERS.containsKey(owner)) {
            return new LibraryType.StaticHelper(STATIC_HELPERS.get(owner));
        }
        if (isPureOwner(owner) || VALUE_TYPES.contains(owner)
                || FUNCTIONAL_PACKAGES.stream().anyMatch(owner::startsWith)) {
            return new LibraryType.Value();
        }
        return owner.startsWith(UTIL_PACKAGE) ? new LibraryType.UnlistedUtility() : new LibraryType.Unlisted();
    }

    static boolean isReader(String name, Lineage owner) {
        return readers(owner).contains(name);
    }

    static Option<ArgumentUse> use(Overload overload, int position, Lineage owner) {
        return Option.from(ARGUMENT_USES_BY_NAME.getOrDefault(overload.name(), List.of()).stream()
                .filter(site -> site.position() == position)
                .filter(site -> site.overload().parameters().equals(overload.parameters()))
                .filter(site -> owner.isA(site.overload().owner()))
                .map(ArgumentSite::use)
                .findFirst());
    }

    static boolean isWritable(JavaClass type) {
        return type.isArray() || WRITABLE_ARGUMENT_TYPES.stream().anyMatch(type::isAssignableTo)
                || WRITABLE_ARGUMENT_CLASSES.stream().anyMatch(type::isAssignableTo)
                || holdsState(type.getName(), type::isAssignableTo);
    }

    static boolean isFileSystem(JavaClass type) {
        return FILE_SYSTEM_TYPES.stream().anyMatch(type::isAssignableTo);
    }

    static boolean isEffectful(Overload overload) {
        String owner = overload.owner();
        return EFFECTFUL_JDK.contains(overload.member()) || EFFECTFUL_OVERLOADS.contains(overload)
                || EFFECTFUL_TYPES.contains(owner) || EFFECTFUL_PREFIXES.stream().anyMatch(owner::startsWith)
                || overload.name().equals(EFFECTFUL_NAME)
                || (owner.equals(CLOCK) && !CLOCK_FACTORIES.contains(overload.name()));
    }

    static boolean logs(Overload overload) {
        return overload.owner().startsWith(LOGGING_PACKAGE);
    }

    static boolean drawsRandomness(Overload overload) {
        return (overload.owner().equals(CIPHER) && overload.name().equals("init")
                && !PARAMETERIZED_INITS.contains(overload.signature()))
                || KEY_GENERATION.contains(overload.member());
    }

    static boolean isPure(Overload overload) {
        Set<String> admitted = PURE_METHODS.getOrDefault(overload.owner(), Set.of());
        return admitted.contains(overload.name()) || admitted.contains(overload.signature());
    }

    static Option<Integer> writtenArgument(Overload overload) {
        return Option.fromNullable(STATIC_MUTATOR_TARGETS.get(overload.member()));
    }

    static boolean buildsNew(Overload overload) {
        return FRESH_FACTORIES.contains(overload.member());
    }

    static boolean opensCursor(String name, Lineage owner) {
        return Option.fromNullable(FRESH_ITERATORS.get(name)).fold(role -> role.admits(owner), () -> false);
    }

    static boolean isCursorMove(String name) {
        return CURSOR_MOVES.contains(name);
    }

    static boolean isElementMove(String name) {
        return ELEMENT_MOVES.contains(name);
    }

    static Option<ContainerMember> containerMember(String name) {
        return Option.from(Arrays.stream(ContainerMember.values())
                .filter(member -> member.names.contains(name))
                .findFirst());
    }

    static boolean backsOntoItsArgument(Overload overload) {
        return BACKED_SETS.contains(overload.member());
    }

    static boolean isStaticChoice(Overload overload) {
        return STATIC_CHOICES.contains(overload.member());
    }

    static boolean isOptionalChoice(Overload overload) {
        return OPTIONAL_CHOICES.contains(overload.member());
    }

    static boolean isImmutable(String className) {
        return IMMUTABLE_TYPES.contains(className);
    }

    static boolean copiesArguments(String name) {
        return COPYING_STORES.contains(name);
    }

    static boolean keepsTheStream(String name) {
        return STREAM_KEEPS.contains(name);
    }

    static boolean opensAStream(String name) {
        return STREAM_SOURCES.contains(name);
    }

    static boolean runsPerElement(String name) {
        return ELEMENT_RUNNERS.contains(name);
    }

    static boolean runsLambdas(String owner, Lineage lineage) {
        return owner.equals(COLLECTORS) || Role.LAMBDA_RUNNER.admits(lineage);
    }

    static boolean returnsItsArgument(Overload overload) {
        return overload.member().equals(NULL_CHECK) && !overload.parameters().isEmpty()
                && overload.parameters().getFirst().equals(OBJECT);
    }

    static boolean streamsASpliterator(Overload overload) {
        return overload.member().equals(SPLITERATOR_STREAM);
    }

    static boolean streamsNothing(Overload overload) {
        return overload.member().equals(EMPTY_STREAM);
    }

    static boolean streamsOneElement(Overload overload) {
        return overload.equals(new Overload(STREAM, "of", List.of(OBJECT)));
    }

    static boolean collectsToACollection(Overload overload) {
        return overload.member().equals(TO_COLLECTION);
    }

    static boolean collectsWithACollector(Overload overload) {
        return overload.equals(new Overload(STREAM, "collect", List.of("java.util.stream.Collector")));
    }

    static boolean collectsWithASupplier(Overload overload) {
        return STREAMS.contains(overload.owner()) && overload.name().equals("collect")
                && overload.parameters().size() == 3
                && overload.parameters().getFirst().equals("java.util.function.Supplier");
    }

    static boolean holdsParts(String className, Lineage lineage) {
        return className.equals(OBJECT) || Role.PART.admits(lineage);
    }

    static boolean makesLambdas(String bootstrapOwner) {
        return bootstrapOwner.equals(LAMBDA_METAFACTORY);
    }

    static List<Listing> listings() {
        Stream<Listing> readers = READERS.entrySet().stream()
                .map(entry -> new Listing(Set.of(entry.getKey()), entry.getValue()));
        Stream<Listing> helpers = STATIC_HELPERS.entrySet().stream()
                .map(entry -> new Listing(Set.of(entry.getKey()), entry.getValue()));
        Stream<Listing> pure = PURE_METHODS.entrySet().stream()
                .map(entry -> new Listing(Set.of(entry.getKey()), entry.getValue().stream()
                        .filter(member -> !member.contains("("))
                        .collect(Collectors.toUnmodifiableSet())));
        Stream<Listing> members = Stream.of(EFFECTFUL_JDK, KEY_GENERATION, STATIC_MUTATOR_TARGETS.keySet(),
                        FRESH_FACTORIES, BACKED_SETS, STATIC_CHOICES, OPTIONAL_CHOICES,
                        Set.of(NULL_CHECK, SPLITERATOR_STREAM, EMPTY_STREAM, TO_COLLECTION))
                .flatMap(Set::stream)
                .map(member -> new Listing(Set.of(member.substring(0, member.lastIndexOf('.'))),
                        Set.of(member.substring(member.lastIndexOf('.') + 1))));
        Stream<Listing> shared = Stream.of(
                new Listing(Set.of(OBJECT), OBJECT_READERS),
                new Listing(STATIC_MUTATION_OWNERS, STATIC_READERS),
                new Listing(CURSOR_CLASSES, CURSOR_MOVES),
                new Listing(Set.of(CIPHER), Set.of("init")),
                new Listing(STREAMS, Set.of("collect")),
                new Listing(Set.of(STREAM), Set.of("of", "collect")));
        Stream<Listing> types = Stream.of(VALUE_TYPES, STATEFUL_SUPERTYPES, STATEFUL_CLASSES, WRITABLE_ARGUMENT_CLASSES,
                        IMMUTABLE_TYPES, EFFECTFUL_TYPES, Set.of(COLLECTORS, LAMBDA_METAFACTORY, CLOCK),
                        PURE_PREFIXES.stream()
                                .filter(prefix -> !prefix.endsWith(".") && !prefix.equals("["))
                                .collect(Collectors.toUnmodifiableSet()))
                .map(names -> new Listing(names, Set.of()));
        return Stream.of(readers, helpers, pure, members, shared, types).flatMap(listing -> listing).toList();
    }

    static List<Overload> listedOverloads() {
        Stream<Overload> pure = PURE_METHODS.entrySet().stream()
                .flatMap(entry -> entry.getValue().stream()
                        .filter(member -> member.contains("("))
                        .map(member -> overload(entry.getKey(), member)));
        Stream<Overload> inits = PARAMETERIZED_INITS.stream().map(member -> overload(CIPHER, member));
        Stream<Overload> others = Stream.of(new Overload(STREAM, "of", List.of(OBJECT)),
                new Overload(STREAM, "collect", List.of("java.util.stream.Collector")));
        return Stream.of(ARGUMENT_USES.stream().map(ArgumentSite::overload), EFFECTFUL_OVERLOADS.stream(), pure,
                        inits, others)
                .flatMap(overloads -> overloads)
                .toList();
    }

    static List<ArgumentSite> argumentSites() {
        return ARGUMENT_USES;
    }

    private static Overload overload(String owner, String signature) {
        String parameters = signature.substring(signature.indexOf('(') + 1, signature.length() - 1);
        return new Overload(owner, signature.substring(0, signature.indexOf('(')),
                parameters.isEmpty() ? List.of() : List.of(parameters.split(", ")));
    }

    private static ArgumentSite argument(ArgumentUse use, int position, String owner, String name,
            String... parameters) {
        return new ArgumentSite(new Overload(owner, name, List.of(parameters)), position, use);
    }

    private static boolean holdsState(String owner, Lineage lineage) {
        boolean cursor = owner.startsWith(UTIL_PACKAGE)
                ? CURSOR_CLASSES.contains(owner)
                : CURSOR_TYPES.stream().anyMatch(type -> lineage.isA(type.getName()));
        return cursor || STATEFUL_CLASSES.contains(owner) || STATEFUL_SUPERTYPES.stream().anyMatch(lineage::isA);
    }

    private static Set<String> readers(Lineage owner) {
        return Stream.concat(OBJECT_READERS.stream(), READERS.entrySet().stream()
                        .filter(entry -> owner.isA(entry.getKey()))
                        .flatMap(entry -> entry.getValue().stream()))
                .collect(Collectors.toUnmodifiableSet());
    }

    private static boolean isPureOwner(String owner) {
        return PURE_PREFIXES.stream().anyMatch(pure -> pure.endsWith(".") || pure.equals("[")
                ? owner.startsWith(pure)
                : owner.equals(pure));
    }
}
