package app.switter;

import org.jsoup.nodes.Entities;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

final class BlogExport {
    private BlogExport() {}

    static void write(Network network, Blog blog, boolean withArchives, File destination,
                      File htmlFile, String language, String published, String archived)
        throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(destination)))) {
            Map<String, String> media = new HashMap<>();
            try (Writer html = new OutputStreamWriter(new FileOutputStream(htmlFile), StandardCharsets.UTF_8)) {
                html.write("<!doctype html><html lang=\"" + Entities.escape(language) + "\"><head>"
                    + "<meta charset=\"UTF-8\"><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">"
                    + "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; img-src 'self' file:; style-src 'unsafe-inline'\">"
                    + "<title>" + Entities.escape(blog.name) + "</title>"
                    + "<style>body{max-width:48rem;margin:2rem auto;padding:0 1rem;font:1rem/1.6 system-ui}"
                    + "article{border-block-start:1px solid #888;padding:1rem 0;overflow-wrap:anywhere}"
                    + "img{max-width:100%;height:auto}</style></head><body>"
                    + "<h1 dir=\"auto\">" + Entities.escape(blog.name) + "</h1>"
                    + "<p>" + link(blog.url, blog.url) + "</p>");
                section(network, blog, html, zip, media, published, network.posts(blog));
                if (withArchives) {
                    html.write("<h2 dir=\"auto\">" + Entities.escape(archived) + "</h2>");
                    for (String url : network.archives(blog)) {
                        checkInterrupted();
                        List<String> path = Blog.requireUrl(url).pathSegments();
                        section(network, blog, html, zip, media, path.get(path.size() - 1),
                            network.archive(blog, url));
                    }
                }
                html.write("</body></html>");
            }
            zip.putNextEntry(new ZipEntry("index.html"));
            try (InputStream page = new FileInputStream(htmlFile)) {
                byte[] buffer = new byte[16 * 1024];
                int count;
                while ((count = page.read(buffer)) != -1) {
                    checkInterrupted();
                    zip.write(buffer, 0, count);
                }
            }
            zip.closeEntry();
        }
    }

    private static void section(Network network, Blog blog, Writer html, ZipOutputStream zip,
                                Map<String, String> media, String title, List<Post> posts) throws IOException {
        html.write("<section><h3 dir=\"auto\">" + Entities.escape(title) + "</h3>");
        for (Post post : posts) {
            checkInterrupted();
            html.write("<article dir=\"auto\"><h4>" + Entities.escape(post.title) + "</h4>");
            if (post.timestamp != 0) {
                String date = Instant.ofEpochMilli(post.timestamp).toString();
                html.write("<p><time datetime=\"" + date + "\">" + date + "</time></p>");
            }
            if (!post.image.isEmpty()) {
                String path = media.get(post.image);
                if (path == null) {
                    Network.Page image = network.get(blog, post.image, Network.MAX_IMAGE);
                    path = "media/" + (media.size() + 1) + "." + Network.extension(image.mime);
                    zip.putNextEntry(new ZipEntry(path));
                    zip.write(image.bytes);
                    zip.closeEntry();
                    media.put(post.image, path);
                }
                html.write("<img src=\"" + path + "\" alt=\"\">");
            }
            String source = Blog.requireUrl(post.source).newBuilder().fragment(null).build().toString();
            html.write("<div>" + (post.html ? Content.safe(post.content) : Content.render(post.content)) + "</div>");
            html.write("<p>" + link(source, source) + "</p></article>");
        }
        html.write("</section>");
    }

    private static String link(String url, String caption) {
        String safeUrl = Blog.requireUrl(url).toString();
        return "<a href=\"" + Entities.escape(safeUrl) + "\">" + Entities.escape(caption) + "</a>";
    }

    private static void checkInterrupted() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException();
        }
    }
}
