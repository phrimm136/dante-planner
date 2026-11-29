package org.danteplanner.fixture.readresult;

import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;

import org.danteplanner.backend.shared.MutableState;
import org.danteplanner.backend.shared.failure.Option;
import org.danteplanner.backend.shared.failure.ReadResult;

public final class ReadResultFixtures {

    private ReadResultFixtures() {
    }

    @ReadResult
    public sealed interface Lookup {

        record Found(String name) implements Lookup {
        }

        record Missing() implements Lookup {
        }
    }

    public sealed interface Unmarked {

        record Found(String name) implements Unmarked {
        }

        record Missing() implements Unmarked {
        }
    }

    public static final class MarkedReader {

        private final ReadResultRepository repository;

        public MarkedReader(ReadResultRepository repository) {
            this.repository = repository;
        }

        public Lookup lookup(String name) {
            return repository.findByName(name)
                    .<Lookup>map(row -> new Lookup.Found(row.name()))
                    .orElseGet(Lookup.Missing::new);
        }
    }

    public static final class MarkedWriter {

        private final ReadResultRepository repository;

        public MarkedWriter(ReadResultRepository repository) {
            this.repository = repository;
        }

        public Lookup lookup(String name) {
            return repository.findByName(name)
                    .<Lookup>map(row -> new Lookup.Found(row.name()))
                    .orElseGet(() -> new Lookup.Found(repository.save(new ReadResultRepository.Row(name)).name()));
        }
    }

    public static final class MarkedLogger {

        private static final Logger LOG = LoggerFactory.getLogger(MarkedLogger.class);

        private final ReadResultRepository repository;

        public MarkedLogger(ReadResultRepository repository) {
            this.repository = repository;
        }

        public Lookup lookup(String name) {
            LOG.info("looking up {}", name);
            return repository.findByName(name)
                    .<Lookup>map(row -> new Lookup.Found(row.name()))
                    .orElseGet(Lookup.Missing::new);
        }
    }

    public static final class MarkedModifier {

        private final ReadResultRepository repository;

        public MarkedModifier(ReadResultRepository repository) {
            this.repository = repository;
        }

        public Lookup lookup(String name) {
            return repository.findAndTouch(name) == 0 ? new Lookup.Missing() : new Lookup.Found(name);
        }
    }

    public static final class UnmarkedReader {

        private final ReadResultRepository repository;

        public UnmarkedReader(ReadResultRepository repository) {
            this.repository = repository;
        }

        public Unmarked lookup(String name) {
            return repository.findByName(name)
                    .<Unmarked>map(row -> new Unmarked.Found(row.name()))
                    .orElseGet(Unmarked.Missing::new);
        }
    }

    public static final class MarkedJdbcReader {

        private final JdbcTemplate jdbc;

        public MarkedJdbcReader(JdbcTemplate jdbc) {
            this.jdbc = jdbc;
        }

        public Lookup lookup(String name) {
            List<String> names = jdbc.query("SELECT name FROM rows WHERE name = ?",
                    (resultSet, rowNumber) -> resultSet.getString(1), name);
            return names.isEmpty() ? new Lookup.Missing() : new Lookup.Found(names.getFirst());
        }
    }

    public static final class MarkedJdbcWriter {

        private final JdbcTemplate jdbc;

        public MarkedJdbcWriter(JdbcTemplate jdbc) {
            this.jdbc = jdbc;
        }

        public Lookup lookup(String name) {
            return jdbc.update("DELETE FROM rows WHERE name = ?", name) == 0
                    ? new Lookup.Missing()
                    : new Lookup.Found(name);
        }
    }

    public static final class OptionReader {

        private final ReadResultRepository repository;

        public OptionReader(ReadResultRepository repository) {
            this.repository = repository;
        }

        public Option<String> lookup(String name) {
            return Option.from(repository.findByName(name)).map(ReadResultRepository.Row::name);
        }
    }

    public static final class OptionWriter {

        private final ReadResultRepository repository;

        public OptionWriter(ReadResultRepository repository) {
            this.repository = repository;
        }

        public Option<String> lookup(String name) {
            return new Option.Some<>(repository.findByName(name)
                    .orElseGet(() -> repository.save(new ReadResultRepository.Row(name))).name());
        }
    }

    public static final class OptionLogger {

        private static final Logger LOG = LoggerFactory.getLogger(OptionLogger.class);

        private final ReadResultRepository repository;

        public OptionLogger(ReadResultRepository repository) {
            this.repository = repository;
        }

        public Option<String> lookup(String name) {
            LOG.info("looking up {}", name);
            return Option.from(repository.findByName(name)).map(ReadResultRepository.Row::name);
        }
    }

    public static final class QueryReader {

        private final ReadResultRepository repository;

        public QueryReader(ReadResultRepository repository) {
            this.repository = repository;
        }

        public Option<String> lookup(String name) {
            return Option.from(repository.selectNamed(name)).map(ReadResultRepository.Row::name);
        }
    }

    public static final class DefaultMethodWriter {

        private final ReadResultRepository repository;

        public DefaultMethodWriter(ReadResultRepository repository) {
            this.repository = repository;
        }

        public Option<String> lookup(String name) {
            return Option.from(repository.findOrSave(name)).map(ReadResultRepository.Row::name);
        }
    }

    public static final class ForUpdateReader {

        private final ReadResultRepository repository;

