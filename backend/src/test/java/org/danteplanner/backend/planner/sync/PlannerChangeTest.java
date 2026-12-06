package org.danteplanner.backend.planner.sync;

import org.danteplanner.backend.planner.entity.Device;
import tools.jackson.databind.ObjectMapper;
import org.danteplanner.backend.planner.repository.StoredPlanner.StoredContent;
import org.danteplanner.backend.planner.entity.PlannerStatus;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The equality that decides whether a stale write is worth a conflict. Content is compared as a
 * parsed tree, so the storage layer's rendering of a document counts as the same document; every
 * other carried field is compared by value.
 */
class PlannerChangeTest {

    private static final String DOCUMENT = """
            {"equipment":{},"selectedGiftIds":["9001"],"observationGiftIds":[],\
            "comprehensiveGiftIds":[],"floorSelections":[]}""";

    /** The same document as {@link #DOCUMENT}: keys reordered, whitespace inserted. */
    private static final String SAME_DOCUMENT_RESTYLED = """
            {
              "floorSelections" : [],
              "selectedGiftIds" : [ "9001" ],
              "comprehensiveGiftIds" : [],
              "observationGiftIds" : [],
              "equipment" : { }
            }""";

    private static final String OTHER_DOCUMENT = """
            {"equipment":{},"selectedGiftIds":["9002"],"observationGiftIds":[],\
            "comprehensiveGiftIds":[],"floorSelections":[]}""";

    private static final UUID DEVICE = UUID.fromString("0b5d1f2e-0000-4000-8000-00000000abcd");

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static StoredContent storedRow() {
        return storedRow(DOCUMENT);
    }

    private static StoredContent storedRow(String document) {
        return new StoredContent("Stored Title", PlannerStatus.SAVED, "5F", Set.of("Combustion", "Sinking"), document, 2, 6, 1L, new Device.Known(DEVICE), Instant.EPOCH);
    }

    private static PlannerChange change(StoredContent stored, CarriedWrite carried) {
        return PlannerChange.between(stored, carried, MAPPER);
    }

    private static boolean isNone(StoredContent stored, CarriedWrite carried) {
        return change(stored, carried).isNone();
    }

    /** Every field the stored row already holds, carried verbatim. */
    private static CarriedWrite.CarriedWriteBuilder carryingStoredValues() {
        return CarriedWrite.builder()
                .title("Stored Title")
                .status(PlannerStatus.SAVED)
                .category("5F")
                .content(DOCUMENT)
                .contentSchemaVersion(2)
                .gameContentVersion(6)
                .device(new Device.Known(DEVICE));
    }

    // stale-identical-save-acks-current-version
    @Test
    void isNone_WhenEveryCarriedFieldEqualsTheStoredRow_IsTrue() {
        assertThat(isNone(storedRow(), carryingStoredValues().build())).isTrue();
    }

    // pulled-rendering-counts-as-identical
    @Test
    void isNone_WhenContentDiffersOnlyInRendering_IsTrue() {
        CarriedWrite carried = carryingStoredValues().content(SAME_DOCUMENT_RESTYLED).build();

        assertThat(SAME_DOCUMENT_RESTYLED)
                .as("the fixture is only meaningful while the two strings differ byte for byte")
                .isNotEqualTo(DOCUMENT);
        assertThat(isNone(storedRow(), carried)).isTrue();
    }

    @Test
    void isNone_WhenContentDiffersOnlyInNumberRendering_IsTrue() {
        StoredContent stored = storedRow("{\"deploymentOrder\":[5.0],\"equipment\":{}}");
        CarriedWrite carried = carryingStoredValues()
                .content("{\"equipment\":{},\"deploymentOrder\":[5]}")
                .build();

        assertThat(isNone(stored, carried)).isTrue();
    }

    // stale-different-content-conflicts
    @Test
    void isNone_WhenContentTreeDiffers_IsFalse() {
        CarriedWrite carried = carryingStoredValues().content(OTHER_DOCUMENT).build();

        assertThat(isNone(storedRow(), carried)).isFalse();
    }

