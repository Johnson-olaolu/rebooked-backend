package com.personal.rebooked.assistant.tools;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SellerToolsTest {
    @Test
    void publishingNeedsWhatBookServiceRequires() {
        assertThat(SellerTools.missingToPublish(List.of("Chinua Achebe"), "GOOD", 3000.0, false, List.of(), List.of()))
                .containsExactly("category", "photo");
        assertThat(SellerTools.missingToPublish(List.of(), null, null, true, List.of("Fiction"), List.of("f1")))
                .containsExactly("author", "condition");
        assertThat(SellerTools.missingToPublish(List.of("A"), "NEW", null, false, List.of("Fiction"), List.of("f1")))
                .containsExactly("price");
    }
}