        public ForUpdateReader(ReadResultRepository repository) {
            this.repository = repository;
        }

        public Option<String> lookup(String name) {
            return Option.from(repository.findLockedByName(name)).map(ReadResultRepository.Row::name);
        }
    }

    public static final class LockAnnotatedReader {

        private final ReadResultRepository repository;

        public LockAnnotatedReader(ReadResultRepository repository) {
            this.repository = repository;
        }

        public Option<String> lookup(String name) {
            return Option.from(repository.findWithLockByName(name)).map(ReadResultRepository.Row::name);
        }
    }

    public static final class DerivedDeleter {

        private final ReadResultRepository repository;

        public DerivedDeleter(ReadResultRepository repository) {
            this.repository = repository;
        }

        public Option<String> lookup(String name) {
            return repository.deleteByName(name) == 0 ? new Option.None<>() : new Option.Some<>(name);
        }
    }

    public static final class FragmentWriter {

        private final ReadResultRepository repository;

        public FragmentWriter(ReadResultRepository repository) {
            this.repository = repository;
        }

        public Option<String> lookup(String name) {
            return Option.from(repository.findOrCreate(name)).map(ReadResultRepository.Row::name);
        }
    }

    @ReadResult
    public enum Presence {
        FOUND,
        MISSING
    }

    public enum UnmarkedPresence {
        FOUND,
        MISSING
    }

    public static final class MarkedEnumReader {

        private final ReadResultRepository repository;

        public MarkedEnumReader(ReadResultRepository repository) {
            this.repository = repository;
        }

        public Presence lookup(String name) {
            return repository.existsByName(name) ? Presence.FOUND : Presence.MISSING;
        }
    }

    public static final class MarkedEnumWriter {

        private final ReadResultRepository repository;

        public MarkedEnumWriter(ReadResultRepository repository) {
            this.repository = repository;
        }

        public Presence lookup(String name) {
            return repository.existsByName(repository.save(new ReadResultRepository.Row(name)).name())
                    ? Presence.FOUND
                    : Presence.MISSING;
        }
    }

    public static final class MarkedEnumLogger {

        private static final Logger LOG = LoggerFactory.getLogger(MarkedEnumLogger.class);

        private final ReadResultRepository repository;

        public MarkedEnumLogger(ReadResultRepository repository) {
            this.repository = repository;
        }

        public Presence lookup(String name) {
            LOG.info("looking up {}", name);
            return repository.existsByName(name) ? Presence.FOUND : Presence.MISSING;
        }
    }

    public static final class UnmarkedEnumReader {

        private final ReadResultRepository repository;

        public UnmarkedEnumReader(ReadResultRepository repository) {
            this.repository = repository;
        }

        public UnmarkedPresence lookup(String name) {
            return repository.existsByName(name) ? UnmarkedPresence.FOUND : UnmarkedPresence.MISSING;
        }
    }

    public static final class CookieReader {

        public Option<String> lookup(HttpServletRequest request, String name) {
            Cookie[] cookies = request.getCookies();
            if (cookies != null) {
                for (Cookie cookie : cookies) {
                    if (name.equals(cookie.getName())) {
                        return Option.fromNullable(cookie.getValue());
                    }
                }
            }
            return new Option.None<>();
        }
    }

    public static final class UnmarkedCookieReader {

        public Unmarked lookup(HttpServletRequest request) {
            Cookie[] cookies = request.getCookies();
            return cookies == null ? new Unmarked.Missing() : new Unmarked.Found(cookies[0].getValue());
        }
    }

    public static final class SessionOpener {

        public Option<String> lookup(HttpServletRequest request) {
            request.getSession();
            return Option.fromNullable(request.getHeader("X-Name"));
        }
    }

    public static final class ResponseWriter {

        public Option<String> lookup(HttpServletRequest request, HttpServletResponse response) {
            response.setHeader("X-Looked-Up", request.getRequestURI());
            return Option.fromNullable(request.getHeader("X-Name"));
        }
    }

    public static final class ThreadLocalReader {

        private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();

        public Option<String> lookup() {
            return Option.fromNullable(CURRENT.get());
        }
    }

    public static final class ThreadLocalWriter {

        private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();

        public Option<String> lookup() {
            Option<String> current = Option.fromNullable(CURRENT.get());
            CURRENT.set("seen");
            return current;
        }
    }

    public static final class BreakerReader {

        public Option<String> lookup(CircuitBreaker breaker) {
            return breaker.getState() == CircuitBreaker.State.CLOSED
                    ? new Option.Some<>(breaker.getName())
                    : new Option.None<>();
        }
    }

    public static final class BreakerTripper {

        public Option<String> lookup(CircuitBreaker breaker) {
            breaker.transitionToOpenState();
            return new Option.Some<>(breaker.getName());
        }
    }

    @Component
    public static final class DeclaredReader {

        @MutableState
        private final List<String> names = new ArrayList<>();

        public Option<String> lookup(String prefix) {
            return Option.from(names.stream().filter(name -> name.startsWith(prefix)).findFirst());
        }

        public void collect(String name) {
            names.add(name);
        }
    }

    @Component
    public static final class CopiedReader {

        private final List<String> names;

        public CopiedReader(List<String> names) {
            this.names = List.copyOf(names);
        }

        public Option<String> lookup(String prefix) {
            return Option.from(names.stream().filter(name -> name.startsWith(prefix)).findFirst());
        }
    }
}
