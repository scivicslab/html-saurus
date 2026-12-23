package com.scivicslab.htmlsaurus;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

/**
 * What {@code html-saurus.yaml} states: the one settings file of a project that has no Docusaurus
 * configuration, so that {@code docs/} and this file are all such a project needs. Every value may
 * be left out, and an empty file is valid.
 *
 * @param title        name shown in the navbar; null if not stated
 * @param url          the site's own absolute URL; null if not stated
 * @param favicon      tab icon, as a path from the project root; null if not stated
 * @param logo         navbar logo, as a path from the project root; null if not stated
 * @param locales      the site's locales, the default one first; empty if not stated
 * @param navItems     the directories shown in the navbar, in order; empty means all of them
 * @param primaryItems navbar sections shown inline before "More"; null if not stated
 */
record SiteYaml(String title, String url, String favicon, String logo, List<String> locales,
                List<NavItem> navItems, Integer primaryItems) {

    static final String FILE_NAME = "html-saurus.yaml";

    /** One navbar entry: a directory directly under {@code docs/}, and its label or null. */
    record NavItem(String dir, String label) {}

    /**
     * Reads the file, or returns null when it does not apply: it is absent, or the project has a
     * Docusaurus configuration, which then decides everything so that Docusaurus builds the same
     * site. A file that cannot be parsed is reported and treated as empty; one slip in one project
     * must not keep a portal from starting.
     */
    static SiteYaml read(Path projectRoot) {
        Path file = projectRoot.resolve(FILE_NAME);
        if (Projects.docusaurusConfig(projectRoot) != null || !Files.isRegularFile(file)) return null;
        Object loaded = null;
        try {
            loaded = new Yaml(new SafeConstructor(new LoaderOptions())).load(Files.readString(file));
            if (loaded != null && !(loaded instanceof Map)) {
                System.err.println("Warning: " + file + " is not a list of \"key: value\" lines; ignored");
            }
        } catch (IOException | YAMLException e) {
            System.err.println("Warning: could not read " + file + ": " + e.getMessage());
        }
        Map<?, ?> top = mapOf(loaded);
        Map<?, ?> navbar = mapOf(top.get("navbar"));
        List<String> locales = new ArrayList<>();
        for (Object locale : listOf(top.get("locales"))) {
            String name = text(locale);
            if (name != null && !locales.contains(name)) locales.add(name);
        }
        List<NavItem> items = new ArrayList<>();
        for (Object item : listOf(navbar.get("items"))) {
            // "- Guide" is short for "- {dir: Guide}".
            String dir = text(item instanceof Map<?, ?> m ? m.get("dir") : item);
            if (dir != null) items.add(new NavItem(dir, text(mapOf(item).get("label"))));
        }
        return new SiteYaml(text(top.get("title")), text(top.get("url")), text(top.get("favicon")),
                text(top.get("logo")), locales, items,
                navbar.get("primaryItems") instanceof Integer n ? n : null);
    }

    private static Map<?, ?> mapOf(Object value) {
        return value instanceof Map<?, ?> m ? m : Map.of();
    }

    private static List<?> listOf(Object value) {
        return value instanceof List<?> l ? l : List.of();
    }

    /** A scalar as text ({@code title: 2026} is a number to YAML), or null if absent or blank. */
    private static String text(Object value) {
        if (value == null || value instanceof Map || value instanceof List) return null;
        String s = String.valueOf(value).strip();
        return s.isEmpty() ? null : s;
    }
}
