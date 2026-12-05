package org.danteplanner.fixture.pureowner;

import java.io.IOException;
import java.io.StringWriter;
import java.io.Writer;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.security.DigestException;
import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.MessageDigest;
import java.time.DayOfWeek;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.BitSet;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Enumeration;
import java.util.Formatter;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.ListIterator;
import java.util.Locale;
import java.util.Map;
import java.util.SequencedMap;
import java.util.Spliterator;
import java.util.Set;
import java.util.StringJoiner;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

import org.springframework.beans.TypeMismatchException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.redis.connection.RedisPassword;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.http.HttpStatus;
import org.springframework.security.web.util.matcher.IpAddressMatcher;
import org.springframework.util.StringUtils;
import org.springframework.web.ErrorResponseException;

import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtBuilder;
import io.jsonwebtoken.Jwts;
import io.lettuce.core.RedisURI;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import org.jsoup.Jsoup;
import org.jsoup.safety.Safelist;
import tools.jackson.core.JsonGenerator;
import tools.jackson.core.JsonPointer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

public final class PureOwnerFixtures {

    private PureOwnerFixtures() {
    }

    public sealed interface Built {

        record Value(Object value) implements Built {
        }

        record Missing() implements Built {
        }
    }

    @Retention(RetentionPolicy.RUNTIME)
    public @interface Labelled {

        String value();
    }

    public static final class MessageReader {

        public Built decide(IOException failure) {
            return failure.getMessage() == null ? new Built.Missing() : new Built.Value(failure.getMessage());
        }
    }

    public static final class UriReader {

        public Built decide(String candidate) {
            URI uri = URI.create(candidate);
            return uri.getScheme() == null ? new Built.Missing() : new Built.Value(uri.getHost() + uri.getPort());
        }
    }

    public static final class TextChecker {

        public Built decide(String text) {
            return StringUtils.hasText(text) ? new Built.Value(text) : new Built.Missing();
        }
    }

    public static final class RangeMatcher {

        public Built decide(String range, String address) {
            return new IpAddressMatcher(range).matches(address) ? new Built.Value(address) : new Built.Missing();
        }
    }

    public static final class RequestRangeMatcher {

        public Built decide(HttpServletRequest request) {
            return new IpAddressMatcher("10.0.0.0/8").matches(request) ? new Built.Value("") : new Built.Missing();
        }
    }

    public static final class HtmlCleaner {

        public Built decide(String html) {
            return new Built.Value(Jsoup.clean(html, Safelist.none()));
        }
    }

    public static final class HtmlFetcher {

        public Built decide(String url) {
            return new Built.Value(Jsoup.connect(url));
        }
    }

    public static final class RedisUriBuilder {

        public Built decide(String host, int port, String password) {
            RedisURI.Builder uri = RedisURI.builder().withHost(host).withPort(port).withTimeout(Duration.ZERO);
            if (!password.isEmpty()) {
                uri.withPassword(password.toCharArray());
            }
            return new Built.Value(uri.build());
        }
    }

    public static final class RedisConfigurationCreator {

        public Built decide(String host, int port) {
            return new Built.Value(new RedisStandaloneConfiguration(host, port));
        }
    }

    public static final class RedisConfigurationBuilder {

        public Built decide(String host, int port, String password) {
            RedisStandaloneConfiguration configuration = new RedisStandaloneConfiguration(host, port);
            configuration.setPassword(RedisPassword.of(password));
            return new Built.Value(configuration);
        }
    }

    public static final class PoolConfigurer {

        public Built decide(HikariConfig config) {
            config.setPoolName("pool");
            config.setPassword("secret");
            return new Built.Value(config);
        }
    }

    public static final class PropertiesReader {

        public Built decide(DataSourceProperties properties) {
            return new Built.Value(properties.getUrl() + properties.getUsername() + properties.getPassword());
        }
    }

    public static final class PoolConfigCreator {

        public Built decide() {
            return new Built.Value(new HikariConfig());
        }
    }

