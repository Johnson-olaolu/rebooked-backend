package com.personal.rebooked.assistant.tools;

import com.personal.rebooked.assistant.actions.ActionService;
import com.personal.rebooked.assistant.agent.TurnContext;
import com.personal.rebooked.assistant.models.ActionType;
import com.personal.rebooked.notification.NotificationChannel;
import com.personal.rebooked.notification.NotificationType;
import com.personal.rebooked.notification.PreferenceService;
import com.personal.rebooked.user.UserService;
import com.personal.rebooked.user.models.Address;
import com.personal.rebooked.user.models.Profile;
import com.personal.rebooked.user.models.User;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agent.tool.ToolMemoryId;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.*;

import static com.personal.rebooked.assistant.tools.ToolSupport.*;

/** Profile and notification settings. Offered when the turn is about the account (see ToolCatalog). */
@Component
@RequiredArgsConstructor
public class AccountTools {
    private final UserService userService;
    private final PreferenceService preferenceService;
    private final ActionService actions;

    @Tool("The user's profile: name, username, bio, contact details, city and state.")
    public String myProfile(@ToolMemoryId TurnContext ctx) {
        return safely(() -> {
            User user = userService.findUserById(ctx.userId());
            Profile p = user.getProfile();
            Address a = p == null ? null : p.getAddress();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("fullName", user.getFullName());
            row.put("email", user.getEmail());
            if (p != null) {
                row.put("userName", p.getUserName());
                row.put("bio", p.getBio());
                row.put("contactEmail", p.getContactEmail());
                row.put("contactPhone", p.getContactPhone());
                row.put("onboardingCompleted", p.isOnboardingCompleted());
            }
            if (a != null) {
                row.put("city", a.getCity());
                row.put("state", a.getState());
            }
            row.values().removeIf(Objects::isNull);
            return row;
        });
    }

    @Tool("Propose profile changes; only pass the fields that change. The user confirms on a card.")
    public String proposeProfileUpdate(@ToolMemoryId TurnContext ctx,
                                       @P(value = "public username", required = false) String userName,
                                       @P(value = "short bio", required = false) String bio,
                                       @P(value = "contact phone, Nigerian number", required = false) String contactPhone,
                                       @P(value = "contact email", required = false) String contactEmail,
                                       @P(value = "Nigerian state", required = false) String state,
                                       @P(value = "city", required = false) String city) {
        return safely(() -> {
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("userName", trim(userName));
            args.put("bio", trim(bio));
            args.put("contactPhone", trim(contactPhone));
            args.put("contactEmail", trim(contactEmail));
            args.put("state", trim(state));
            args.put("city", trim(city));
            if (args.values().stream().allMatch(Objects::isNull)) return error("Nothing to change");
            return actions.propose(ctx, ActionType.UPDATE_PROFILE, "profile", args, "Update your profile",
                    preview("Profile changes", null, "Username", args.get("userName"), "Bio", args.get("bio"),
                            "Phone", args.get("contactPhone"), "Contact email", args.get("contactEmail"),
                            "State", args.get("state"), "City", args.get("city")));
        });
    }

    @Tool("The user's notification settings: each type and whether IN_APP and EMAIL are on.")
    public String myNotificationSettings(@ToolMemoryId TurnContext ctx) {
        return safely(() -> preferenceService.list(ctx.userId()).stream().map(p -> Map.of(
                "type", p.type().name(), "category", p.category().name(), "channels", p.channels())).toList());
    }

    @Tool("Propose turning one notification type on or off for a channel (IN_APP or EMAIL). The user confirms on a card.")
    public String proposeNotificationSetting(@ToolMemoryId TurnContext ctx,
                                             @P("notification type from myNotificationSettings") String type,
                                             @P("IN_APP or EMAIL") String channel,
                                             @P("true to turn on, false to turn off") Boolean enabled) {
        return safely(() -> {
            NotificationType t;
            NotificationChannel c;
            try {
                t = NotificationType.valueOf(upper(type));
                c = NotificationChannel.valueOf(upper(channel));
            } catch (Exception e) {
                return error("Unknown type or channel; call myNotificationSettings for the list");
            }
            if (t.mandatory()) return error("Account emails can't be turned off");
            if (!t.defaultChannels().contains(c)) return error(t + " isn't sent by " + c);
            if (enabled == null) return error("Say whether to turn it on or off");
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("type", t.name());
            args.put("channel", c.name());
            args.put("enabled", enabled);
            String label = t.name().toLowerCase(Locale.ROOT).replace('_', ' ');
            String via = c == NotificationChannel.EMAIL ? "email" : "in-app";
            return actions.propose(ctx, ActionType.NOTIFICATION_PREFERENCE, "pref:" + t + ":" + c, args,
                    "Turn " + (enabled ? "on " : "off ") + via + " notifications for " + label,
                    preview("Notifications", null, "Type", label, "Channel", via, "Turn", enabled ? "On" : "Off"));
        });
    }

    private static String trim(String s) {
        return isBlank(s) ? null : s.trim();
    }
}