    // stale-title-change-still-conflicts
    @Test
    void isNone_WhenTitleDiffers_IsFalse() {
        CarriedWrite carried = carryingStoredValues().title("Renamed").build();

        assertThat(isNone(storedRow(), carried)).isFalse();
    }

    // unparseable-content-falls-through-to-conflict
    @Test
    void isNone_WhenStoredContentIsUnparseable_IsFalse() {
        StoredContent stored = new StoredContent("Stored Title", PlannerStatus.SAVED, "5F", Set.of("Combustion", "Sinking"), "{\"equipment\":", 2, 6, 1L, new Device.Known(DEVICE), Instant.EPOCH);

        assertThat(isNone(stored, carryingStoredValues().build())).isFalse();
    }

    // unparseable-content-falls-through-to-conflict
    @Test
    void isNone_WhenCarriedContentIsUnparseable_IsFalse() {
        CarriedWrite carried = carryingStoredValues().content("{\"equipment\":").build();

        assertThat(isNone(storedRow(), carried)).isFalse();
    }

    @Test
    void isNone_WhenStatusDiffers_IsFalse() {
        assertThat(isNone(storedRow(),
                carryingStoredValues().status(PlannerStatus.DRAFT).build())).isFalse();
    }

    @Test
    void isNone_WhenCategoryDiffers_IsFalse() {
        assertThat(isNone(storedRow(),
                carryingStoredValues().category("10F").build())).isFalse();
    }

    @Test
    void isNone_WhenGameContentVersionDiffers_IsFalse() {
        assertThat(isNone(storedRow(),
                carryingStoredValues().gameContentVersion(7).build())).isFalse();
    }

    @Test
    void isNone_WhenContentSchemaVersionDiffers_IsFalse() {
        assertThat(isNone(storedRow(),
                carryingStoredValues().contentSchemaVersion(3).build())).isFalse();
    }

    @Test
    void isNone_WhenDeviceIdDiffers_IsFalse() {
        assertThat(isNone(storedRow(),
                carryingStoredValues().device(new Device.Known(UUID.randomUUID())).build())).isFalse();
    }

    @Test
    void contentChanged_WhenCarriedContentIsTheSameDocumentWithDifferentWhitespace_IsFalse() {
        CarriedWrite carried = carryingStoredValues().content(SAME_DOCUMENT_RESTYLED).build();

        assertThat(change(storedRow(), carried).fields()).doesNotContain(PlannerChange.Field.CONTENT);
    }

    @Test
    void contentChanged_WhenCarriedContentIsUnparseable_IsTrue() {
        CarriedWrite carried = carryingStoredValues().content("{\"equipment\":").build();

        assertThat(change(storedRow(), carried).fields()).contains(PlannerChange.Field.CONTENT);
    }

    @Test
    void categoryOnly_WhenOnlyTheCategoryMoves_IsTrue() {
        CarriedWrite carried = carryingStoredValues().category("10F").content(SAME_DOCUMENT_RESTYLED).build();

        assertThat(change(storedRow(), carried).categoryOnly()).isTrue();
    }

    @Test
    void categoryOnly_WhenTheCategoryAndTheGameContentVersionMove_IsFalse() {
        CarriedWrite carried = carryingStoredValues().category("10F").gameContentVersion(7).build();

        assertThat(change(storedRow(), carried).categoryOnly()).isFalse();
    }

    @Test
    void categoryOnly_WhenTheCategoryAndTheContentMove_IsFalse() {
        CarriedWrite carried = carryingStoredValues().category("10F").content(OTHER_DOCUMENT).build();

        assertThat(change(storedRow(), carried).categoryOnly()).isFalse();
    }

    @Test
    void categoryOnly_WhenTheCategoryIsUnchanged_IsFalse() {
        assertThat(change(storedRow(), carryingStoredValues().build()).categoryOnly()).isFalse();
    }

    @Test
    void fields_WhenTheCallerMutatesItsSetAfterConstruction_StayAsConstructed() {
        Set<PlannerChange.Field> fields = EnumSet.of(PlannerChange.Field.TITLE);
        PlannerChange change = new PlannerChange(fields);

        fields.add(PlannerChange.Field.CONTENT);

        assertThat(change.fields()).containsExactly(PlannerChange.Field.TITLE);
    }
}