    public static final class PoolOpener {

        public Built decide(HikariConfig config) {
            return new Built.Value(new HikariDataSource(config));
        }
    }

    public static final class CookieCreator {

        public Built decide(String name, String value) {
            return new Built.Value(new Cookie(name, value));
        }
    }

    public static final class CookieBuilder {

        public Built decide(String name, String value, String domain) {
            Cookie cookie = new Cookie(name, value);
            cookie.setDomain(domain);
            return new Built.Value(cookie);
        }
    }

    public static final class PageBuilder {

        public Built decide(int page, int size) {
            if (page < 0) {
                TypeMismatchException mismatch = new TypeMismatchException(page, int.class);
                mismatch.initPropertyName("page");
                throw mismatch;
            }
            return new Built.Value(PageRequest.of(page, size));
        }
    }

    public static final class LocalListBuilder {

        public Built decide(String name) {
            List<String> names = new ArrayList<>();
            names.add(name);
            return names.isEmpty() ? new Built.Missing() : new Built.Value(names.getFirst());
        }
    }

    public static final class HandedListFiller {

        public Built decide(List<String> given, String name) {
            given.add(name);
            return new Built.Missing();
        }
    }

    public static final class HandedTextAppender {

        public Built decide(StringBuilder given, String word) {
            given.append(word);
            return new Built.Missing();
        }
    }

    public static final class LocalTextJoiner {

        public Built decide(String first, String second) {
            StringBuilder text = new StringBuilder();
            text.append(first);
            text.append(second);
            return new Built.Value(text.toString());
        }
    }

    public static final class LocalArrayFiller {

        public Built decide(int count) {
            int[] counts = new int[3];
            counts[0] = count;
            return new Built.Value(counts[0]);
        }
    }

    public static final class HandedArrayWriter {

        public Built decide(int[] given) {
            given[0] = 1;
            return new Built.Missing();
        }
    }

    public static final class FieldListAdder {

        private List<String> names = List.of();

        public Built decide(String name) {
            List<String> local = new ArrayList<>();
            names = local;
            local.add(name);
            return new Built.Missing();
        }
    }

    public static final class PassedListAdder {

        public Built decide(String name) {
            List<String> local = new ArrayList<>();
            List<String> view = Collections.unmodifiableList(local);
            local.add(name);
            return view.isEmpty() ? new Built.Missing() : new Built.Value(name);
        }
    }

    public static final class LambdaListFiller {

        public Built decide(List<String> words) {
            List<String> kept = new ArrayList<>();
            words.forEach(word -> kept.add(word));
            return kept.isEmpty() ? new Built.Missing() : new Built.Value(kept.getFirst());
        }
    }

    public static final class BranchedListBuilder {

        public Built decide(List<String> words, int width) {
            List<String> kept = width > 0 ? new ArrayList<>() : new LinkedList<>();
            for (String word : words) {
                if (!word.isEmpty()) {
                    kept.add(word);
                }
            }
            return kept.isEmpty() ? new Built.Missing() : new Built.Value(kept.getFirst());
        }
    }

    public static final class MergedListAdder {

        public Built decide(List<String> given, int width, String name) {
            List<String> target = width > 0 ? new ArrayList<>() : given;
            target.add(name);
            return target.isEmpty() ? new Built.Missing() : new Built.Value(target.getFirst());
        }
    }

    public static final class WrappedListBuilder {

        public Built decide(String name) {
            List<String> names = new ArrayList<>();
            names.add(name);
            return new Built.Value(names);
        }
    }

    public static final class VarargsFormatter {

        public Built decide(String first, String second) {
            return new Built.Value("%s-%s".formatted(first, second));
        }
    }

    public static final class BoundReferenceFiller {

        public Built decide(List<String> given, List<String> words) {
            words.forEach(given::add);
            return new Built.Missing();
        }
    }

    public static final class LocalReferenceFiller {

