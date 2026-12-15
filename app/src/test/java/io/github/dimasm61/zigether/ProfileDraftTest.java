package io.github.dimasm61.zigether;

import org.junit.Test;
import java.io.*;
import java.lang.reflect.*;
import java.nio.file.Files;
import static org.junit.Assert.*;

public class ProfileDraftTest {
    @Test public void duplicatePreservesEverySettingExceptIdentityAndFileOwnership() throws Exception {
        Profile src = new Profile();
        for (Field f : Profile.class.getFields()) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            if (f.getType() == String.class) f.set(src, f.getName());
            if (f.getType() == int.class) f.setInt(src, 117);
            if (f.getType() == boolean.class) f.setBoolean(src, !f.getBoolean(src));
        }
        Profile copy = Profiles.duplicateFields(src, "p2", "profile-2");
        for (Field f : Profile.class.getFields()) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            Object expected = f.get(src);
            switch (f.getName()) {
                case "id": expected = "p2"; break;
                case "name": expected = "profile-2"; break;
                case "autoconnect": expected = false; break;
                case "keyPath": case "certPath": expected = ""; break;
            }
            assertEquals(f.getName(), expected, f.get(copy));
        }
    }

    @Test public void cancelAndFailedReadsLeaveOriginalUntouched() throws Exception {
        File dir = Files.createTempDirectory("profile-draft").toFile();
        File original = new File(dir, "client-key.pem");
        byte[] before = {1, 2, 3};
        Files.write(original.toPath(), before);
        try {
            File replacement = PemFiles.stage(dir, new ByteArrayInputStream(new byte[]{4}));
            assertFalse(original.equals(replacement));
            assertTrue(replacement.delete()); // discard draft
            try {
                PemFiles.stage(dir, new InputStream() {
                    public int read() throws IOException { throw new IOException("provider failed"); }
                });
                fail();
            } catch (IOException expected) { }
            try {
                PemFiles.stage(dir, new ByteArrayInputStream(new byte[PemFiles.LIMIT + 1]));
                fail();
            } catch (IOException expected) { }
            assertArrayEquals(before, Files.readAllBytes(original.toPath()));
            assertArrayEquals(new String[]{original.getName()}, dir.list());
        } finally { original.delete(); dir.delete(); }
    }
}
