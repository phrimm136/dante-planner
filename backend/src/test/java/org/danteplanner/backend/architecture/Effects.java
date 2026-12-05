package org.danteplanner.backend.architecture;

import com.tngtech.archunit.core.domain.AccessTarget;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.domain.JavaField;
import com.tngtech.archunit.core.domain.JavaFieldAccess;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.core.domain.JavaModifier;

import org.danteplanner.backend.shared.MutableState;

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
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.Spliterator;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

final class Effects {

    private static final String ROOT = "org.danteplanner.backend";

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

    private static final String CONSTRUCTOR = "<init>";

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
            "java.util.Locale.getDefault", "java.util.Locale.setDefault");

    private static final List<String> STATELESS_BY_CONTRACT = List.of(
            "jakarta.persistence.Entity", "jakarta.persistence.Embeddable", "jakarta.persistence.MappedSuperclass",
            "org.springframework.boot.context.properties.ConfigurationProperties", "lombok.Generated");

    private static final String CONCURRENT_PACKAGE = "java.util.concurrent";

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

    static final Set<String> OBJECT_READERS = Set.of("equals", "hashCode", "toString", "getClass");

    static final Map<String, Set<String>> READERS = Map.ofEntries(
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
                    "decimalValue", "decimalValueOpt", "deepCopy", "doubleValue", "doubleValueOpt", "elements",
                    "findParent", "findParents", "findPath", "findValue", "findValues", "findValuesAsString",
                    "floatValue", "floatValueOpt", "forEachEntry", "get", "getNodeType", "has", "hasNonNull",
                    "intValue", "intValueOpt", "isArray", "isBigDecimal", "isBigInteger", "isBinary", "isBoolean",
                    "isContainer", "isDouble", "isEmpty", "isFloat", "isFloatingPointNumber", "isInt",
                    "isIntegralNumber", "isLong", "isMissingNode", "isNull", "isNumber", "isObject", "isPojo",
                    "isShort", "isString", "isTextual", "isValueNode", "iterator", "longValue", "longValueOpt", "numberType",
                    "numberValue", "optional", "path", "properties", "propertyNames", "propertyStream", "require",
                    "requireNonNull", "required", "requiredAt", "shortValue",
                    "shortValueOpt", "size", "spliterator", "stringValue", "stringValueOpt", "textValue",
                    "toPrettyString", "valueStream", "values", "arrayNode", "binaryNode", "booleanNode",
                    "missingNode", "nullNode", "numberNode", "objectNode", "pojoNode", "rawValueNode",
                    "stringNode")),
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

    private static final Set<String> WRITTEN_OBJECT_ARGUMENTS = Set.of(
            "tools.jackson.databind.ObjectMapper.updateValue(java.lang.Object, java.lang.Object)#0",
            "tools.jackson.databind.ObjectMapper.readerForUpdating(java.lang.Object)#0",
            "tools.jackson.databind.ObjectReader.withValueToUpdate(java.lang.Object)#0");

    private static final String CIPHER = "javax.crypto.Cipher";

    private static final Set<String> PARAMETERIZED_INITS = Set.of(
            "init(int, java.security.Key, java.security.spec.AlgorithmParameterSpec)",
            "init(int, java.security.Key, java.security.AlgorithmParameters)");

    private static final Set<String> KEY_GENERATION = Set.of("javax.crypto.KeyGenerator.generateKey");

    private static final Set<String> ARGUMENT_READERS = Set.of(
            "com.tngtech.archunit.core.importer.ClassFileImporter.importClasses(java.lang.Class[])#0",
            "com.tngtech.archunit.lang.ArchRule.check(com.tngtech.archunit.core.domain.JavaClasses)#0",
            "io.jsonwebtoken.JwtBuilder.expiration(java.util.Date)#0",
            "io.jsonwebtoken.JwtBuilder.issuedAt(java.util.Date)#0",
            "io.lettuce.core.LettuceFutures.awaitAll(java.time.Duration, java.util.concurrent.Future[])#1",
            "io.lettuce.core.RedisURI$Builder.withPassword(char[])#0",
            "io.lettuce.core.StaticCredentialsProvider.<init>(java.lang.String, char[])#1",
            "io.lettuce.core.api.StatefulRedisConnection.dispatch(java.util.Collection)#0",
            "io.lettuce.core.api.async.RedisAsyncCommands.evalsha(java.lang.String, "
                    + "io.lettuce.core.ScriptOutputType, java.lang.Object[], java.lang.Object[])#2",
            "io.lettuce.core.api.async.RedisAsyncCommands.evalsha(java.lang.String, "
                    + "io.lettuce.core.ScriptOutputType, java.lang.Object[], java.lang.Object[])#3",
            "io.micrometer.core.instrument.MeterRegistry.counter(java.lang.String, java.lang.String[])#1",
            "java.lang.String.<init>(byte[], java.nio.charset.Charset)#0",
            "java.lang.String.format(java.lang.String, java.lang.Object[])#1",
            "java.lang.String.formatted(java.lang.Object[])#0",
            "java.nio.file.Files.exists(java.nio.file.Path, java.nio.file.LinkOption[])#1",
            "java.nio.file.Files.isDirectory(java.nio.file.Path, java.nio.file.LinkOption[])#1",
            "java.nio.file.Path.of(java.lang.String, java.lang.String[])#1",
            "java.nio.file.Paths.get(java.lang.String, java.lang.String[])#1",
            "java.security.MessageDigest.digest(byte[])#0",
            "java.security.MessageDigest.isEqual(byte[], byte[])#0",
            "java.security.MessageDigest.isEqual(byte[], byte[])#1",
            "java.security.spec.PKCS8EncodedKeySpec.<init>(byte[])#0",
            "java.security.spec.X509EncodedKeySpec.<init>(byte[])#0",
            "java.util.Arrays.copyOfRange(byte[], int, int)#0",
            "java.util.Arrays.stream(java.lang.Object[])#0",
            "java.util.Base64$Encoder.encode(byte[], byte[])#0",
            "java.util.Base64$Encoder.encodeToString(byte[])#0",
            "java.util.Collections.max(java.util.Collection)#0",
            "java.util.Collections.min(java.util.Collection)#0",
            "java.util.Date.before(java.util.Date)#0",
            "java.util.Formatter.format(java.lang.String, java.lang.Object[])#1",
            "java.util.List.copyOf(java.util.Collection)#0",
            "java.util.Map.copyOf(java.util.Map)#0",
            "java.util.Objects.hash(java.lang.Object[])#0",
            "java.util.Set.copyOf(java.util.Collection)#0",
            "java.util.Set.removeAll(java.util.Collection)#0",
            "java.util.Set.retainAll(java.util.Collection)#0",
            "java.util.concurrent.CompletableFuture.allOf(java.util.concurrent.CompletableFuture[])#0",
            "javax.crypto.Cipher.doFinal(byte[])#0",
            "javax.crypto.Mac.doFinal(byte[])#0",
            "javax.crypto.Mac.update(byte[])#0",
            "javax.crypto.spec.GCMParameterSpec.<init>(int, byte[])#1",
            "javax.crypto.spec.SecretKeySpec.<init>(byte[], java.lang.String)#0",
            "org.assertj.core.api.AbstractStringAssert.contains(java.lang.CharSequence[])#0",
            "org.assertj.core.api.AbstractThrowableAssert.satisfies(org.assertj.core.api.ThrowingConsumer[])#0",
            "org.assertj.core.api.Assertions.assertThat(java.util.Collection)#0",
            "org.assertj.core.api.Assertions.assertThat(java.util.List)#0",
            "org.assertj.core.api.ListAssert.containsExactly(java.lang.Object[])#0",
            "org.springframework.boot.SpringApplication.run(java.lang.Class, java.lang.String[])#1",
            "org.springframework.boot.web.servlet.FilterRegistrationBean.<init>(jakarta.servlet.Filter, "
                    + "org.springframework.boot.web.servlet.ServletRegistrationBean[])#1",
            "org.springframework.boot.web.servlet.FilterRegistrationBean.addUrlPatterns(java.lang.String[])#0",
            "org.springframework.data.redis.connection.RedisScriptingCommands.scriptLoad(byte[])#0",
            "org.springframework.data.redis.core.StringRedisTemplate.execute(org.springframework.data.redis."
                    + "core.script.RedisScript, java.util.List, java.lang.Object[])#1",
            "org.springframework.data.redis.core.StringRedisTemplate.execute(org.springframework.data.redis."
                    + "core.script.RedisScript, java.util.List, java.lang.Object[])#2",
            "org.springframework.data.support.PageableExecutionUtils.getPage(java.util.List, "
                    + "org.springframework.data.domain.Pageable, java.util.function.LongSupplier)#0",
            "org.springframework.http.client.ClientHttpRequestExecution.execute(org.springframework.http."
                    + "HttpRequest, byte[])#1",
            "org.springframework.jdbc.core.JdbcOperations.queryForList(java.lang.String, java.lang.Object[])#1",
            "org.springframework.jdbc.core.JdbcTemplate.query(java.lang.String, "
                    + "org.springframework.jdbc.core.RowMapper, java.lang.Object[])#2",
            "org.springframework.jdbc.core.JdbcTemplate.queryForObject(java.lang.String, java.lang.Class, "
                    + "java.lang.Object[])#2",
            "org.springframework.jdbc.core.JdbcTemplate.update(java.lang.String, java.lang.Object[])#1",
            "org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate.query(java.lang.String, "
                    + "java.util.Map, org.springframework.jdbc.core.RowMapper)#1",
            "org.springframework.jdbc.datasource.SimpleDriverDataSource.setConnectionProperties(java.util."
                    + "Properties)#0",
            "org.springframework.security.config.annotation.web.configurers."
                    + "AuthorizeHttpRequestsConfigurer$AuthorizationManagerRequestMatcherRegistry."
                    + "dispatcherTypeMatchers(jakarta.servlet.DispatcherType[])#0",
            "org.springframework.security.config.annotation.web.configurers."
                    + "AuthorizeHttpRequestsConfigurer$AuthorizationManagerRequestMatcherRegistry."
                    + "requestMatchers(java.lang.String[])#0",
            "org.springframework.security.config.annotation.web.configurers."
                    + "AuthorizeHttpRequestsConfigurer$AuthorizationManagerRequestMatcherRegistry."
                    + "requestMatchers(org.springframework.http.HttpMethod, java.lang.String[])#1",
            "org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator.<init>(org."
                    + "springframework.security.oauth2.core.OAuth2TokenValidator[])#0",
            "org.springframework.util.Assert.notEmpty(java.util.Collection, java.lang.String)#0",
            "org.springframework.web.client.RestTemplate.exchange(java.lang.String, "
                    + "org.springframework.http.HttpMethod, org.springframework.http.HttpEntity, "
                    + "java.lang.Class, java.lang.Object[])#4",
            "org.springframework.web.client.RestTemplate.postForEntity(java.lang.String, java.lang.Object, "
                    + "java.lang.Class, java.lang.Object[])#3",
            "org.springframework.web.cors.CorsConfiguration.setAllowedHeaders(java.util.List)#0",
            "org.springframework.web.cors.CorsConfiguration.setAllowedMethods(java.util.List)#0",
            "org.springframework.web.cors.CorsConfiguration.setAllowedOrigins(java.util.List)#0",
            "org.springframework.web.servlet.config.annotation.InterceptorRegistration.addPathPatterns(java."
                    + "lang.String[])#0",
            "org.springframework.web.util.UriComponentsBuilder.queryParam(java.lang.String, java.lang.Object[])#1",
            "tools.jackson.databind.ObjectMapper.readValue(byte[], java.lang.Class)#0",
            "tools.jackson.databind.ObjectReader.readValue(tools.jackson.databind.JsonNode)#0",
            "tools.jackson.databind.JsonNode.equals(java.util.Comparator, tools.jackson.databind.JsonNode)#1",
            "tools.jackson.databind.node.ObjectNode.remove(java.util.Collection)#0");

    private static final Set<String> STATIC_MUTATION_OWNERS = Set.of("java.util.Arrays", "java.util.Collections");

    private static final Map<String, Set<String>> STATIC_HELPERS = Map.of(
            "org.springframework.util.Assert", Set.of(
                    "hasText", "hasLength", "isNull", "isTrue", "notEmpty", "notNull", "state", "isInstanceOf",
                    "isAssignable", "noNullElements", "doesNotContain"),
            "org.springframework.util.StringUtils", Set.of("hasText"),
            "io.jsonwebtoken.Jwts", Set.of("builder", "parser"),
            "com.networknt.schema.JsonSchemaFactory", Set.of("getInstance"));

    private static final String ARRAYCOPY = "java.lang.System.arraycopy";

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

    private static final Pattern SETTER = Pattern.compile("set[A-Z].*");

    private static final Set<String> OBJECT_METHODS = Set.of("equals", "hashCode", "toString");

    private static final Set<String> CLOCK_FACTORIES = Arrays.stream(Clock.class.getMethods())
            .filter(method -> Modifier.isStatic(method.getModifiers()))
            .map(Method::getName)
            .collect(Collectors.toUnmodifiableSet());

    private Effects() {
    }

    static Map<String, List<String>> reachableFrom(JavaCodeUnit root) {
        return reachableFrom(root, ROOT, unit -> false);
    }

    static Map<String, List<String>> reachableFrom(JavaCodeUnit root, String within, Predicate<JavaCodeUnit> opaque) {
        return reachableFrom(root, within, opaque, call -> false);
    }

    static Map<String, List<String>> reachableFrom(JavaCodeUnit root, String within, Predicate<JavaCodeUnit> opaque,
            Predicate<JavaAccess<?>> permitted) {
        Map<String, List<String>> effects = new LinkedHashMap<>();
        Map<Visit, List<String>> chainTo = new HashMap<>();
        Deque<Visit> pending = new ArrayDeque<>();
        Visit start = new Visit(root, List.of());
        pending.push(start);
        chainTo.put(start, List.of(name(root)));

        while (!pending.isEmpty()) {
            Visit visit = pending.pop();
            JavaCodeUnit unit = visit.unit();
            List<String> chain = chainTo.get(visit);
            collectFieldEffects(unit, within, chain, effects, permitted);
            ReceiverOrigins origins = ReceiverOrigins.of(unit, visit.seed());
            if (origins.storesIntoSharedArray()) {
                effects.putIfAbsent("array-write", chain);
            }

            for (JavaAccess<?> call : callsFrom(unit)) {
                if (permitted.test(call) || call.getTargetOwner().isAnnotation()) {
                    continue;
                }
                String owner = call.getTargetOwner().getFullName();
                if (owner.startsWith(within)) {
                    if (isLocalFunction(call)) {
                        continue;
                    }
                    List<JavaCodeUnit> callees = callees(call, within);
                    if (callees.isEmpty() && !OBJECT_METHODS.contains(call.getName())) {
                        effects.putIfAbsent("port " + call.getTargetOwner().getSimpleName() + "." + call.getName(), chain);
                    }
                    List<ReceiverOrigins.SeedSlot> seed = callees.size() == 1 ? origins.seedOf(call) : List.of();
                    for (JavaCodeUnit callee : callees) {
                        Visit next = new Visit(callee, seed);
                        if (!opaque.test(callee) && !chainTo.containsKey(next)) {
                            List<String> calleeChain = new ArrayList<>(chain);
                            calleeChain.add(callee.getOwner().getSimpleName() + "." + callee.getName());
                            chainTo.put(next, calleeChain);
                            pending.push(next);
                        }
                    }
                    continue;
                }
                libraryEffect(call, origins).ifPresent(effect -> effects.putIfAbsent(effect, chain));
            }
        }
        return effects;
    }

    private record Visit(JavaCodeUnit unit, List<ReceiverOrigins.SeedSlot> seed) {
    }

    private static Optional<String> libraryEffect(JavaAccess<?> call, ReceiverOrigins origins) {
        String owner = call.getTargetOwner().getFullName();
        String target = owner + "." + call.getName();
        if (EFFECTFUL_JDK.contains(target) || call.getName().equals("now") || isEffectfulUtility(call)) {
            return Optional.of("jdk " + target);
        }
        if (owner.startsWith("org.slf4j.")) {
            return Optional.of("log");
        }
        if (writesASharedArgument(call, origins, target)) {
            return Optional.of("mutation " + target);
        }
        if ((isPureOwner(owner) || VALUE_TYPES.contains(owner) || holdsState(call.getTargetOwner()))
                && touchesTheFileSystem(call)) {
            return Optional.of("io " + target);
        }
        ReceiverOrigins.Receiver receiver = origins.receiverOf(call);
        JavaClass ownerClass = call.getTargetOwner();
        if ((owner.equals(CIPHER) && call.getName().equals("init") && !PARAMETERIZED_INITS.contains(overload(call)))
                || KEY_GENERATION.contains(target)) {
            return Optional.of("external " + target);
        }
        if (holdsState(ownerClass)) {
            if (receiver == ReceiverOrigins.Receiver.NONE || receiver == ReceiverOrigins.Receiver.FRESH
                    || readersOf(ownerClass).contains(call.getName())) {
                return Optional.empty();
            }
            return Optional.of("mutation " + target);
        }
        if ((STATIC_MUTATION_OWNERS.contains(owner) && !STATIC_READERS.contains(call.getName()))
                || target.equals(ARRAYCOPY)) {
            boolean freshTarget = ReceiverOrigins.STATIC_MUTATOR_TARGETS.containsKey(target)
                    && origins.isFreshArgument(call, ReceiverOrigins.STATIC_MUTATOR_TARGETS.get(target));
            return freshTarget ? Optional.empty() : Optional.of("mutation " + target);
        }
        if (STATIC_HELPERS.containsKey(owner)) {
            return STATIC_HELPERS.get(owner).contains(call.getName()) && receiver == ReceiverOrigins.Receiver.NONE
                    ? Optional.empty()
                    : Optional.of("external " + target);
        }
        if (STATIC_MUTATION_OWNERS.contains(owner) || VALUE_TYPES.contains(owner)
                || FUNCTIONAL_PACKAGES.stream().anyMatch(owner::startsWith)) {
            return Optional.empty();
        }
        if (owner.startsWith(UTIL_PACKAGE)) {
            return Optional.of("external " + target);
        }
        if (isSetter(call) && receiver == ReceiverOrigins.Receiver.FRESH) {
            return Optional.empty();
        }
        if (!isPureOwner(owner) && !isPureMethod(call)) {
            return Optional.of("external " + target);
        }
        return Optional.empty();
    }

    private static boolean holdsState(JavaClass owner) {
        String name = owner.getFullName();
        boolean cursor = name.startsWith(UTIL_PACKAGE)
                ? CURSOR_CLASSES.contains(name)
                : CURSOR_TYPES.stream().anyMatch(owner::isAssignableTo);
        return cursor || STATEFUL_CLASSES.contains(name) || STATEFUL_SUPERTYPES.stream().anyMatch(owner::isAssignableTo);
    }

    private static Set<String> readersOf(JavaClass owner) {
        return Stream.concat(OBJECT_READERS.stream(), READERS.entrySet().stream()
                        .filter(entry -> owner.isAssignableTo(entry.getKey()))
                        .flatMap(entry -> entry.getValue().stream()))
                .collect(Collectors.toSet());
    }

    private static boolean writesASharedArgument(JavaAccess<?> call, ReceiverOrigins origins, String target) {
        List<JavaClass> parameters = call.getTarget() instanceof AccessTarget.CodeUnitAccessTarget accessed
                ? accessed.getRawParameterTypes()
                : List.of();
        return IntStream.range(0, parameters.size())
                .filter(index -> isWritable(parameters.get(index)) || listed(WRITTEN_OBJECT_ARGUMENTS, call, index))
                .filter(index -> !readsArgument(call, index))
                .anyMatch(index -> origins.argumentOf(call, index) == ReceiverOrigins.Receiver.SHARED);
    }

    private static boolean readsArgument(JavaAccess<?> call, int index) {
        return listed(ARGUMENT_READERS, call, index) || listed(ReceiverOrigins.ARGUMENT_KEEPERS, call, index);
    }

    private static boolean listed(Set<String> entries, JavaAccess<?> call, int index) {
        String signature = "." + overload(call) + "#" + index;
        return entries.stream()
                .filter(entry -> entry.endsWith(signature))
                .anyMatch(entry -> call.getTargetOwner()
                        .isAssignableTo(entry.substring(0, entry.length() - signature.length())));
    }

    private static boolean isWritable(JavaClass type) {
        return type.isArray() || WRITABLE_ARGUMENT_TYPES.stream().anyMatch(type::isAssignableTo)
                || WRITABLE_ARGUMENT_CLASSES.stream().anyMatch(type::isAssignableTo) || holdsState(type);
    }

    private static boolean touchesTheFileSystem(JavaAccess<?> call) {
        return call.getTarget() instanceof AccessTarget.CodeUnitAccessTarget target
                && target.getRawParameterTypes().stream()
                        .anyMatch(type -> FILE_SYSTEM_TYPES.stream().anyMatch(type::isAssignableTo));
    }

    private static boolean isSetter(JavaAccess<?> call) {
        return call instanceof JavaMethodCall
                && call.getTarget() instanceof AccessTarget.CodeUnitAccessTarget target
                && SETTER.matcher(call.getName()).matches()
                && target.getRawReturnType().getName().equals("void");
    }

    private static boolean isPureMethod(JavaAccess<?> call) {
        Set<String> admitted = PURE_METHODS.getOrDefault(call.getTargetOwner().getFullName(), Set.of());
        return admitted.contains(call.getName()) || admitted.contains(overload(call));
    }

    static String overload(JavaAccess<?> call) {
        List<String> parameters = call.getTarget() instanceof AccessTarget.CodeUnitAccessTarget target
                ? target.getRawParameterTypes().stream().map(Effects::typeName).toList()
                : List.of();
        return call.getName() + "(" + String.join(", ", parameters) + ")";
    }

    private static String typeName(JavaClass type) {
        return type.tryGetComponentType().map(component -> typeName(component) + "[]").orElse(type.getName());
    }

    private static boolean isPureOwner(String owner) {
        return PURE_PREFIXES.stream().anyMatch(pure -> pure.endsWith(".") || pure.equals("[")
                ? owner.startsWith(pure)
                : owner.equals(pure));
    }

    private static void collectFieldEffects(JavaCodeUnit unit, String within, List<String> chain,
            Map<String, List<String>> effects, Predicate<JavaAccess<?>> permitted) {
        for (JavaFieldAccess access : unit.getFieldAccesses()) {
            JavaClass fieldOwner = access.getTargetOwner();
            if (!fieldOwner.getFullName().startsWith(within) || permitted.test(access)) {
                continue;
            }
            Optional<JavaField> field = access.getTarget().resolveMember();
            if (field.map(resolved -> resolved.getModifiers().contains(JavaModifier.SYNTHETIC)).orElse(false)) {
                continue;
            }
            boolean isStatic = field.map(resolved -> resolved.getModifiers().contains(JavaModifier.STATIC)).orElse(false);
            boolean isSettled = field.map(Effects::isSettled).orElse(false);
            String member = fieldOwner.getSimpleName() + "." + access.getName();
            if (access.getAccessType() == JavaFieldAccess.AccessType.SET && !unit.isConstructor()) {
                effects.putIfAbsent("field-write " + member, chain);
            } else if (isStatic && !isSettled) {
                effects.putIfAbsent("static-field " + member, chain);
            } else if (!isStatic && !isSettled && isDeclaringState(fieldOwner)) {
                effects.putIfAbsent((isSingleton(fieldOwner) ? "bean-field " : "instance-field ") + member, chain);
            }
        }
    }

    private static List<JavaAccess<?>> callsFrom(JavaCodeUnit unit) {
        List<JavaAccess<?>> calls = new ArrayList<>();
        calls.addAll(unit.getMethodCallsFromSelf());
        calls.addAll(unit.getConstructorCallsFromSelf());
        calls.addAll(unit.getMethodReferencesFromSelf());
        calls.addAll(unit.getConstructorReferencesFromSelf());
        return calls;
    }

    private static List<JavaCodeUnit> callees(JavaAccess<?> call, String within) {
        if (!(call.getTarget() instanceof AccessTarget.CodeUnitAccessTarget target)) {
            return List.of();
        }
        List<JavaCodeUnit> found = new ArrayList<>();
        if (target.resolveMember().isEmpty() && OBJECT_METHODS.contains(target.getName())) {
            for (JavaClass implementation : target.getOwner().getAllSubclasses()) {
                implementation.getCodeUnits().stream()
                        .filter(candidate -> candidate.getName().equals(target.getName()))
                        .filter(candidate -> candidate.getRawParameterTypes().equals(target.getRawParameterTypes()))
                        .forEach(found::add);
            }
        }
        for (JavaCodeUnit member : target.resolveMember().stream().map(JavaCodeUnit.class::cast).toList()) {
            boolean isAbstract = member.getModifiers().contains(JavaModifier.ABSTRACT);
            if (!isAbstract) {
                found.add(member);
            }
            if (isOverridable(member)) {
                for (JavaClass implementation : member.getOwner().getAllSubclasses()) {
                    implementation.getCodeUnits().stream()
                            .filter(candidate -> candidate.getName().equals(member.getName()))
                            .filter(candidate -> candidate.getRawParameterTypes().equals(member.getRawParameterTypes()))
                            .filter(candidate -> !candidate.getModifiers().contains(JavaModifier.ABSTRACT))
                            .forEach(found::add);
                    inheritedBy(implementation, member, within).ifPresent(found::add);
                }
            }
        }
        return found;
    }

    private static Optional<JavaCodeUnit> inheritedBy(JavaClass implementation, JavaCodeUnit member, String within) {
        return implementation.getAllRawSuperclasses().stream()
                .filter(superclass -> superclass.getFullName().startsWith(within))
                .flatMap(superclass -> superclass.getCodeUnits().stream())
                .filter(candidate -> candidate.getName().equals(member.getName()))
                .filter(candidate -> candidate.getRawParameterTypes().equals(member.getRawParameterTypes()))
                .filter(Effects::isInheritable)
                .findFirst();
    }

    private static boolean isInheritable(JavaCodeUnit candidate) {
        return Set.of(JavaModifier.ABSTRACT, JavaModifier.PRIVATE, JavaModifier.STATIC).stream()
                .noneMatch(candidate.getModifiers()::contains);
    }

    private static boolean isOverridable(JavaCodeUnit member) {
        return !member.isConstructor()
                && Set.of(JavaModifier.FINAL, JavaModifier.PRIVATE, JavaModifier.STATIC).stream()
                        .noneMatch(member.getModifiers()::contains);
    }

    private static boolean isSettled(JavaField field) {
        return field.getModifiers().contains(JavaModifier.FINAL) && !field.isAnnotatedWith(MutableState.class);
    }

    private static boolean isLocalFunction(JavaAccess<?> call) {
        JavaClass target = call.getTargetOwner();
        return target.isInterface()
                && target.isAnnotatedWith(FunctionalInterface.class)
                && !target.getModifiers().contains(JavaModifier.PUBLIC)
                && target.getEnclosingClass().isPresent()
                && topLevel(target).equals(topLevel(call.getOriginOwner()));
    }

    private static JavaClass topLevel(JavaClass type) {
        JavaClass current = type;
        while (current.getEnclosingClass().isPresent()) {
            current = current.getEnclosingClass().get();
        }
        return current;
    }

    static boolean isDeclaringState(JavaClass owner) {
        return !owner.isRecord() && STATELESS_BY_CONTRACT.stream().noneMatch(owner::isAnnotatedWith);
    }

    static boolean isSingleton(JavaClass owner) {
        return isBean(owner) || owner.getAllSubclasses().stream().anyMatch(Effects::isBean);
    }

    private static boolean isBean(JavaClass owner) {
        return owner.isMetaAnnotatedWith("org.springframework.stereotype.Component")
                || owner.getMethodsWithReturnTypeOfSelf().stream()
                        .anyMatch(factory -> factory.isAnnotatedWith("org.springframework.context.annotation.Bean"));
    }

    private static boolean isEffectfulUtility(JavaAccess<?> call) {
        String owner = call.getTargetOwner().getFullName();
        String name = call.getName();
        boolean noArguments = call.getTarget() instanceof AccessTarget.CodeUnitAccessTarget target
                && target.getRawParameterTypes().isEmpty();
        return owner.startsWith(CONCURRENT_PACKAGE)
                || owner.equals("java.util.Random")
                || owner.startsWith("java.util.Timer")
                || (owner.equals("java.util.UUID") && name.equals("randomUUID"))
                || (owner.equals("java.util.Date") && name.equals(CONSTRUCTOR) && noArguments)
                || (owner.equals("java.time.Clock") && !CLOCK_FACTORIES.contains(name));
    }

    static String name(JavaCodeUnit unit) {
        return unit.getOwner().getFullName() + "." + unit.getName()
                + unit.getRawParameterTypes().stream().map(JavaClass::getSimpleName).toList();
    }
}
