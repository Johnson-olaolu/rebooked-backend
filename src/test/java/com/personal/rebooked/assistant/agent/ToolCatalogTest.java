package com.personal.rebooked.assistant.agent;

import com.personal.rebooked.assistant.tools.*;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.List;

import static com.personal.rebooked.assistant.agent.ToolCatalog.Group.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class ToolCatalogTest {
    private final ToolCatalog catalog = new ToolCatalog(mock(DiscoverTools.class), mock(BuyerTools.class),
            mock(SellerTools.class), mock(AccountTools.class), mock(RatingTools.class));

    @Test
    void everyToolIsRegisteredWithoutTheTurnContextInItsSchema() {
        assertThat(catalog.names()).contains("searchBooks", "proposeListing", "proposeProfileUpdate", "proposeRating",
                "proposeMessageSeller", "myListings");
        for (ToolSpecification spec : catalog.specs(EnumSet.allOf(ToolCatalog.Group.class))) {
            String schema = String.valueOf(spec.parameters());
            assertThat(schema).as(spec.name()).doesNotContain("ctx").doesNotContain("TurnContext");
            assertThat(spec.description()).as(spec.name()).isNotBlank();
        }
    }

    @Test
    void onlyTheGroupsATurnNeedsAreSent() {
        assertThat(catalog.groupsFor("anything by Achebe under 3000?", false, List.of()))
                .containsExactlyInAnyOrder(DISCOVER, BUYER);
        assertThat(catalog.groupsFor("I want to sell this", false, List.of())).contains(SELLER);
        assertThat(catalog.groupsFor("", true, List.of())).contains(SELLER);
        assertThat(catalog.groupsFor("change my bio", false, List.of())).contains(ACCOUNT).doesNotContain(SELLER);
        assertThat(catalog.groupsFor("rate the seller 5 stars", false, List.of())).contains(RATING);
    }

    @Test
    void aFollowUpKeepsTheToolsTheConversationWasUsing() {
        AiMessage earlier = AiMessage.from(ToolExecutionRequest.builder().id("1").name("proposeListing").arguments("{}").build());
        assertThat(catalog.groupsFor("make it 2500 instead", false, List.of(UserMessage.from("list it"), earlier)))
                .contains(SELLER);
    }
}
