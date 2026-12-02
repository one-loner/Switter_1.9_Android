package app.switter;

import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.List;
import java.util.zip.ZipFile;

import static org.junit.Assert.*;

public class TransferTest {
    @Rule public TemporaryFolder files = new TemporaryFolder();

    private Blog blog(String url) {
        Blog blog = new Blog();
        blog.url = url;
        blog.name = "Блог & новости";
        blog.zone = "Europe/Moscow";
        return blog;
    }

    @Test public void accountBackupRoundTripAndIntegrity() throws Exception {
        Blog owner = blog("https://own.example/blog/");
        owner.admin = "admin.php";
        owner.login = "owner";
        owner.password = "excluded-from-plaintext";
        Blog subscription = blog("http://subscription.example/");
        subscription.proxy = true;
        subscription.proxyHost = "127.0.0.1";
        subscription.proxyPort = 9150;
        subscription.password = "credentials-are-not-used-for-subscriptions";
        char[] password = "Portable password 123".toCharArray();

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        AccountTransfer.snapshot(owner.id, Arrays.asList(owner, subscription)).write(bytes, password);
        byte[] encrypted = bytes.toByteArray();
        assertFalse(new String(encrypted, StandardCharsets.ISO_8859_1).contains(owner.password));
        AccountTransfer restored = AccountTransfer.read(new ByteArrayInputStream(encrypted), password);
        assertEquals(owner.json().toString(), restored.own().json().toString());
        assertEquals(9150, restored.blogs.get(1).proxyPort);
        assertEquals("", restored.blogs.get(1).password);

        byte[] damaged = encrypted.clone();
        damaged[damaged.length - 1] ^= 1;
        assertThrows(GeneralSecurityException.class, () -> AccountTransfer.read(new ByteArrayInputStream(damaged), password));
        assertThrows(GeneralSecurityException.class, () -> AccountTransfer.read(new ByteArrayInputStream(encrypted), "Wrong password 123".toCharArray()));
    }

    @Test public void exportsSubscriptionPostsAndArchivesToOfflineZip() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setBody("[{\"id\":\"p\",\"title\":\"Curr & ent\",\"content\":\"**text**\",\"image\":\"p.png\",\"created_at\":\"2026-11-19 11:00:00\"}]"));
            server.enqueue(new MockResponse().setHeader("Content-Type", "image/png").setBody("image bytes"));
            server.enqueue(new MockResponse().setBody("<a href='2026.html'>Archive</a>"));
            server.enqueue(new MockResponse().setBody("<article class=post><h2>Archived title</h2><p>Old entry</p></article>"
                + "<article class=post><h2>Archived title</h2><p>Another old entry</p></article>"));
            Blog blog = blog(server.url("/blog/").toString());
            File destination = files.newFile("posts.zip");
            Network network = new Network();
            try {
                BlogExport.write(network, blog, true, destination, files.newFile(), "en", "Published", "Archives");
            } finally {
                network.clear();
            }
            try (ZipFile zip = new ZipFile(destination)) {
                String html = new String(Network.read(zip.getInputStream(zip.getEntry("index.html")), 65536), StandardCharsets.UTF_8);
                assertTrue(html.contains("Curr &amp; ent"));
                assertTrue(html.contains("Old entry"));
                assertTrue(html.contains("Another old entry"));
                assertTrue(html.contains("<b>text</b>"));
                assertTrue(html.contains("2026-11-19T08:00:00Z"));
                assertTrue(html.contains("src=\"media/1.png\""));
                assertEquals("image bytes", new String(Network.read(zip.getInputStream(zip.getEntry("media/1.png")), 1024), StandardCharsets.UTF_8));
            }
            assertEquals("/blog/posts.json", server.takeRequest().getPath());
            assertEquals("/blog/uploads/p.png", server.takeRequest().getPath());
            assertEquals("/blog/archive/", server.takeRequest().getPath());
            assertEquals("/blog/archive/2026.html", server.takeRequest().getPath());
        }
    }

    @Test public void emptyAndLocalizedServerPagesRecognizeOnlyPosts() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setBody(""));
            Blog blog = blog(server.url("/blog/").toString());
            Network network = new Network();
            try {
                assertTrue(network.posts(blog).isEmpty());
                assertEquals(1, server.getRequestCount());
                String header = "<html lang=ar dir=rtl><div class=page><div class=container>"
                    + "<article class=at><h1>Blog</h1></article><article class=pi><h4>Description</h4></article>"
                    + "<article class=p><h2>Welcome</h2><p class=pg>About</p></article>";
                assertTrue(Content.html(blog, header + "</div></div>").isEmpty());
                List<Post> posts = Content.html(blog, header
                    + "<article class=p><h2>Post</h2><p>13:30 19.11.2026</p><p class=pg>Body</p></article><hr></div></div>");
                assertEquals(1, posts.size());
                assertEquals("Post", posts.get(0).title);
            } finally {
                network.clear();
            }
        }
    }

    @Test public void adminUsesTheOperationFormTokenAfterServerSettings() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            String page = "<form><input name=csrf_token value=settings-token><input name=action value=language></form>"
                + "<form><input name=csrf_token value=publish-token><input name=action value=add></form>"
                + "<form><input name=csrf_token value=delete-token><input name=action value=delete></form>"
                + "<form><input name=csrf_token value=archive-token><input name=action value=archive></form>";
            for (int i = 0; i < 3; i++) {
                server.enqueue(new MockResponse().setBody(page));
                server.enqueue(new MockResponse().setResponseCode(302).addHeader("Location", "/blog/admin.php"));
            }
            Blog blog = blog(server.url("/blog/").toString());
            blog.admin = "admin.php";
            Network network = new Network();
            try {
                network.publish(blog, "Title", "Text", null, "");
                network.action(blog, "delete", "abc");
                network.action(blog, "archive", "");
                for (String token : new String[]{"publish-token", "delete-token", "archive-token"}) {
                    assertEquals("GET", server.takeRequest().getMethod());
                    String request = server.takeRequest().getBody().readUtf8();
                    assertTrue(request.contains(token));
                    assertFalse(request.contains("settings-token"));
                }
            } finally {
                network.clear();
            }
        }
    }
}
