package com.scivicslab.htmlsaurus;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The search over all projects and languages, asked for a document id. */
class DocIdSearchApiTest {

    @TempDir
    Path works;

    @Test
    void theDocumentComesFirstThenThoseThatCiteItInEitherLanguage() throws Exception {
        Path alpha = project("alpha");
        for (int i = 0; i < 40; i++) {
            page(alpha.resolve("docs"), "Note" + i + "_261021_oo01", "oo01 261021 の記録 " + i, "oo01 と 01 と 261021 と 4 を書いた。");
        }
        page(alpha.resolve("docs"), "Citing_261022_oo01", "引用", "FrameIpv4_261021_oo01 を参照する。");
        Path beta = project("beta");
        page(beta.resolve("docs"), "010_FrameIpv4_261021_oo01", "フレーム", "説明");
        page(beta.resolve("i18n/en/docusaurus-plugin-content-docs/current"), "Citing_261023_oo01", "Citing", "See FrameIpv4_261021_oo01.");
        for (Path p : List.of(alpha, beta)) {
            BuildStages.build(p.resolve("docs"), p.resolve("static-html"), false);
            BuildStages.reindexAll(p, false);
        }
        HttpServer http = new PortalServer(works, List.of(alpha, beta), 0, null, 0, BasePath.none(), null, false).start();
        try {
            var request = HttpRequest.newBuilder(URI.create("http://localhost:" + http.getAddress().getPort()
                    + "/api/search?q=FrameIpv4_261021_oo01")).build();
            String json = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString()).body();
            List<String> titles = new ArrayList<>();
            for (Matcher m = Pattern.compile("\"title\":\"([^\"]*)\"").matcher(json); m.find(); ) titles.add(m.group(1));
            assertEquals("フレーム", titles.getFirst(), titles.toString());
            assertEquals(List.of("Citing", "引用"), titles.stream().skip(1).sorted().toList());
        } finally {
            http.stop(0);
        }
    }

    private Path project(String name) throws IOException {
        Path dir = works.resolve(name);
        Files.createDirectories(dir.resolve("docs"));
        Files.writeString(dir.resolve("docusaurus.config.js"),
                "module.exports = { i18n: { defaultLocale: 'ja', locales: ['ja', 'en'] } };");
        return dir;
    }

    private static void page(Path docs, String name, String title, String body) throws IOException {
        Files.createDirectories(docs.resolve(name));
        Files.writeString(docs.resolve(name).resolve(name + ".md"),
                "---\nid: " + name.replaceFirst("^\\d{3}_", "") + "\ntitle: " + title + "\n---\n\n" + body + "\n");
    }
}
