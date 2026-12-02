package app.switter;

import okhttp3.HttpUrl;
import org.json.JSONArray;
import org.json.JSONObject;

import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class AccountTransfer {
    private static final byte[] MAGIC = {'S', 'W', 'I', 'T', 'T', 'E', 'R', 1};
    private static final int SALT_BYTES = 32, NONCE_BYTES = 12, TAG_BYTES = 16;
    private static final int HEADER_BYTES = MAGIC.length + SALT_BYTES + NONCE_BYTES;
    private static final int MAX_FILE_BYTES = 4 * 1024 * 1024;
    private static final int MAX_BLOGS = 5000;
    private static final int MIN_PASSWORD_LENGTH = 10;
    private static final int MAX_PASSWORD_LENGTH = 256;

    final String ownId;
    final List<Blog> blogs;

    private AccountTransfer(String ownId, List<Blog> blogs) {
        this.ownId = ownId;
        this.blogs = Collections.unmodifiableList(blogs);
    }

    static AccountTransfer snapshot(String ownId, List<Blog> blogs) {
        List<Blog> copies = new ArrayList<>();
        for (Blog original : blogs) {
            Blog copy = new Blog(original.json());
            if (!copy.id.equals(ownId)) {
                clearCredentials(copy);
            }
            copies.add(copy);
        }
        return new AccountTransfer(ownId, copies);
    }

    private static void clearCredentials(Blog blog) {
        blog.admin = "";
        blog.login = "";
        blog.password = "";
    }

    static boolean validPassword(String password) {
        int characters = password.codePointCount(0, password.length());
        return characters >= MIN_PASSWORD_LENGTH && characters <= MAX_PASSWORD_LENGTH && !Content.blank(password);
    }

    Blog own() {
        for (Blog blog : blogs) {
            if (blog.id.equals(ownId)) {
                return blog;
            }
        }
        return null;
    }

    void write(OutputStream destination, char[] password) throws Exception {
        JSONArray entries = new JSONArray();
        for (Blog blog : blogs) {
            entries.put(blog.json());
        }
        if (entries.length() > MAX_BLOGS) {
            throw new IOException("Too many blogs");
        }
        byte[] plaintext = new JSONObject().put("ownId", ownId).put("blogs", entries)
            .toString().getBytes(StandardCharsets.UTF_8);
        try {
            if (plaintext.length > MAX_FILE_BYTES - HEADER_BYTES - TAG_BYTES) {
                throw new IOException("Account export is too large");
            }
            byte[] header = new byte[HEADER_BYTES];
            new SecureRandom().nextBytes(header);
            System.arraycopy(MAGIC, 0, header, 0, MAGIC.length);
            byte[] encrypted = cipher(Cipher.ENCRYPT_MODE, password, header).doFinal(plaintext);
            destination.write(header);
            destination.write(encrypted);
        } finally {
            Arrays.fill(plaintext, (byte) 0);
        }
    }

    static AccountTransfer read(InputStream source, char[] password) throws Exception {
        byte[] input = Network.read(source, MAX_FILE_BYTES);
        if (input.length <= HEADER_BYTES + TAG_BYTES
            || !Arrays.equals(MAGIC, Arrays.copyOf(input, MAGIC.length))) {
            throw new IOException("Unsupported account file");
        }
        byte[] header = Arrays.copyOf(input, HEADER_BYTES);
        byte[] plaintext = cipher(Cipher.DECRYPT_MODE, password, header)
            .doFinal(input, HEADER_BYTES, input.length - HEADER_BYTES);
        try {
            JSONObject data = new JSONObject(new String(plaintext, StandardCharsets.UTF_8));
            String owner = data.getString("ownId");
            JSONArray entries = data.getJSONArray("blogs");
            if (entries.length() > MAX_BLOGS) {
                throw new IOException("Too many blogs");
            }
            List<Blog> blogs = new ArrayList<>();
            Set<String> ids = new HashSet<>();
            Set<HttpUrl> urls = new HashSet<>();
            for (int i = 0; i < entries.length(); i++) {
                JSONObject entry = entries.getJSONObject(i);
                String id = entry.getString("id");
                Blog blog = new Blog(entry);
                boolean isOwner = owner.equals(id);
                if (!isOwner) {
                    clearCredentials(blog);
                }
                blog.validate(isOwner);
                if (Content.blank(id) || !ids.add(id) || !urls.add(Blog.requireUrl(blog.url))) {
                    throw new IOException("Invalid or duplicate blog");
                }
                blogs.add(blog);
            }
            if (!owner.isEmpty() && !ids.contains(owner)) {
                throw new IOException("Invalid owner");
            }
            return new AccountTransfer(owner, blogs);
        } finally {
            Arrays.fill(plaintext, (byte) 0);
        }
    }

    private static Cipher cipher(int mode, char[] password, byte[] header)
        throws GeneralSecurityException {
        byte[] salt = Arrays.copyOfRange(header, MAGIC.length, MAGIC.length + SALT_BYTES);
        PBEKeySpec spec = new PBEKeySpec(password, salt, 600_000, 256);
        try {
            byte[] key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec).getEncoded();
            try {
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(mode, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(TAG_BYTES * 8, header, MAGIC.length + SALT_BYTES, NONCE_BYTES));
                cipher.updateAAD(header);
                return cipher;
            } finally {
                Arrays.fill(key, (byte) 0);
            }
        } finally {
            spec.clearPassword();
        }
    }
}
