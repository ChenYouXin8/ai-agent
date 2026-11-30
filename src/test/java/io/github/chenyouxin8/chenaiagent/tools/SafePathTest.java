package io.github.chenyouxin8.chenaiagent.tools;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 路径守卫：这是「任意文件读写」的唯一防线，必须逐条钉死。
 */
class SafePathTest {

    @TempDir
    Path base;

    @Test
    void normalNameStaysInsideBase() {
        Path resolved = SafePath.resolve(base.toString(), "report.pdf");
        assertEquals(base.resolve("report.pdf").toAbsolutePath().normalize(), resolved);
    }

    @Test
    void nestedNameIsAllowed() {
        Path resolved = SafePath.resolve(base.toString(), "sub/dir/report.pdf");
        assertTrue(resolved.startsWith(base.toAbsolutePath().normalize()));
    }

    @Test
    void parentTraversalIsRejected() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> SafePath.resolve(base.toString(), "../.env"));
        assertTrue(error.getMessage().contains("禁止访问目标目录之外"), error.getMessage());
    }

    @Test
    void deepTraversalIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> SafePath.resolve(base.toString(), "../../../etc/passwd"));
        assertThrows(IllegalArgumentException.class,
                () -> SafePath.resolve(base.toString(), "a/../../b.txt"));
    }

    @Test
    void absolutePathIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> SafePath.resolve(base.toString(), "/etc/passwd"));
    }

    @Test
    void blankNameIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> SafePath.resolve(base.toString(), "  "));
        assertThrows(IllegalArgumentException.class, () -> SafePath.resolve(base.toString(), null));
    }

    @Test
    void nullByteIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> SafePath.resolve(base.toString(), "report.pdf\u0000.png"));
    }
}
