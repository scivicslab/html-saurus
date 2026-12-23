package com.scivicslab.htmlsaurus;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Where the Markdown is: finding the Docusaurus projects under a directory, and reading out of a
 * project the locales it is written in.
 *
 * <p>Every mode asks these questions before it can do anything else, so they sit in the library
 * rather than in any one mode's entry point.
 */
public final class Projects {

    private Projects() {}

    /**
     * Discovers projects under the given directory.
     * A directory is a project if it contains a {@code docs/} subdirectory and a settings file:
     * {@code docusaurus.config.ts}, {@code docusaurus.config.js} or {@code html-saurus.yaml}.
     *
     * @param worksDir the parent directory to scan
     * @return sorted list of paths to detected project directories
     * @throws IOException if the directory cannot be listed
     */
    public static List<Path> findProjects(Path worksDir) throws IOException {
        List<Path> result = new ArrayList<>();
        try (var stream = Files.list(worksDir)) {
            stream.filter(Files::isDirectory)
                  .filter(p -> Files.isDirectory(p.resolve("docs"))
                            && (docusaurusConfig(p) != null
                             || Files.isRegularFile(p.resolve(SiteYaml.FILE_NAME))))
                  .sorted()
                  .forEach(result::add);
        }
        return result;
    }

    /**
     * The project's {@code docusaurus.config.ts} or {@code .js}, or null if it has neither. Where
     * there is one, it is the project's configuration and {@code html-saurus.yaml} is not read.
     */
    static Path docusaurusConfig(Path projectDir) {
        for (String name : new String[]{"docusaurus.config.ts", "docusaurus.config.js"}) {
            Path p = projectDir.resolve(name);
            if (Files.exists(p)) return p;
        }
        return null;
    }

    /**
     * Reads i18n configuration from {@code docusaurus.config.ts} or {@code .js}, or from
     * {@code locales} in {@code html-saurus.yaml} if the project has neither.
     * Returns an array where index 0 is the defaultLocale and subsequent entries are
     * alternate locales. Returns an empty array if no i18n config is found.
     */
    public static String[] readI18nConfig(Path projectDir) {
        Path config = docusaurusConfig(projectDir);
        if (config == null) {
            SiteYaml yaml = SiteYaml.read(projectDir);
            return yaml == null ? new String[0] : yaml.locales().toArray(new String[0]);
        }
        try {
            String content = Files.readString(config);
            var defM = java.util.regex.Pattern.compile("defaultLocale:\\s*['\"]([^'\"]+)['\"]")
                           .matcher(content);
            if (!defM.find()) return new String[0];
            String defaultLocale = defM.group(1);

            var locM = java.util.regex.Pattern.compile("locales:\\s*\\[([^\\]]+)\\]")
                           .matcher(content);
            List<String> locales = new ArrayList<>();
            locales.add(defaultLocale);
            if (locM.find()) {
                var itemM = java.util.regex.Pattern.compile("['\"]([^'\"]+)['\"]")
                                .matcher(locM.group(1));
                while (itemM.find()) {
                    String loc = itemM.group(1);
                    if (!loc.equals(defaultLocale)) locales.add(loc);
                }
            }
            return locales.toArray(new String[0]);
        } catch (IOException e) {
            return new String[0];
        }
    }

    /** Returns true if {@code dir} exists and contains at least one {@code .md} file. */
    public static boolean hasMarkdownFiles(Path dir) {
        if (!Files.isDirectory(dir)) return false;
        try (var stream = Files.walk(dir)) {
            return stream.anyMatch(p -> p.toString().endsWith(".md"));
        } catch (IOException e) {
            return false;
        }
    }
}
