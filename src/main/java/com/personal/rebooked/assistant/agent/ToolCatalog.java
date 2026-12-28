package com.personal.rebooked.assistant.agent;

import com.personal.rebooked.assistant.tools.*;
import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.agent.tool.ToolSpecifications;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.service.tool.DefaultToolExecutor;
import dev.langchain4j.service.tool.ToolExecutor;
import org.springframework.aop.support.AopUtils;
import org.springframework.stereotype.Component;

import java.lang.reflect.Method;
import java.util.*;
import java.util.regex.Pattern;

/**
 * The assistant's tools, in groups (§25c). Every tool definition costs prompt tokens on each request, so only the
 * groups a turn needs are sent: discovery and buying always; selling, account and ratings when the message (or a
 * tool already used in the window) is about them.
 */
@Component
public class ToolCatalog {
    public enum Group { DISCOVER, BUYER, SELLER, ACCOUNT, RATING }

    static final Pattern SELLER_WORDS = Pattern.compile(
            "\\b(sell|selling|sold|list|listing|listings|draft|drafts|publish|unpublish|relist|delist|price|my books|my shelf|shelf|buyer|buyers|post (a|my|this)|give away)\\b",
            Pattern.CASE_INSENSITIVE);
    static final Pattern ACCOUNT_WORDS = Pattern.compile(
            "\\b(profile|account|bio|username|user name|phone|e-?mail|city|state|address|location|notification|notifications|notify|settings?)\\b",
            Pattern.CASE_INSENSITIVE);
    static final Pattern RATING_WORDS = Pattern.compile(
            "\\b(rate|rating|ratings|review|stars?|bought|purchase|purchases|purchased|order|orders)\\b",
            Pattern.CASE_INSENSITIVE);

    /** What the UI shows while a tool runs. */
    static final Map<String, String> LABELS = Map.ofEntries(
            Map.entry("searchBooks", "Searching books"),
            Map.entry("getBook", "Opening the book"),
            Map.entry("similarBooks", "Finding similar books"),
            Map.entry("recommendForMe", "Picking books for you"),
            Map.entry("listCategories", "Looking at categories"),
            Map.entry("searchAuthors", "Looking up authors"),
            Map.entry("mySavedBooks", "Checking your saved books"),
            Map.entry("myRecentlyViewed", "Checking what you viewed"),
            Map.entry("myConversations", "Checking your chats"),
            Map.entry("myListings", "Checking your listings"),
            Map.entry("mySoldBooks", "Checking your sales"),
            Map.entry("chatBuyers", "Finding buyers"),
            Map.entry("myProfile", "Reading your profile"),
            Map.entry("myNotificationSettings", "Reading your notification settings"),
            Map.entry("myPurchases", "Checking your purchases"));

    public record Entry(Group group, ToolSpecification spec, ToolExecutor executor) {}

    private final Map<String, Entry> byName = new LinkedHashMap<>();

    public ToolCatalog(DiscoverTools discover, BuyerTools buyer, SellerTools seller, AccountTools account,
                       RatingTools rating) {
        register(Group.DISCOVER, discover);
        register(Group.BUYER, buyer);
        register(Group.SELLER, seller);
        register(Group.ACCOUNT, account);
        register(Group.RATING, rating);
    }

    private void register(Group group, Object bean) {
        Class<?> type = AopUtils.getTargetClass(bean);
        for (Method method : type.getDeclaredMethods()) {
            if (!method.isAnnotationPresent(Tool.class)) continue;
            ToolSpecification spec = ToolSpecifications.toolSpecificationFrom(method);
            if (byName.containsKey(spec.name())) throw new IllegalStateException("Duplicate tool " + spec.name());
            byName.put(spec.name(), new Entry(group, spec, new DefaultToolExecutor(bean, method)));
        }
    }

    public Optional<Entry> find(String name) {
        return Optional.ofNullable(byName.get(name));
    }

    public List<ToolSpecification> specs(Set<Group> groups) {
        return byName.values().stream().filter(e -> groups.contains(e.group())).map(Entry::spec).toList();
    }

    public Set<String> names() {
        return Collections.unmodifiableSet(byName.keySet());
    }

    /** The groups for a turn: always DISCOVER and BUYER, plus what the text, images or earlier tool use call for. */
    public Set<Group> groupsFor(String text, boolean hasImages, List<ChatMessage> window) {
        EnumSet<Group> groups = EnumSet.of(Group.DISCOVER, Group.BUYER);
        String t = text == null ? "" : text;
        if (hasImages || SELLER_WORDS.matcher(t).find()) groups.add(Group.SELLER);
        if (ACCOUNT_WORDS.matcher(t).find()) groups.add(Group.ACCOUNT);
        if (RATING_WORDS.matcher(t).find()) groups.add(Group.RATING);
        // Sticky: a follow-up like "make it 2500" keeps the tools the conversation was just using
        for (ChatMessage m : window) {
            if (m instanceof AiMessage ai && ai.hasToolExecutionRequests()) {
                for (ToolExecutionRequest r : ai.toolExecutionRequests()) find(r.name()).ifPresent(e -> groups.add(e.group()));
            }
        }
        return groups;
    }

    public static String label(String toolName) {
        if (toolName.startsWith("propose")) return "Preparing a suggestion";
        return LABELS.getOrDefault(toolName, "Working");
    }
}