        public Built decide(List<String> words) {
            List<String> kept = new ArrayList<>();
            words.forEach(kept::add);
            return kept.isEmpty() ? new Built.Missing() : new Built.Value(kept.getFirst());
        }
    }

    public static final class UnboundReferenceCollector {

        public Built decide(String text) {
            return new Built.Value(text.codePoints()
                    .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append)
                    .toString());
        }
    }

    public static final class HandedListSorter {

        public Built decide(List<String> given) {
            Collections.sort(given);
            return new Built.Missing();
        }
    }

    public static final class LocalListSorter {

        public Built decide(List<String> words) {
            List<String> sorted = new ArrayList<>();
            sorted.addAll(words);
            Collections.sort(sorted);
            return sorted.isEmpty() ? new Built.Missing() : new Built.Value(sorted.getFirst());
        }
    }

    public static final class HandedArrayCopier {

        public Built decide(int[] source, int[] given) {
            System.arraycopy(source, 0, given, 0, source.length);
            return new Built.Missing();
        }
    }

    public static final class EnumSetFiller {

        public Built decide(DayOfWeek day) {
            Set<DayOfWeek> days = EnumSet.noneOf(DayOfWeek.class);
            days.add(day);
            return days.isEmpty() ? new Built.Missing() : new Built.Value(days);
        }
    }

    public static final class CollectedSetNarrower {

        public Built decide(List<String> words, Set<String> allowed) {
            Set<String> kept = words.stream().collect(Collectors.toCollection(LinkedHashSet::new));
            kept.retainAll(allowed);
            return new Built.Value(kept);
        }
    }

    public static final class BackedSetWalker {

        public Built decide(Throwable failure) {
            Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
            Throwable link = failure;
            while (link != null && seen.add(link)) {
                link = link.getCause();
            }
            return new Built.Value(seen.size());
        }
    }

    public static final class SubListAdder {

        public Built decide(List<String> given, String name) {
            List<String> head = given.subList(0, 1);
            head.add(name);
            return new Built.Missing();
        }
    }

    public static final class LoopAllocator {

        public Built decide(List<String> words) {
            int total = 0;
            for (String word : words) {
                List<String> batch = new ArrayList<>();
                batch.add(word);
                total += sizeOf(batch);
            }
            return new Built.Value(total);
        }

        private static int sizeOf(List<String> names) {
            return names.size();
        }
    }

    public static final class LoopHandedOffAdder {

        public Built decide(List<String> words) {
            List<String> kept = new ArrayList<>();
            int total = 0;
            for (String word : words) {
                kept.add(word);
                total += Collections.unmodifiableList(kept).size();
            }
            return new Built.Value(total);
        }
    }

    public static final class HandedLambdaFiller {

        public Built decide(List<String> given, List<String> words) {
            words.forEach(word -> given.add(word));
            return new Built.Missing();
        }
    }

    public static final class StoredLambdaFiller {

        public Built decide(List<String> words) {
            List<String> kept = new ArrayList<>();
            Consumer<String> sink = word -> kept.add(word);
            words.forEach(hold(sink));
            return new Built.Value(kept.size());
        }

        private static Consumer<String> hold(Consumer<String> sink) {
            return sink;
        }
    }

    public static final class SortedThenAdded {

        public Built decide(List<String> words, String name) {
            List<String> sorted = new ArrayList<>(words);
            Collections.sort(sorted);
            sorted.add(name);
            return new Built.Value(sorted);
        }
    }

    public static final class HandedListsClearer {

        public Built decide(List<List<String>> given) {
            given.forEach(List::clear);
            return new Built.Missing();
        }
    }

    public static final class HandedArraysSorter {

        public Built decide(List<int[]> given) {
            given.forEach(Arrays::sort);
            return new Built.Missing();
        }
    }

    public static final class HandedCodePointAppender {

        public Built decide(StringBuilder given, int codePoint) {
            given.appendCodePoint(codePoint);
            return new Built.Missing();
        }
    }

    public static final class HandedMapPrepender {

        public Built decide(SequencedMap<String, String> given, String key) {
            given.putFirst(key, key);
            return new Built.Missing();
        }
    }

    public static final class HandedJoinerAdder {

        public Built decide(StringJoiner given, String word) {
            given.add(word);
            return new Built.Missing();
        }
    }

    public static final class HandedBitSetter {

        public Built decide(BitSet given, int bit) {
            given.set(bit);
            return new Built.Missing();
        }
    }

    public static final class HandedListReplacer {

        public Built decide(List<String> given, String from, String to) {
            Collections.replaceAll(given, from, to);
            return new Built.Missing();
        }
    }

    public static final class HandedArrayFiller {

        public Built decide(List<String> words, String[] given) {
            List<String> local = new ArrayList<>(words);
            local.toArray(given);
            return new Built.Missing();
        }
    }

    public static final class LocalArrayCopier {

        public Built decide(List<String> words) {
            String[] names = new String[words.size()];
            new ArrayList<>(words).toArray(names);
            return new Built.Value(names.length);
        }
    }

    public static final class HandedIteratorAdvancer {

        public Built decide(Iterator<String> given) {
            return given.hasNext() ? new Built.Value(given.next()) : new Built.Missing();
        }
    }

    public static final class LoopReader {

        public Built decide(List<String> words) {
            int total = 0;
            for (String word : words) {
                total += word.length();
            }
            return new Built.Value(total);
        }
    }

    public static final class StoredReferenceCollector {

        public Built decide(List<String> words, List<String> given) {
            BiConsumer<List<String>, String> add = List::add;
            List<String> collected = words.stream().collect(ArrayList::new, add, List::addAll);
            add.accept(given, "x");
            return new Built.Value(collected.size());
        }
    }

    public static final class HandedIteratorRemover {

        public Built decide(List<String> given) {
            Iterator<String> names = given.iterator();
            while (names.hasNext()) {
                if (names.next().isEmpty()) {
                    names.remove();
                }
            }
            return new Built.Missing();
        }
    }

    public static final class LocalIteratorRemover {

        public Built decide(List<String> given) {
            List<String> local = new ArrayList<>(given);
            Iterator<String> names = local.iterator();
            while (names.hasNext()) {
                if (names.next().isEmpty()) {
                    names.remove();
                }
            }
            return new Built.Value(local.size());
        }
    }

    public static final class HandedListIteratorSetter {

        public Built decide(List<String> given) {
            ListIterator<String> names = given.listIterator();
            while (names.hasNext()) {
                names.set(names.next().trim());
            }
            return new Built.Missing();
        }
    }

    public static final class HandedSpliteratorAdvancer {

        public Built decide(Spliterator<String> given) {
            return given.tryAdvance(word -> { }) ? new Built.Value(given.estimateSize()) : new Built.Missing();
        }
    }

    public static final class HandedEnumerationReader {

        public Built decide(Enumeration<String> given) {
            return given.hasMoreElements() ? new Built.Value(given.nextElement()) : new Built.Missing();
        }
    }

    public static final class CollectionsListDrainer {

        public Built decide(Enumeration<String> given) {
            return new Built.Value(Collections.list(given));
        }
    }

    public static final class UnlistedTypeFormatter {

        public Built decide(String word) {
            return new Built.Value(new Formatter().format("%s", word).toString());
        }
    }

    public static final class UuidPrinter {

        public Built decide(UUID given) {
            return new Built.Value(given.toString());
        }
    }

    public static final class DefaultLocaleSetter {

        public Built decide(Locale given) {
            Locale.setDefault(given);
            return new Built.Missing();
        }
    }

    public static final class DefaultLocaleReader {

        public Built decide() {
            return new Built.Value(Locale.getDefault().getLanguage());
        }
    }

    public static final class HandedArrayEncoder {

        public Built decide(byte[] source, byte[] given) {
            return new Built.Value(Base64.getEncoder().encode(source, given));
        }
    }

    public static final class HandedBuilderReplacer {

        public Built decide(String text, StringBuilder given) {
            Matcher matcher = Pattern.compile("a").matcher(text);
            while (matcher.find()) {
                matcher.appendReplacement(given, "b");
            }
            return new Built.Missing();
        }
    }

    public static final class LocalBuilderReplacer {

        public Built decide(String text) {
            StringBuilder replaced = new StringBuilder();
            Matcher matcher = Pattern.compile("a").matcher(text);
            while (matcher.find()) {
                matcher.appendReplacement(replaced, "b");
            }
            matcher.appendTail(replaced);
            return new Built.Value(replaced.toString());
        }
    }

    public static final class HandedCharsCopier {

        public Built decide(String text, char[] given) {
            text.getChars(0, text.length(), given, 0);
            return new Built.Missing();
        }
    }

    public static final class HandedDigestOutput {

        public Built decide(MessageDigest digest, byte[] given) {
            try {
                return new Built.Value(digest.digest(given, 0, given.length));
            } catch (DigestException e) {
                return new Built.Missing();
            }
        }
    }

    public static final class HandedBufferEncoder {

        public Built decide(ByteBuffer given) {
            return new Built.Value(Base64.getEncoder().encode(given));
        }
    }

    public static final class HandedWriterSerializer {

        public Built decide(ObjectMapper mapper, Writer given, Object body) {
            mapper.writeValue(given, body);
            return new Built.Missing();
        }
    }

    public static final class LocalWriterSerializer {

        public Built decide(ObjectMapper mapper, Object body) {
            StringWriter written = new StringWriter();
            mapper.writeValue(written, body);
            return new Built.Value(written.toString());
        }
    }

    public static final class PathSerializer {

        public Built decide(ObjectMapper mapper, Path path, Object body) {
            mapper.writeValue(path, body);
            return new Built.Missing();
        }
    }

    public static final class HandedNodePutter {

        public Built decide(ObjectNode given) {
            given.put("name", "value");
            return new Built.Missing();
        }
    }

    public static final class CopiedChildEditor {

        public Built decide(ObjectNode given) {
            ObjectNode copy = given.deepCopy();
            rename(copy.path("child"));
            return new Built.Value(copy);
        }

        private static void rename(JsonNode child) {
            if (child.isObject()) {
                ((ObjectNode) child).put("id", "renamed");
            }
        }
    }

    public static final class HandedChildEditor {

        public Built decide(ObjectNode given) {
            rename(given.path("child"));
            return new Built.Missing();
        }

        private static void rename(JsonNode child) {
            if (child.isObject()) {
                ((ObjectNode) child).put("id", "renamed");
            }
        }
    }

    public static final class FreshTokenBuilder {

        public Built decide(String subject) {
            return new Built.Value(Jwts.builder().subject(subject).claim("kind", "fixture").compact());
        }
    }

    public static final class HandedBuilderMutator {

        public Built decide(JwtBuilder given, String subject) {
            given.subject(subject);
            return new Built.Missing();
        }
    }

    public static final class UnlistedLibraryCaller {

        public Built decide(String pointer) {
            return new Built.Value(JsonPointer.compile(pointer));
        }
    }

    public static final class JsonMapperSerializer {

        public Built decide(JsonMapper mapper, Object body) {
            StringWriter written = new StringWriter();
            mapper.writeValue(written, body);
            return new Built.Value(written.toString());
        }
    }

    public static final class ClaimsReader {

        public Built decide(Claims given) {
            return given.containsKey("sub") ? new Built.Value(given.getSubject()) : new Built.Missing();
        }
    }

    public static final class CopiedChildLambdaEditor {

        public Built decide(ObjectNode given) {
            ObjectNode copy = given.deepCopy();
            edit(copy.path("child"), child -> ((ObjectNode) child).put("id", "renamed"));
            return new Built.Value(copy);
        }

        private static void edit(JsonNode node, Consumer<JsonNode> change) {
            if (node.isObject()) {
                change.accept(node);
            }
        }
    }

    public static final class HandedChildLambdaEditor {

        public Built decide(ObjectNode given) {
            edit(given.path("child"), child -> ((ObjectNode) child).put("id", "renamed"));
            return new Built.Missing();
        }

        private static void edit(JsonNode node, Consumer<JsonNode> change) {
            if (node.isObject()) {
                change.accept(node);
            }
        }
    }

    public static final class CopiedChildrenStreamer {

        public Built decide(ObjectNode given) {
            ObjectNode copy = given.deepCopy();
            StreamSupport.stream(copy.path("children").spliterator(), false)
                    .filter(JsonNode::isObject)
                    .forEach(child -> ((ObjectNode) child).put("seen", true));
            return new Built.Value(copy);
        }
    }

    public static final class HandedChildrenStreamer {

        public Built decide(ObjectNode given) {
            StreamSupport.stream(given.path("children").spliterator(), false)
                    .filter(JsonNode::isObject)
                    .forEach(child -> ((ObjectNode) child).put("seen", true));
            return new Built.Missing();
        }
    }

    public static final class FilledProblem extends ErrorResponseException {

        public FilledProblem(String detail) {
            super(HttpStatus.BAD_REQUEST);
            getBody().setDetail(detail);
        }
    }

    public static final class LeakingProblem extends ErrorResponseException {

        public LeakingProblem(String detail) {
            super(HttpStatus.BAD_REQUEST);
            List<Object> leaked = List.of(this);
            getBody().setDetail(detail + leaked.size());
        }
    }

    public static final class FilledProblemBuilder {

        public Built decide(String detail) {
            return new Built.Value(new FilledProblem(detail));
        }
    }

    public static final class LeakingProblemBuilder {

        public Built decide(String detail) {
            return new Built.Value(new LeakingProblem(detail));
        }
    }

    public static final class RotatingHandOff {

        public Built decide(String word) {
            List<String> first = new ArrayList<>();
            List<String> second = new ArrayList<>();
            List<String> third = new ArrayList<>();
            List<String> fourth = new ArrayList<>();
            List<String> fifth = new ArrayList<>();
            List<String> sixth = new ArrayList<>();
            List<String> view = rotate(first, second, third, fourth, fifth, sixth, word.length());
            fourth.add(word);
            return new Built.Value(view.size());
        }

        private static List<String> rotate(List<String> first, List<String> second, List<String> third,
                List<String> fourth, List<String> fifth, List<String> sixth, int turns) {
            if (turns == 0) {
                return Collections.unmodifiableList(sixth);
            }
            return rotate(second, third, fourth, fifth, sixth, first, turns - 1);
        }
    }

    public static final class ShallowCopyElementEditor {

        public Built decide(Map<String, List<String>> given) {
            new HashMap<>(given).get("a").add("b");
            return new Built.Missing();
        }
    }

    public static final class StoredHandedElementEditor {

        public Built decide(List<List<String>> given) {
            List<List<String>> local = new ArrayList<>();
            local.add(given.get(0));
            local.get(0).add("x");
            return new Built.Missing();
        }
    }

    public record Box(List<String> items) {
    }

    public static final class RecordFieldEditor {

        public Built decide(List<String> given) {
            new Box(given).items().add("x");
            return new Built.Missing();
        }
    }

    public static final class HandedObjectUpdater {

        public Built decide(ObjectMapper mapper, Object given, Object overrides) {
            return new Built.Value(mapper.updateValue(given, overrides));
        }
    }

    public static final class HandedGeneratorWriter {

        public Built decide(ObjectMapper mapper, JsonGenerator given, Object body) {
            mapper.writeValue(given, body);
            return new Built.Missing();
        }
    }

    public static final class HandedDigestUpdater {

        public Built decide(MessageDigest given) {
            given.update((byte) 1);
            return new Built.Missing();
        }
    }

    public static final class HandedCipherInitializer {

        public Built decide(Cipher given, Key key, byte[] iv) {
            try {
                given.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
                return new Built.Missing();
            } catch (GeneralSecurityException e) {
                return new Built.Missing();
            }
        }
    }

    public static final class ViewStoredElementEditor {

        public Built decide(List<List<String>> given) {
            List<List<String>> local = new ArrayList<>();
            local.subList(0, 0).add(given.get(0));
            local.get(0).add("x");
            return new Built.Missing();
        }
    }

    public static final class ListIteratorStoredElementEditor {

        public Built decide(List<List<String>> given) {
            List<List<String>> local = new ArrayList<>();
            local.listIterator().add(given.get(0));
            local.get(0).add("x");
            return new Built.Missing();
        }
    }

    public static final class EntryStoredElementEditor {

        public Built decide(List<String> given) {
            Map<String, List<String>> local = new HashMap<>();
            local.put("a", new ArrayList<>());
            for (Map.Entry<String, List<String>> entry : local.entrySet()) {
                entry.setValue(given);
            }
            local.get("a").add("x");
            return new Built.Missing();
        }
    }

    public static final class EntrySetChoice {

        public Built decide(Map<String, List<String>> handed, List<String> given, int pick) {
            Map<String, List<String>> local = new HashMap<>();
            local.put("a", new ArrayList<>());
            Set<Map.Entry<String, List<String>>> entries = pick > 0 ? local.entrySet() : handed.entrySet();
            for (Map.Entry<String, List<String>> entry : entries) {
                entry.setValue(given);
            }
            local.get("a").add("x");
            return new Built.Missing();
        }
    }

    public static final class ComputedHandedElementEditor {

        public Built decide(Map<String, List<String>> given) {
            Map<String, List<String>> local = new HashMap<>();
            local.computeIfAbsent("a", key -> given.get(key));
            local.get("a").add("x");
            return new Built.Missing();
        }
    }

    public static final class StaticAddedElementEditor {

        public Built decide(List<List<String>> given) {
            List<List<String>> local = new ArrayList<>();
            Collections.addAll(local, given.get(0));
            local.get(0).add("x");
            return new Built.Missing();
        }
    }

    public static final class PutLocalElementEditor {

        public Built decide(String word) {
            Map<String, List<String>> local = new HashMap<>();
            local.put("a", new ArrayList<>());
            local.get("a").add(word);
            return new Built.Value(local.size());
        }
    }

    public static final class HandedDefaultEditor {

        public Built decide(List<String> given) {
            Map<String, List<String>> local = new HashMap<>();
            local.getOrDefault("a", given).add("x");
            return new Built.Missing();
        }
    }

    public static final class EarlyLambdaElementEditor {

        public Built decide(List<List<String>> given) {
            Consumer<List<String>> touch = element -> element.add("x");
            List<List<String>> local = new ArrayList<>();
            local.add(given.get(0));
            local.forEach(touch);
            return new Built.Missing();
        }
    }

    public static final class InlineLambdaElementEditor {

        public Built decide(String word) {
            List<List<String>> local = new ArrayList<>();
            local.add(new ArrayList<>());
            local.forEach(element -> element.add(word));
            return new Built.Value(local.size());
        }
    }

    public static final class LocalDefaultEditor {

        public Built decide(String word) {
            Map<String, List<String>> local = new HashMap<>();
            local.getOrDefault("a", new ArrayList<>()).add(word);
            return new Built.Value(local.size());
        }
    }

    public static final class HandedCookieConfigurer {

        public Built decide(Cookie given, String domain) {
            given.setDomain(domain);
            return new Built.Missing();
        }
    }

    public static final class LabelReader {

        public Built decide(Class<?> type) {
            Labelled label = type.getAnnotation(Labelled.class);
            return label == null ? new Built.Missing() : new Built.Value(label.value());
        }
    }
}
