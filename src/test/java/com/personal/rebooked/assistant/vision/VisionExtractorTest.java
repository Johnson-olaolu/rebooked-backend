package com.personal.rebooked.assistant.vision;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class VisionExtractorTest {
    @Test
    void theChatModelGetsOneReadableLinePerPhoto() {
        Map<String, Object> extracted = Map.of(
                "books", List.of(Map.of("title", "Purple Hibiscus", "authors", List.of("Chimamanda Ngozi Adichie"),
                        "isbn", "", "confidence", "high")),
                "notes", "Paperback, slightly worn spine");
        assertThat(VisionExtractor.summary(extracted)).isEqualTo(
                "looks like “Purple Hibiscus” by Chimamanda Ngozi Adichie (high confidence). Paperback, slightly worn spine");
        assertThat(VisionExtractor.summary(Map.of("books", List.of(), "notes", "A cat")))
                .isEqualTo("no book could be identified. A cat");
        assertThat(VisionExtractor.summary(null)).contains("ask the user for the title");
    }

    @Test
    void jsonIsFoundInsideFencesAndChatter() throws Exception {
        VisionExtractor extractor = new VisionExtractor(null, null, new ObjectMapper());
        Map<String, Object> parsed = extractor.parse("Sure!\n```json\n{\"books\":[{\"title\":\"Arrow of God\"}],\"notes\":\"\"}\n```");
        assertThat(parsed.get("books")).isEqualTo(List.of(Map.of("title", "Arrow of God")));
    }

    @Test
    void cloudinaryImagesAreFetchedResized() {
        assertThat(VisionExtractor.smaller("https://res.cloudinary.com/x/image/upload/v1/rebooked/a.heic"))
                .isEqualTo("https://res.cloudinary.com/x/image/upload/c_limit,w_1600,h_1600,q_auto:good,f_jpg/v1/rebooked/a.heic");
        assertThat(VisionExtractor.smaller("https://covers.openlibrary.org/b/id/1-L.jpg"))
                .isEqualTo("https://covers.openlibrary.org/b/id/1-L.jpg");
    }
}
