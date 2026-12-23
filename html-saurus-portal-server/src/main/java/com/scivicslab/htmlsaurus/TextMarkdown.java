package com.scivicslab.htmlsaurus;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Converts plain text laid out for a fixed-width page (a {@code .txt} file, or the content of a
 * {@code <pre>}) to Markdown, for the Text and Web imports.
 *
 * <p>Such a text wraps its paragraphs at a fixed column and draws its tables with spaces. Written
 * out as it is, Markdown would read a line starting with {@code 13.} as a list, a pair of
 * {@code ``} as a code span and a four-space indent as a code block. So the wrapped lines of a
 * paragraph are joined into one, everything Markdown would interpret is escaped, and a part that
 * only makes sense in columns is kept, character by character, in a fenced block.
 *
 * <p><b>Which line ends are wraps.</b> Some producers (the Federal Register among them) leave the
 * space a line was broken at, at the end of that line, and leave none where they meant the line to
 * end. When a text does this, that space decides. Otherwise a line end is taken as meant when the
 * next word would still have fitted on the line.
 */
final class TextMarkdown {

    private TextMarkdown() {}

    /** Stands for a list mark ({@code <bullet>} in the HTML a text was taken from). */
    static final String BULLET = "\u2022 ";

    private static final Pattern RULE = Pattern.compile("[-=_]{5,}");
    private static final Pattern PAGE_MARK = Pattern.compile("\\[\\[Page \\w+]]");
    /** A list item: {@code •}, {@code -}, {@code *} or {@code +} and a space, or {@code --Text}. */
    private static final Pattern ITEM = Pattern.compile("(?:[\u2022*+-] +|--(?=[^-\\s]))(?=\\S)(?!(?:\\* *)+$)");
    private static final Pattern NUMBERED = Pattern.compile("\\d{1,3}[.)] +\\S.*");
    /** Two columns: a wide gap inside a line, or dot leaders. */
    private static final Pattern COLUMNS = Pattern.compile("\\S {4,}\\S|\\.{5,}");

    /** An item name in capitals, such as {@code SUMMARY:}, with or without text after it. */
    private static final Pattern LABEL = Pattern.compile("([A-Z][A-Z ]{3,}[A-Z]):(?: (.*))?");
    private static final Pattern PART = Pattern.compile("PART \\d+--.+");
    private static final Pattern SECTION =
            Pattern.compile("(?:Sec\\. \\d+\\.\\d+ .+|Supplement No\\. \\d+ to Part .+|[IVX]+\\. .*[^.,;:])");
    private static final Pattern SUBSECTION = Pattern.compile("[A-Z]\\. .*[^.,;:]");
    private static final int MAX_HEADING_LENGTH = 200;

    /** Below this width a line was not wrapped by anything; it ends where its author ended it. */
    private static final int MIN_WRAP_WIDTH = 40;

    /** How many lines make a page in a text that does not mark its pages. */
    static final int LINES_PER_PAGE = 60;

    private static final Pattern PAGE_NUMBER = Pattern.compile("\\[\\[Page (\\w+)]]");

    /** One paragraph, heading, list item, table or page mark, and the source line it starts on. */
    private record Block(String md, int line) {
        boolean isItem() { return md.startsWith("- "); }
        boolean isTable() { return md.startsWith("```"); }
        boolean isPageMark() { return PAGE_MARK.matcher(md).matches(); }
        /** Whether this only makes sense with what comes after it. */
        boolean leadsIn() { return md.startsWith("#") || md.endsWith(":"); }
    }

    /**
     * Some consecutive pages of a text.
     *
     * @param from  the first page, counted from 0
     * @param to    the page after the last one
     * @param label the pages as the text itself numbers them, such as {@code 74969-74978}
     */
    record Part(int from, int to, String label, String markdown) {}

    /** Returns {@code text} as Markdown, without frontmatter. */
    static String convert(String text) {
        return join(blocks(normalize(text)));
    }

