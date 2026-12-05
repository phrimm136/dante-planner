package org.danteplanner.backend.shared.security;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ReadBoundaryTest {

    @Test
    void of_WhenReadOnlyWithNoTransactionActive_OpensARead() {
        assertThat(ReadBoundary.of(true, false)).isEqualTo(ReadBoundary.OPENS_READ);
    }

    @Test
    void of_WhenReadOnlyInsideAnActiveTransaction_Joins() {
        assertThat(ReadBoundary.of(true, true)).isEqualTo(ReadBoundary.JOINS_OR_WRITES);
    }

    @Test
    void of_WhenNotReadOnlyWithNoTransactionActive_Writes() {
        assertThat(ReadBoundary.of(false, false)).isEqualTo(ReadBoundary.JOINS_OR_WRITES);
    }

    @Test
    void of_WhenNotReadOnlyInsideAnActiveTransaction_Joins() {
        assertThat(ReadBoundary.of(false, true)).isEqualTo(ReadBoundary.JOINS_OR_WRITES);
    }
}
