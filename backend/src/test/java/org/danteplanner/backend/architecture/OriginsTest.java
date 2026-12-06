package org.danteplanner.backend.architecture;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LabelNode;

import org.danteplanner.backend.architecture.Origins.ReceiverOrigin;

import static org.assertj.core.api.Assertions.assertThat;

class OriginsTest {

    private final AbstractInsnNode first = new LabelNode();
    private final AbstractInsnNode second = new LabelNode();
    private final InvokeDynamicInsnNode site = new InvokeDynamicInsnNode("run", "()Ljava/lang/Runnable;",
            new Handle(Opcodes.H_INVOKESTATIC, "java/lang/invoke/LambdaMetafactory", "metafactory", "()V", false));

    @Test
    void equalValues_WhenMerged_KeepTheValue() {
        ReceiverOrigin fresh = new ReceiverOrigin.Fresh(Set.of(first));

        assertThat(Origins.merge(fresh, new ReceiverOrigin.Fresh(Set.of(first)))).isEqualTo(fresh);
    }

    @Test
    void nothing_WhenMergedWithAValueOnEitherSide_YieldsTheValue() {
        ReceiverOrigin fresh = new ReceiverOrigin.Fresh(Set.of(first));

        assertThat(Origins.merge(new ReceiverOrigin.Nothing(), fresh)).isEqualTo(fresh);
        assertThat(Origins.merge(fresh, new ReceiverOrigin.Nothing())).isEqualTo(fresh);
    }

    @Test
    void fresh_WhenMergedWithFresh_UnitesTheAllocations() {
        assertThat(Origins.merge(new ReceiverOrigin.Fresh(Set.of(first)), new ReceiverOrigin.Fresh(Set.of(second))))
                .isEqualTo(new ReceiverOrigin.Fresh(Set.of(first, second)));
    }

    @Test
    void entries_WhenMergedWithEntries_UniteTheAllocations() {
        assertThat(Origins.merge(new ReceiverOrigin.Entries(Set.of(first)),
                new ReceiverOrigin.Entries(Set.of(second))))
                .isEqualTo(new ReceiverOrigin.Entries(Set.of(first, second)));
    }

    @Test
    void entries_WhenMergedWithAnotherShape_AreLost() {
        assertThat(Origins.merge(new ReceiverOrigin.Entries(Set.of(first)), new ReceiverOrigin.Fresh(Set.of(second))))
                .isEqualTo(new ReceiverOrigin.Lost(Set.of(first, second)));
    }

    @Test
    void cursors_WhenMerged_MergeWhatTheyIterate() {
        assertThat(Origins.merge(new ReceiverOrigin.Cursor(new ReceiverOrigin.Fresh(Set.of(first))),
                new ReceiverOrigin.Cursor(new ReceiverOrigin.Fresh(Set.of(second)))))
                .isEqualTo(new ReceiverOrigin.Cursor(new ReceiverOrigin.Fresh(Set.of(first, second))));
    }

    @Test
    void parts_WhenMerged_UniteTheAllocations() {
        assertThat(Origins.merge(new ReceiverOrigin.Part(Set.of(first)), new ReceiverOrigin.Part(Set.of(second))))
                .isEqualTo(new ReceiverOrigin.Part(Set.of(first, second)));
    }

    @Test
    void streams_WhenMerged_MergeTheirElements() {
        assertThat(Origins.merge(new ReceiverOrigin.StreamOf(new ReceiverOrigin.Part(Set.of(first))),
                new ReceiverOrigin.StreamOf(new ReceiverOrigin.Part(Set.of(second)))))
                .isEqualTo(new ReceiverOrigin.StreamOf(new ReceiverOrigin.Part(Set.of(first, second))));
    }

    @Test
    void freshAndShared_WhenMerged_AreLost() {
        assertThat(Origins.merge(new ReceiverOrigin.Fresh(Set.of(first)), new ReceiverOrigin.Shared(1)))
                .isEqualTo(new ReceiverOrigin.Lost(Set.of(first)));
    }

    @Test
    void sharedAndShared_WhenMerged_StayShared() {
        assertThat(Origins.merge(new ReceiverOrigin.Shared(2), new ReceiverOrigin.Shared(1)))
                .isEqualTo(new ReceiverOrigin.Shared(1));
    }

    @Test
    void lambda_WhenMergedWithAnotherValue_RecordsItsSite() {
        ReceiverOrigin lambda = new ReceiverOrigin.Lambda(site, List.of());

        assertThat(Origins.merged(lambda, new ReceiverOrigin.Shared(1)).mergedSites()).containsExactly(site);
        assertThat(Origins.merged(new ReceiverOrigin.Fresh(Set.of(first)), lambda).mergedSites())
                .containsExactly(site);
    }

    @Test
    void methodReference_WhenMergedInsideACursor_RecordsItsSite() {
        ReceiverOrigin reference = new ReceiverOrigin.Cursor(new ReceiverOrigin.MethodReference(site, List.of()));

        assertThat(Origins.merged(reference, new ReceiverOrigin.Cursor(new ReceiverOrigin.Shared(1))).mergedSites())
                .containsExactly(site);
    }

    @Test
    void valuesWithoutALambda_WhenMerged_RecordNoSite() {
        assertThat(Origins.merged(new ReceiverOrigin.Fresh(Set.of(first)), new ReceiverOrigin.Shared(1)).mergedSites())
                .isEmpty();
    }
}