    /**
     * Converts {@code text} and divides it into parts of about {@code pagesPerPart} pages. A page
     * starts at a {@code [[Page N]]} mark, or every {@link #LINES_PER_PAGE} lines in a text without
     * such marks.
     *
     * <p>A page rarely ends where a paragraph does, so a page only says roughly where to divide. The
     * place itself is always between two paragraphs, and never inside a list or a table, or right
     * after a heading or a line that ends with a colon.
     */
    static List<Part> split(String text, int pagesPerPart) {
        List<String> lines = normalize(text);
        List<Block> blocks = blocks(lines);
        List<Integer> starts = new ArrayList<>();   // the block each page starts at
        List<String> numbers = new ArrayList<>();
        for (int b = 0; b < blocks.size(); b++) {
            if (blocks.get(b).isTable()) continue;
            Matcher mark = PAGE_NUMBER.matcher(blocks.get(b).md());
            while (mark.find()) {
                starts.add(blocks.get(b).isPageMark() ? b : b + 1);
                numbers.add(mark.group(1));
            }
        }
        if (starts.size() < 2) {
            starts.clear();
            numbers.clear();
            for (int b = 0; b < blocks.size(); b++) {
                while (blocks.get(b).line() >= starts.size() * LINES_PER_PAGE) {
                    starts.add(b);
                    numbers.add(String.valueOf(starts.size()));
                }
            }
        }
        int pages = starts.size();
        List<Part> parts = new ArrayList<>();
        int fromPage = 0;
        int fromBlock = 0;
        for (int page = pagesPerPart; page < pages; page += pagesPerPart) {
            int cut = cutNear(blocks, starts.get(page));
            if (cut <= fromBlock || cut >= blocks.size()) continue;
            parts.add(part(blocks.subList(fromBlock, cut), fromPage, page, numbers));
            fromPage = page;
            fromBlock = cut;
        }
        parts.add(part(blocks.subList(fromBlock, blocks.size()), fromPage, pages, numbers));
        return parts;
    }

    private static Part part(List<Block> blocks, int from, int to, List<String> numbers) {
        String label = numbers.isEmpty() ? ""
                : to - from == 1 ? numbers.get(from) : numbers.get(from) + "-" + numbers.get(to - 1);
        return new Part(from, to, label, join(blocks));
    }

    /** The block nearest to {@code b} that the text can be divided in front of. */
    private static int cutNear(List<Block> blocks, int b) {
        while (b < blocks.size() && isInside(blocks, b)) b++;
        while (b > 0 && b < blocks.size() && blocks.get(b - 1).leadsIn()) b--;
        return b;
    }

    /** Whether one list or one table goes on across the front of {@code b}, page marks aside. */
    private static boolean isInside(List<Block> blocks, int b) {
        int before = b - 1;
        while (before >= 0 && blocks.get(before).isPageMark()) before--;
        int after = b;
        while (after < blocks.size() && blocks.get(after).isPageMark()) after++;
        if (before < 0 || after >= blocks.size()) return false;
        Block x = blocks.get(before);
        Block y = blocks.get(after);
        return x.isItem() && y.isItem() || x.isTable() && y.isTable();
    }

    private static List<Block> blocks(List<String> lines) {
        boolean marksWraps = marksWraps(lines);
        if (marksWraps) {
            lines = inlinePageMarks(lines);
        }
        List<Block> out = new ArrayList<>();
        int i = 0;
        while (i < lines.size()) {
            if (lines.get(i).isBlank()) {
                i++;
                continue;
            }
            int end = i;
            while (end < lines.size() && !lines.get(end).isBlank()) end++;
            if (isColumns(lines.subList(i, end))) {
                // The header and the body of one table are separated by blank lines.
                int next = end;
                while (true) {
                    while (next < lines.size() && lines.get(next).isBlank()) next++;
                    int nextEnd = next;
                    while (nextEnd < lines.size() && !lines.get(nextEnd).isBlank()) nextEnd++;
                    if (next == nextEnd || !isColumns(lines.subList(next, nextEnd))) break;
                    end = nextEnd;
                    next = nextEnd;
                }
                out.add(new Block(fenced(lines.subList(i, end)), i));
            } else {
                addProse(lines.subList(i, end), i, marksWraps, out);
            }
            i = end;
        }
        return out;
    }

    private static String join(List<Block> out) {
        StringBuilder md = new StringBuilder();
        for (int k = 0; k < out.size(); k++) {
            if (k > 0) {
                // Neighbouring list items stay one list.
                boolean sameList = out.get(k).isItem() && out.get(k - 1).isItem();
                md.append(sameList ? "\n" : "\n\n");
            }
            md.append(out.get(k).md());
        }
        return md.isEmpty() ? "" : md.append('\n').toString();
    }

    /** Splits into lines, without control characters, tabs, or the margin every line shares. */
    private static List<String> normalize(String text) {
        List<String> lines = new ArrayList<>();
        for (String line : text.split("\\R", -1)) {
            lines.add(expandTabs(line).replaceAll("[\\p{Cntrl}\\uFEFF]", ""));
        }
        int margin = lines.stream().filter(l -> !l.isBlank())
                .mapToInt(TextMarkdown::indent).min().orElse(0);
        return margin == 0 ? lines
                : lines.stream().map(l -> l.isBlank() ? "" : l.substring(margin)).toList();
    }

