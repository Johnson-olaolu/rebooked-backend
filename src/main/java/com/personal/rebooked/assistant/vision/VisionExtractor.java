package com.personal.rebooked.assistant.vision;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.personal.rebooked.assistant.provider.ProviderRouter;
import com.personal.rebooked.file.models.File;
import dev.langchain4j.data.message.ImageContent;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.*;

import static org.springframework.data.mongodb.core.query.Criteria.where;

/**
 * Step one of two-step vision (§25f): a vision model reads each photo once and the result is cached on the file.
 * The chat model only ever gets this text, so the tool-calling conversation stays text-only and cheap.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class VisionExtractor {
    static final int MAX_IMAGE_BYTES = 4 * 1024 * 1024;
    static final String PROMPT = """
            You read photos for a second-hand book marketplace. Identify every book visible (cover or spine).
            Reply with JSON only, no other text:
            {"books":[{"title":"","authors":[""],"isbn":"","confidence":"high|medium|low"}],
             "notes":"one short sentence: what the photo shows, the book's visible condition, or that it isn't a book"}
            Use "" for an unknown field. Never guess an ISBN you can't read.""";

    private final ProviderRouter router;
    private final MongoTemplate mongoTemplate;
    private final ObjectMapper objectMapper;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL).build();

    /** One line per photo for the chat model, including the file id it needs to attach the photo to a listing. */
    public String describe(List<File> files) {
        if (files.isEmpty()) return "";
        StringBuilder out = new StringBuilder();
        int n = 1;
        for (File file : files) {
            out.append("[Photo ").append(n++).append(", imageFileId ").append(file.getId()).append(": ")
                    .append(summary(extract(file))).append("]\n");
        }
        return out.toString().trim();
    }

    /** The cached reading, or a fresh one; null when no vision model could read it. */
    public Map<String, Object> extract(File file) {
        if (file.getExtracted() != null) return file.getExtracted();
        if (!router.visionConfigured()) return null;
        byte[] image;
        try {
            image = download(smaller(file.getUrl()));
        } catch (Exception e) {
            log.warn("Assistant photo {} could not be downloaded: {}", file.getId(), e.toString());
            return null;
        }
        String base64 = Base64.getEncoder().encodeToString(image);
        UserMessage message = UserMessage.from(TextContent.from(PROMPT), ImageContent.from(base64, "image/jpeg"));
        for (ProviderRouter.Handle handle : router.availableForVision()) {
            try {
                router.recordRequest(handle);
                ChatResponse response = handle.vision().chat(ChatRequest.builder().messages(message).build());
                router.recordUsage(handle, response.tokenUsage());
                Map<String, Object> parsed = parse(response.aiMessage().text());
                parsed.put("model", handle.name());
                file.setExtracted(parsed);
                mongoTemplate.updateFirst(Query.query(where("_id").is(file.getId())),
                        new Update().set("extracted", parsed), File.class);
                return parsed;
            } catch (Exception e) {
                router.recordFailure(handle, e);
            }
        }
        return null;
    }

    /** "Purple Hibiscus" by Chimamanda Ngozi Adichie (ISBN …, high confidence); notes */
    @SuppressWarnings("unchecked")
    static String summary(Map<String, Object> extracted) {
        if (extracted == null) {
            return "the photo couldn't be read; ask the user for the title and author";
        }
        List<String> parts = new ArrayList<>();
        if (extracted.get("books") instanceof List<?> books) {
            for (Object o : books) {
                if (!(o instanceof Map<?, ?> raw)) continue;
                Map<String, Object> b = (Map<String, Object>) raw;
                String title = str(b.get("title"));
                if (title.isEmpty()) continue;
                StringBuilder s = new StringBuilder("“").append(title).append("”");
                if (b.get("authors") instanceof List<?> authors) {
                    String names = String.join(", ", authors.stream().map(VisionExtractor::str).filter(a -> !a.isEmpty()).toList());
                    if (!names.isEmpty()) s.append(" by ").append(names);
                }
                List<String> extra = new ArrayList<>();
                if (!str(b.get("isbn")).isEmpty()) extra.add("ISBN " + str(b.get("isbn")));
                if (!str(b.get("confidence")).isEmpty()) extra.add(str(b.get("confidence")) + " confidence");
                if (!extra.isEmpty()) s.append(" (").append(String.join(", ", extra)).append(")");
                parts.add(s.toString());
            }
        }
        String books = parts.isEmpty() ? "no book could be identified" : "looks like " + String.join("; ", parts);
        String notes = str(extracted.get("notes"));
        return notes.isEmpty() ? books : books + ". " + notes;
    }

    /** Models wrap JSON in ``` fences or add a sentence; take the outermost object. */
    Map<String, Object> parse(String text) throws Exception {
        if (text == null) throw new IllegalArgumentException("empty reply");
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) throw new IllegalArgumentException("no JSON in reply");
        @SuppressWarnings("unchecked")
        Map<String, Object> map = objectMapper.readValue(text.substring(start, end + 1), LinkedHashMap.class);
        return map;
    }

    /** Ask Cloudinary for a ≤1600px JPEG, whatever was stored. */
    static String smaller(String url) {
        if (url != null && url.contains("/image/upload/") && !url.contains("/c_limit,")) {
            return url.replace("/image/upload/", "/image/upload/c_limit,w_1600,h_1600,q_auto:good,f_jpg/");
        }
        return url;
    }

    private byte[] download(String url) throws Exception {
        HttpResponse<byte[]> response = http.send(HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(20)).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() != 200) throw new IllegalStateException("HTTP " + response.statusCode());
        if (response.body().length > MAX_IMAGE_BYTES) throw new IllegalStateException("image too large");
        return response.body();
    }

    private static String str(Object o) {
        return o == null ? "" : o.toString().trim();
    }
}
