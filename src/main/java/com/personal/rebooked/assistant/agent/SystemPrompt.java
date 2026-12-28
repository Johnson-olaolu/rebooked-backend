package com.personal.rebooked.assistant.agent;

import com.personal.rebooked.user.models.Address;
import com.personal.rebooked.user.models.Profile;
import com.personal.rebooked.user.models.User;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** The system prompt (resources/assistant/system-prompt.txt) with the user's first name, place and the date. */
@Component
public class SystemPrompt {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", Locale.ENGLISH);
    private final String template;

    public SystemPrompt() {
        try {
            template = new ClassPathResource("assistant/system-prompt.txt").getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("assistant/system-prompt.txt is missing", e);
        }
    }

    public String render(User user, String summary) {
        Profile profile = user.getProfile();
        Address address = profile == null ? null : profile.getAddress();
        String place = address == null ? "" : join(address.getCity(), address.getState());
        return template
                .replace("{{name}}", firstName(user))
                .replace("{{place}}", place.isEmpty() ? "" : " (in " + place + ")")
                .replace("{{today}}", LocalDate.now(ZoneId.of("Africa/Lagos")).format(DATE))
                .replace("{{summary}}", summary == null || summary.isBlank() ? ""
                        : "\nEarlier in this conversation: " + summary.trim())
                .trim();
    }

    static String firstName(User user) {
        String full = user.getFullName();
        if (full != null && !full.isBlank()) return full.trim().split("\\s+")[0];
        Profile p = user.getProfile();
        return p != null && p.getUserName() != null ? p.getUserName() : "the user";
    }

    private static String join(String city, String state) {
        if (city == null || city.isBlank()) return state == null ? "" : state;
        if (state == null || state.isBlank() || state.equalsIgnoreCase(city)) return city;
        return city + ", " + state;
    }
}