    private static String expandTabs(String line) {
        if (line.indexOf('\t') < 0) return line;
        StringBuilder sb = new StringBuilder();
        for (char c : line.toCharArray()) {
            if (c == '\t') sb.append(" ".repeat(8 - sb.length() % 8));
            else sb.append(c);
        }
        return sb.toString();
    }

    /** Whether this text leaves a space at the end of the lines it wrapped. */
    private static boolean marksWraps(List<String> lines) {
        int marked = 0;
        int followed = 0;
        for (int i = 0; i + 1 < lines.size(); i++) {
            String next = lines.get(i + 1);
            if (lines.get(i).isBlank() || next.isBlank() || indent(next) > 0) continue;
            followed++;
            if (lines.get(i).endsWith(" ")) marked++;
        }
        return marked * 2 > followed;
    }

    /**
     * Puts a page mark that fell inside a sentence into that sentence. The mark stands between
     * blank lines, which would otherwise cut the paragraph in two.
     */
    private static List<String> inlinePageMarks(List<String> lines) {
        List<String> out = new ArrayList<>();
        int i = 0;
        while (i < lines.size()) {
            String line = lines.get(i);
            if (PAGE_MARK.matcher(line.strip()).matches()) {
                int before = out.size() - 1;
                while (before >= 0 && out.get(before).isBlank()) before--;
                int after = i + 1;
                while (after < lines.size() && lines.get(after).isBlank()) after++;
                if (before >= 0 && after < lines.size() && continues(out.get(before), lines.get(after))) {
                    out.subList(before + 1, out.size()).clear();
                    out.set(before, out.get(before).stripTrailing() + " ");
                    out.add(line.strip() + " ");
                    i = after;
                    continue;
                }
            }
            out.add(line);
            i++;
        }
        return out;
    }

    /**
     * Whether {@code next}, after a page mark, goes on with the sentence {@code line} left open. The
     * last line of a page carries no space at its end, so the two lines themselves have to tell.
     */
    private static boolean continues(String line, String next) {
        char first = next.charAt(0);
        if (Character.isLowerCase(first)) return true;
        boolean open = !line.stripTrailing().matches(".*[.:;!?]") || line.stripTrailing().matches(".*\\b[A-Z]\\.");
        return open && (Character.isDigit(first) || first == '(' || first == '`');
    }

    /** Whether a run of non-blank lines only makes sense with its columns kept. */
    private static boolean isColumns(List<String> block) {
        boolean inItem = false;
        int deep = 0;
        for (String line : block) {
            int indent = indent(line);
            String body = line.strip();
            if (ITEM.matcher(body).lookingAt()) {
                inItem = true;
                continue;
            }
            if (COLUMNS.matcher(body).find()) return true;
            // Four spaces open a paragraph; any other indent is a position on the page, unless it
            // aligns the second line of a list item.
            if (indent > 0 && indent != 4 && !inItem) {
                deep++;
            }
            if (indent == 0) inItem = false;
        }
        return deep > 0;
    }

    private static String fenced(List<String> block) {
        StringBuilder sb = new StringBuilder();
        for (String line : block) {
            sb.append(line.replaceAll("</?su[bp]>", "").stripTrailing()).append('\n');
        }
        String fence = "```";
        while (sb.indexOf(fence) >= 0) fence += "`";
        return fence + "text\n" + sb + fence;
    }

    /** Splits one run of non-blank lines into its paragraphs and adds each to {@code out}. */
    private static void addProse(List<String> block, int firstLine, boolean marksWraps, List<Block> out) {
        int width = MIN_WRAP_WIDTH;
        for (String line : block) width = Math.max(width, line.stripTrailing().length());

        List<String> paragraphs = new ArrayList<>();
        List<Boolean> indented = new ArrayList<>();
        List<Integer> starts = new ArrayList<>();
        StringBuilder current = null;
        boolean inItem = false;
        for (int i = 0; i < block.size(); i++) {
            String line = block.get(i);
            String body = line.strip();
            boolean item = ITEM.matcher(body).lookingAt();
            boolean opens = current == null || item || RULE.matcher(body).matches()
                    || (indent(line) >= 4 && !inItem)
                    || (!marksWraps && NUMBERED.matcher(body).matches())
                    || endsHere(block.get(i - 1), body, marksWraps, width);
            if (opens) {
                if (current != null) paragraphs.add(current.toString());
                current = new StringBuilder(body);
                indented.add(indent(line) > 0);
                starts.add(firstLine + i);
                inItem = item;
            } else {
                current.append(joint(block.get(i - 1), body)).append(body);
            }
        }
        paragraphs.add(current.toString());

        for (int i = 0; i < paragraphs.size(); i++) {
            addParagraph(paragraphs.get(i).replaceAll(" {2,}", " "),
                    indented.get(i), paragraphs.size() == 1, starts.get(i), out);
        }
    }

