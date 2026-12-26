package com.waitflow.incident.change;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class NumberedDiffTest {

    @Test
    void numbersEachLineAsInTheChangedFile() {
        NumberedDiff diff = NumberedDiff.of("""
            @@ -10,3 +10,4 @@ class Slot {
             before
            -removed
            +added
            +more
             after
            @@ -40 +41 @@
            -old
            +new
            \\ No newline at end of file""");

        assertThat(diff.text()).isEqualTo("""
            @@ -10,3 +10,4 @@ class Slot {
             10: before
            -11: removed
            +11: added
            +12: more
             13: after
            @@ -40 +41 @@
            -40: old
            +41: new
            """);
        assertThat(diff.lines()).containsExactlyInAnyOrder(10, 11, 12, 13, 40, 41);
    }
}
