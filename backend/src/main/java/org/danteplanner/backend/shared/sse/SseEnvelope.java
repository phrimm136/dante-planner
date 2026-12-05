package org.danteplanner.backend.shared.sse;

import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import org.danteplanner.backend.shared.failure.Option;
import org.danteplanner.backend.shared.security.Viewer;
import org.jspecify.annotations.Nullable;

import org.danteplanner.backend.shared.entity.SseEventType;

public sealed interface SseEnvelope {

    @JsonValue
    default Wire wire() {
        return Wire.of(this);
    }

    default WireType wireType() {
        return switch (this) {
            case UserEvent event -> new WireType.Client(event.type());
            case CommentEvent event -> new WireType.Client(event.type());
            case Broadcast broadcast -> new WireType.Client(broadcast.type());
            case AccountSuspended suspended -> new WireType.Client(suspended.type());
            case SettingsInvalidation invalidation -> new WireType.Server(ServerEventType.SETTINGS_INVALIDATED);
            case SessionEnded ended -> new WireType.Server(ServerEventType.SESSION_ENDED);
        };
    }

    record UserEvent(Long userId, SseEventType type, String entityId, Object payload)
            implements SseEnvelope {
    }

    record SettingsInvalidation(Long userId) implements SseEnvelope {
    }

    record CommentEvent(UUID plannerId, SseEventType type, String entityId, UserExclusion exclusion, Object payload)
            implements SseEnvelope {
    }

    record Broadcast(UserExclusion exclusion, SseEventType type, Object payload) implements SseEnvelope {
    }

    record AccountSuspended(Long userId, Object payload) implements SseEnvelope {

        public SseEventType type() {
            return SseEventType.ACCOUNT_SUSPENDED;
        }
    }

    record SessionEnded(Long userId, Scope scope) implements SseEnvelope {
    }

    sealed interface WireType {

        record Client(SseEventType type) implements WireType {
        }

        record Server(ServerEventType type) implements WireType {
        }

        @JsonValue
        default String value() {
            return switch (this) {
                case Client client -> client.type().getValue();
                case Server server -> server.type().getValue();
            };
        }

        @JsonCreator
        static WireType parse(String value) {
            return switch (SseEventType.lookup(value)) {
                case SseEventType.Lookup.Known known -> new Client(known.type());
                case SseEventType.Lookup.Unknown unknown -> Option.fromNullable(ServerEventType.byValue().get(value))
                        .<WireType>map(Server::new)
                        .orElseThrow(() -> new IllegalArgumentException("unknown SSE envelope type " + value));
            };
        }
    }

    sealed interface Scope {

        default boolean covers(UUID deviceId) {
            return switch (this) {
                case Device device -> device.deviceId().equals(deviceId);
                case EveryDevice everyDevice -> true;
            };
        }

        record Device(UUID deviceId) implements Scope {
        }

        record EveryDevice() implements Scope {
        }
    }

    sealed interface UserExclusion {

        default String describe() {
            return switch (this) {
                case None none -> "null";
                case User user -> user.userId().toString();
            };
        }

        record None() implements UserExclusion {
        }

        record User(Long userId) implements UserExclusion {
        }

        default boolean excludes(Viewer viewer) {
            return switch (this) {
                case None none -> false;
                case User user -> viewer.is(user.userId());
            };
        }

        default boolean excludes(Long userId) {
            return switch (this) {
                case None none -> false;
                case User user -> user.userId().equals(userId);
            };
        }
    }

    record Wire(
            WireType type,
            @Nullable Long userId,
            @Nullable String plannerId,
            @Nullable String entityId,
            @Nullable Long excludeUserId,
            @Nullable Object payload,
            @Nullable String deviceId
    ) {

        static Wire of(SseEnvelope envelope) {
            WireType type = envelope.wireType();
            return switch (envelope) {
                case UserEvent event -> new Wire(type, event.userId(), null, event.entityId(),
                        null, event.payload(), null);
                case SettingsInvalidation invalidation ->
                        new Wire(type, invalidation.userId(), null, null, null, null, null);
                case CommentEvent event -> new Wire(type, null, event.plannerId().toString(),
                        event.entityId(), excludedUser(event.exclusion()), event.payload(), null);
                case Broadcast broadcast -> new Wire(type, null, null, null,
                        excludedUser(broadcast.exclusion()), broadcast.payload(), null);
                case AccountSuspended suspended ->
                        new Wire(type, suspended.userId(), null, null, null, suspended.payload(), null);
                case SessionEnded ended ->
                        new Wire(type, ended.userId(), null, null, null, null, scopedDevice(ended.scope()));
            };
        }

        public SseEnvelope on(SseChannel channel) {
            return switch (channel) {
                case COMMENT -> new CommentEvent(UUID.fromString(required(plannerId, "plannerId")), clientType(),
                        required(entityId, "entityId"), userExclusion(),
                        required(payload, "payload"));
                case BROADCAST -> new Broadcast(userExclusion(), clientType(), required(payload, "payload"));
                case USER -> switch (type) {
                    case WireType.Server server -> switch (server.type()) {
                        case SETTINGS_INVALIDATED -> new SettingsInvalidation(required(userId, "userId"));
                        case SESSION_ENDED -> new SessionEnded(required(userId, "userId"), scope());
                    };
                    case WireType.Client client -> switch (client.type().userDelivery()) {
                        case SUSPENSION_NOTICE ->
                                new AccountSuspended(required(userId, "userId"), required(payload, "payload"));
                        case EMITTERS -> new UserEvent(required(userId, "userId"), client.type(),
                                required(entityId, "entityId"), required(payload, "payload"));
                    };
                };
            };
        }

        private SseEventType clientType() {
            return switch (type) {
                case WireType.Client client -> client.type();
                case WireType.Server server -> throw new IllegalArgumentException(
                        type.value() + " is a server-only type and names no channel but the user one");
            };
        }

        private static @Nullable Long excludedUser(UserExclusion exclusion) {
            return switch (exclusion) {
                case UserExclusion.None none -> null;
                case UserExclusion.User user -> user.userId();
            };
        }

        private static @Nullable String scopedDevice(Scope scope) {
            return switch (scope) {
                case Scope.Device device -> device.deviceId().toString();
                case Scope.EveryDevice everyDevice -> null;
            };
        }

        private Scope scope() {
            return deviceId == null ? new Scope.EveryDevice() : new Scope.Device(UUID.fromString(deviceId));
        }

        private UserExclusion userExclusion() {
            return excludeUserId == null ? new UserExclusion.None() : new UserExclusion.User(excludeUserId);
        }

        private <T> T required(@Nullable T slot, String name) {
            if (slot == null) {
                throw new IllegalArgumentException(type.value() + " envelope on its channel carries no " + name);
            }
            return slot;
        }
    }
}
