package io.github.chenyouxin8.chenaiagent.quality;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class QualityImageStoreTest {

    @Test
    void rejectsContentThatDoesNotMatchExtension(@TempDir Path dir) {
        QualityImageStore store = new QualityImageStore(dir.toString());
        MockMultipartFile fake = new MockMultipartFile(
                "file", "fake.png", "image/png", "not-an-image".getBytes(StandardCharsets.UTF_8));

        assertThrows(IllegalArgumentException.class, () -> store.save(fake));
    }

    @Test
    void acceptsFileWithValidPngSignature(@TempDir Path dir) {
        QualityImageStore store = new QualityImageStore(dir.toString());
        byte[] png = new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0};
        MockMultipartFile file = new MockMultipartFile("file", "ok.png", "image/png", png);

        QualityImageStore.StoredImage stored = store.save(file);

        assertEquals("ok.png", stored.originalName());
    }
}
