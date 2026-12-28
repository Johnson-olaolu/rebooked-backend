package com.personal.rebooked.assistant.tools;

import com.personal.rebooked.category.CategoryService;
import com.personal.rebooked.category.models.Category;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.*;

/** The model knows category names, the services want ids. Case-insensitive, ignores "&"/"and" and punctuation. */
@Component
@RequiredArgsConstructor
public class CategoryLookup {
    private final CategoryService categoryService;

    public Optional<Category> byName(String name) {
        if (name == null || name.isBlank()) return Optional.empty();
        String wanted = key(name);
        List<Category> all = categoryService.findAll();
        for (Category c : all) if (key(c.getName()).equals(wanted)) return Optional.of(c);
        for (Category c : all) {
            String k = key(c.getName());
            if (!wanted.isEmpty() && (k.startsWith(wanted) || wanted.startsWith(k))) return Optional.of(c);
        }
        return Optional.empty();
    }

    /** Ids for the names that matched; unknown names go into missing. */
    public List<String> ids(Collection<String> names, List<String> missing) {
        List<String> ids = new ArrayList<>();
        for (String name : names) {
            Optional<Category> c = byName(name);
            if (c.isPresent()) {
                if (!ids.contains(c.get().getId())) ids.add(c.get().getId());
            } else if (missing != null) {
                missing.add(name);
            }
        }
        return ids;
    }

    public List<String> names() {
        return categoryService.findAll().stream().map(Category::getName).filter(Objects::nonNull).toList();
    }

    static String key(String s) {
        if (s == null) return "";
        return s.toLowerCase(Locale.ROOT).replace("&", " and ").replaceAll("[^a-z0-9]+", " ")
                .replaceAll("\\band\\b", " ").replaceAll("\\s+", " ").trim();
    }
}
