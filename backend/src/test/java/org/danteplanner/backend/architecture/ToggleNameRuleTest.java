package org.danteplanner.backend.architecture;

import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;

import org.danteplanner.fixture.togglename.FlipNamedFixture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ToggleNameRuleTest {

    private static final Pattern FLIP_NAME = Pattern.compile("^[tT]oggle");

    private static final ArchRule NO_TOGGLE_NAMES = classes()
            .should(carryNoToggleName())
            .as("no production class, method or field is named toggle or Toggle: a request states the state it"
                    + " wants, so a flip name either lies about a write that assigns a stated value or names a"
                    + " self-flip; name the write by what it does (set, cast, add)");

    @Test
    void production_WhenScanned_CarriesNoToggleName() {
        assertThatCode(() -> NO_TOGGLE_NAMES.check(ImportedClasses.production())).doesNotThrowAnyException();
    }

    @Test
    void fixture_WhenItCarriesToggleNames_FailsNamingEachMember() {
        JavaClasses fixture = new ClassFileImporter()
                .importClasses(FlipNamedFixture.class, FlipNamedFixture.ToggleSwitch.class);

        assertThatThrownBy(() -> NO_TOGGLE_NAMES.check(fixture))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(FlipNamedFixture.ToggleSwitch.class.getName() + " is named for a flip")
                .hasMessageContaining(FlipNamedFixture.class.getName() + ".toggleUpvote() is named for a flip")
                .hasMessageContaining(FlipNamedFixture.class.getName() + ".toggleCount is named for a flip")
                .hasMessageNotContaining("castUpvote")
                .hasMessageNotContaining("castCount")
                .hasMessageContaining("(3 times)");
    }

    private static ArchCondition<JavaClass> carryNoToggleName() {
        return new ArchCondition<>("carry no toggle name on the class, its methods or its fields") {
            @Override
            public void check(JavaClass clazz, ConditionEvents events) {
                if (isFlipName(clazz.getSimpleName())) {
                    events.add(SimpleConditionEvent.violated(clazz, clazz.getName() + " is named for a flip"));
                }
                clazz.getMethods().stream()
                        .filter(method -> isFlipName(method.getName()))
                        .forEach(method -> events.add(SimpleConditionEvent.violated(
                                method, method.getFullName() + " is named for a flip")));
                clazz.getFields().stream()
                        .filter(field -> isFlipName(field.getName()))
                        .forEach(field -> events.add(SimpleConditionEvent.violated(
                                field, field.getFullName() + " is named for a flip")));
            }
        };
    }

    private static boolean isFlipName(String name) {
        return FLIP_NAME.matcher(name).find();
    }
}
