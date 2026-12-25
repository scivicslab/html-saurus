package com.scivicslab.htmlsaurus;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reads the entries of the sidebar that the pages of a development site share, for tests. */
final class SharedSidebar {

    private static final Pattern TEXT = Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern ESCAPE = Pattern.compile("\\\\(?:u([0-9a-fA-F]{4})|(.))");

    private SharedSidebar() {
    }

    /** The HTML of every entry of {@code site}'s sidebar, with addresses relative to the root of the site. */
    static String of(Path site) throws IOException {
        String file = Files.readString(site.resolve(PageRenderer.SIDEBAR_FILE));
        StringBuilder html = new StringBuilder();
        Matcher text = TEXT.matcher(file.substring(0, file.indexOf("var here")));
        while (text.find()) {
            html.append(ESCAPE.matcher(text.group(1)).replaceAll(m -> Matcher.quoteReplacement(
                    m.group(1) != null ? String.valueOf((char) Integer.parseInt(m.group(1), 16))
                            : m.group(2).equals("n") ? "\n" : m.group(2)))).append('\n');
        }
        return html.toString().replace("href=\"@/", "href=\"");
    }

    /** A page of {@code site} followed by the shared sidebar it shows; the page alone when it carries its own. */
    static String pageWith(Path site, String page) throws IOException {
        String html = Files.readString(site.resolve(page));
        return Files.exists(site.resolve(PageRenderer.SIDEBAR_FILE)) ? html + of(site) : html;
    }
}