    /** Whether {@code line} ends where its author meant it to, rather than at the page's edge. */
    private static boolean endsHere(String line, String next, boolean marksWraps, int width) {
        String body = line.strip();
        if (RULE.matcher(body).matches()) return true;
        if (marksWraps) return !line.endsWith(" ") && !breaksWord(body);
        if (isCjk(body.charAt(body.length() - 1)) || isCjk(next.charAt(0))) {
            // No spaces to break at: a line stops at the edge, give or take the punctuation that
            // may not begin the next one.
            return line.stripTrailing().length() + 3 < width;
        }
        int space = next.indexOf(' ');
        int word = space < 0 ? next.length() : space;
        return line.stripTrailing().length() + 1 + word <= width;
    }

    /** What stood between two lines before the text was wrapped: a space, or nothing. */
    private static String joint(String line, String next) {
        String body = line.strip();
        char last = body.charAt(body.length() - 1);
        if (!line.endsWith(" ") && breaksWord(body)) return "";
        return isCjk(last) && isCjk(next.charAt(0)) ? "" : " ";
    }

    /** Whether a line stops inside a compound: {@code non-}, {@code transmit/}. */
    private static boolean breaksWord(String body) {
        int n = body.length();
        return n > 1 && (body.charAt(n - 1) == '-' || body.charAt(n - 1) == '/')
                && !Character.isWhitespace(body.charAt(n - 2));
    }

    private static boolean isCjk(char c) {
        return c >= '\u3000' && c <= '\u9FFF' || c >= '\uF900' && c <= '\uFAFF' || c >= '\uFF00' && c <= '\uFFEF';
    }

    private static void addParagraph(String text, boolean indented, boolean alone, int line, List<Block> out) {
        if (RULE.matcher(text).matches()) {
            out.add(new Block("---", line));
            return;
        }
        Matcher item = ITEM.matcher(text);
        if (item.lookingAt()) {
            out.add(new Block("- " + escape(text.substring(item.end())), line));
            return;
        }
        if (!indented) {
            Matcher label = LABEL.matcher(text);
            if (label.matches()) {
                out.add(new Block("## " + label.group(1), line));
                if (label.group(2) != null && !label.group(2).isBlank()) {
                    out.add(new Block(escape(label.group(2).strip()), line));
                }
                return;
            }
            int level = alone && text.length() <= MAX_HEADING_LENGTH ? headingLevel(text) : 0;
            if (level > 0) {
                out.add(new Block("#".repeat(level) + " " + escape(text), line));
                return;
            }
        }
        out.add(new Block(escape(text), line));
    }

    private static int headingLevel(String text) {
        if (PART.matcher(text).matches()) return 2;
        if (SECTION.matcher(text).matches()) return 3;
        if (SUBSECTION.matcher(text).matches()) return 4;
        return 0;
    }

    /**
     * Escapes what Markdown (and html-saurus's {@code $...$} math) would interpret. {@code <sub>}
     * and {@code <sup>} are let through: that is how they arrive here from the source HTML.
     */
    static String escape(String text) {
        String s = text
                .replace("\\", "\\\\").replace("`", "\\`").replace("*", "\\*")
                .replace("~", "\\~").replace("$", "\\$")
                .replaceAll("&(?=#?\\w+;)", "&amp;")
                .replaceAll("<(?!/?su[bp]>)", "&lt;")
                .replaceAll("(?<![A-Za-z0-9])_|_(?![A-Za-z0-9])", "\\\\_")
                .replaceAll("](?=[(\\[:])", "\\\\]");
        // Only at the start of a line: a list number, a heading, a quotation, a list or an admonition.
        return s.replaceFirst("^(\\d{1,9})([.)])(?=\\s|$)", "$1\\\\$2")
                .replaceFirst("^(?=[#>+-]|:::)", "\\\\");
    }

    private static int indent(String line) {
        int n = 0;
        while (n < line.length() && line.charAt(n) == ' ') n++;
        return n;
    }
}
