package org.danteplanner.backend.architecture;

import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

import com.tngtech.archunit.core.domain.AccessTarget;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaMethodCall;

import org.danteplanner.backend.architecture.LibraryTypes.LibraryType;
import org.danteplanner.backend.architecture.LibraryTypes.Overload;
import org.danteplanner.backend.architecture.Origins.Receiver;
import org.danteplanner.backend.shared.failure.Option;

final class LibraryEffects {

    private static final Pattern SETTER = Pattern.compile("set[A-Z].*");

    private LibraryEffects() {
    }

    static Option<String> of(JavaAccess<?> call, ReceiverOrigins origins) {
        Overload overload = Overload.of(call);
        String target = overload.member();
        if (LibraryTypes.isEffectful(overload)) {
            return new Option.Some<>("jdk " + target);
        }
        if (LibraryTypes.logs(overload)) {
            return new Option.Some<>("log");
        }
        if (writesASharedArgument(call, overload, origins)) {
            return new Option.Some<>("mutation " + target);
        }
        Receiver receiver = origins.receiverOf(call);
        Option<Integer> written = LibraryTypes.writtenArgument(overload);
        return switch (LibraryTypes.of(LibraryTypes.judgedOwner(call))) {
            case LibraryType.Stateful stateful -> touchesTheFileSystem(call) ? new Option.Some<>("io " + target)
                    : LibraryTypes.drawsRandomness(overload) ? new Option.Some<>("external " + target)
                    : receiver == Receiver.NONE || receiver == Receiver.FRESH
                            || stateful.readers().contains(overload.name())
                            ? new Option.None<>()
                            : new Option.Some<>("mutation " + target);
            case LibraryType.Value value -> touchesTheFileSystem(call)
                    ? new Option.Some<>("io " + target)
                    : new Option.None<>();
            case LibraryType.StaticMutator mutator -> mutator.readers().contains(overload.name())
                    ? new Option.None<>()
                    : staticWrite(call, target, written, origins);
            case LibraryType.StaticHelper helper -> helper.readers().contains(overload.name())
                    && receiver == Receiver.NONE
                    ? new Option.None<>()
                    : new Option.Some<>("external " + target);
            case LibraryType.UnlistedUtility utility -> new Option.Some<>("external " + target);
            case LibraryType.Unlisted unlisted -> written instanceof Option.Some<Integer>
                    ? staticWrite(call, target, written, origins)
                    : unlisted(call, overload, receiver);
        };
    }

    private static Option<String> staticWrite(JavaAccess<?> call, String target, Option<Integer> written,
            ReceiverOrigins origins) {
        return written.fold(index -> origins.isFreshArgument(call, index), () -> false)
                ? new Option.None<>()
                : new Option.Some<>("mutation " + target);
    }

    private static Option<String> unlisted(JavaAccess<?> call, Overload overload, Receiver receiver) {
        if ((isSetter(call) && receiver == Receiver.FRESH) || LibraryTypes.isPure(overload)) {
            return new Option.None<>();
        }
        return new Option.Some<>("external " + overload.member());
    }

    private static boolean writesASharedArgument(JavaAccess<?> call, Overload overload, ReceiverOrigins origins) {
        List<JavaClass> parameters = call.getTarget() instanceof AccessTarget.CodeUnitAccessTarget accessed
                ? accessed.getRawParameterTypes()
                : List.of();
        return IntStream.range(0, parameters.size())
                .filter(index -> isWritten(call.getTargetOwner(), overload, index, parameters.get(index)))
                .anyMatch(index -> origins.argumentOf(call, index) == Receiver.SHARED);
    }

    private static boolean isWritten(JavaClass owner, Overload overload, int index, JavaClass type) {
        boolean writable = LibraryTypes.isWritable(type);
        return LibraryTypes.use(overload, index, owner::isAssignableTo).fold(use -> switch (use) {
            case READS, KEEPS -> false;
            case WRITES -> true;
            case BORROWS -> writable;
        }, () -> writable);
    }

    private static boolean touchesTheFileSystem(JavaAccess<?> call) {
        return call.getTarget() instanceof AccessTarget.CodeUnitAccessTarget target
                && target.getRawParameterTypes().stream().anyMatch(LibraryTypes::isFileSystem);
    }

    private static boolean isSetter(JavaAccess<?> call) {
        return call instanceof JavaMethodCall
                && call.getTarget() instanceof AccessTarget.CodeUnitAccessTarget target
                && SETTER.matcher(call.getName()).matches()
                && target.getRawReturnType().getName().equals("void");
    }
}
