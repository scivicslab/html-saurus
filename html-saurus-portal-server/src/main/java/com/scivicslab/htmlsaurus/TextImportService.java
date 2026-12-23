package com.scivicslab.htmlsaurus;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.TextNode;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Converts a plain text file into Markdown. Besides {@code .txt}, it takes the form in which text
 * is often published on the web: an HTML file whose body is nothing but one {@code <pre>}.
 *
 * @see TextMarkdown
 */
final class TextImportService {

    private TextImportService() {}

    private static final Pattern HTML_START =
            Pattern.compile("^\\uFEFF?\\s*<(?:!doctype\\s+html|html|head|body|pre)\\b", Pattern.CASE_INSENSITIVE);

    /** The finished document, the title it was given, and the text it was made from. */
    record Result(String title, String markdown, String text) {}

    /**
     * The files one text is written to, by name without extension: the whole document as
     * {@code stem}, or, when it is longer than {@code pagesPerFile} pages, one file per that many
     * pages, named as the PDF import names them.
     *
     * @param title the title; a file that holds some of the pages has them added to it
     * @param whole the document as one file, frontmatter included
     * @param text  the plain text {@code whole} was made from
     */
    static Map<String, String> files(String stem, String title, String whole, String text, int pagesPerFile) {
        List<TextMarkdown.Part> parts = TextMarkdown.split(text, pagesPerFile);
        if (parts.size() == 1) return Map.of(stem, whole);
        String source = whole.lines().filter(l -> l.startsWith("source_")).findFirst().orElseThrow();
        Map<String, String> files = new LinkedHashMap<>();
        for (TextMarkdown.Part part : parts) {
            String name = PageRenderer.stripExtension(PdfImportService.batchFilename(stem, part.from(), part.to()));
            files.put(name, "---\n"
                    + "title: " + yamlQuote(title + " (p. " + part.label() + ")") + "\n"
                    + source + "\n"
                    + "pages: " + yamlQuote(part.label()) + "\n"
                    + "---\n\n"
                    + part.markdown());
        }
        return files;
    }

    /**
     * Converts {@code bytes} to Markdown with YAML frontmatter.
     *
     * @param sourceFilename the original filename, recorded in frontmatter
     * @param titleOverride  the title to use; when blank, the HTML's own title, else the filename
     *                       without its extension
     * @throws IOException if the file is HTML that is more than preformatted text
     */
    static Result convert(byte[] bytes, String sourceFilename, String titleOverride) throws IOException {
        String text = decode(bytes);
        String title = "";
        if (HTML_START.matcher(text).find()) {
            // From the bytes, so that a charset named in a <meta> is honoured.
            Document doc = Jsoup.parse(new ByteArrayInputStream(bytes), null, "");
            title = doc.title();
            text = preformattedText(doc.body());
            if (text == null) {
                throw new IOException("this HTML is not plain text in a <pre>; import it as a Web page");
            }
        }
        if (titleOverride != null && !titleOverride.isBlank()) {
            title = titleOverride.strip();
        } else if (title.isBlank()) {
            title = PageRenderer.stripExtension(sourceFilename);
        }
        return new Result(title, "---\n"
                + "title: " + yamlQuote(title) + "\n"
                + "source_text: " + yamlQuote(sourceFilename) + "\n"
                + "---\n\n"
                + TextMarkdown.convert(text), text);
    }

    /**
     * The text of {@code root} when it holds preformatted text and nothing else, or {@code null}.
     * Changes {@code root} when it is.
     */
    static String preformattedText(Element root) {
        if (root == null) return null;
        Element rest = root.clone();
        rest.select("pre, script, style, noscript").remove();
        if (root.selectFirst("pre") == null || !rest.text().isBlank() || rest.selectFirst("img") != null) {
            return null;
        }
        // <bullet> is never closed, so each one contains everything after it. Reading the text
        // without going through the nesting keeps the line ends however deep that gets.
        for (Element bullet : root.select("bullet")) {
            bullet.prependChild(new TextNode(TextMarkdown.BULLET));
        }
        for (Element shifted : root.select("inf, sub, sup")) {
            String tag = shifted.normalName().equals("sup") ? "sup" : "sub";
            shifted.prependChild(new TextNode("<" + tag + ">"));
            shifted.appendChild(new TextNode("</" + tag + ">"));
        }
        for (Element email : root.select("[data-cfemail]")) {
            email.text(decodeEmail(email.attr("data-cfemail"), email.text()));
        }
        StringBuilder sb = new StringBuilder();
        for (Element pre : root.select("pre")) {
            if (pre.parent() != null && pre.parent().closest("pre") != null) continue;
            pre.select("script, style, noscript").remove();
            sb.append(pre.wholeText()).append("\n\n");
        }
        return sb.toString().replaceAll("\u2022 +", TextMarkdown.BULLET);
    }

    /**
     * An address as a browser shows it. Cloudflare replaces addresses in the pages it serves with
     * "[email protected]" and a hex string: a key byte, then the address XORed with it.
     */
    private static String decodeEmail(String hex, String fallback) {
        if (!hex.matches("(?:[0-9a-fA-F]{2}){2,}")) return fallback;
        int key = Integer.parseInt(hex.substring(0, 2), 16);
        byte[] address = new byte[hex.length() / 2 - 1];
        for (int i = 0; i < address.length; i++) {
            address[i] = (byte) (Integer.parseInt(hex.substring(2 * i + 2, 2 * i + 4), 16) ^ key);
        }
        return new String(address, StandardCharsets.UTF_8);
    }

    /** UTF-8 when the bytes are valid UTF-8, else Japanese Windows text, else Latin-1. */
    private static String decode(byte[] bytes) {
        for (Charset charset : List.of(StandardCharsets.UTF_8, Charset.forName("windows-31j"))) {
            try {
                return charset.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            } catch (CharacterCodingException e) {
                // Not in this encoding; try the next.
            }
        }
        return new String(bytes, StandardCharsets.ISO_8859_1);
    }

    private static String yamlQuote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
}
