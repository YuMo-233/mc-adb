package com.yumo233.mcadb.core;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 步骤 3：文件传输的远端路径安全（{@code mcadb push / pull}）。
 *
 * <p>只验证 {@link FileTransfer#resolve} 的穿越拒绝与越界拒绝，不碰 Minecraft。
 */
class FileTransferPathTest {

    @TempDir
    Path root;

    @Test
    @DisplayName("含 .. 的远端路径一律拒绝，code=PATH_ESCAPE 且 hint 非空")
    void rejectsParentTraversal() {
        for (String bad : new String[]{"../evil.txt", "data/../../evil.txt", "..\\evil.txt", "logs/../../x.bin"}) {
            FileTransfer.Rejected rejected = assertThrows(FileTransfer.Rejected.class,
                    () -> FileTransfer.resolve(root, bad), bad + " 必须被拒");
            assertEquals("PATH_ESCAPE", rejected.code());
            assertFalse(rejected.hint().isBlank(), "拒绝必须带下一步提示");
        }
    }

    @Test
    @DisplayName("绝对路径被拒，普通相对路径正常解析且落在 run/ 之内")
    void rejectsAbsoluteAndResolvesRelative() throws Exception {
        FileTransfer.Rejected absolute = assertThrows(FileTransfer.Rejected.class,
                () -> FileTransfer.resolve(root, "/etc/passwd"));
        assertEquals("PATH_ESCAPE", absolute.code());

        Path base = root.toAbsolutePath().normalize();
        Path inside = FileTransfer.resolve(root, "data/fixture.bin");
        assertTrue(inside.startsWith(base), "解析结果必须落在 run/ 之内");
        assertEquals("data/fixture.bin", base.relativize(inside).toString());
    }

    @Test
    @DisplayName("push 到穿越路径返回 ok:false 信封（code=PATH_ESCAPE），不写任何文件")
    void pushRejectsTraversalAsEnvelope() throws Exception {
        Path base = root.toAbsolutePath().normalize();
        Map<String, Object> out = FileTransfer.push(root, "../escape.bin", new byte[]{1, 2, 3});
        assertEquals(Boolean.FALSE, out.get("ok"), "穿越路径必须失败");
        Map<?, ?> error = (Map<?, ?>) out.get("error");
        assertEquals("PATH_ESCAPE", error.get("code"));
        assertTrue(error.get("hint").toString().length() > 0, "hint 不能为空");
        assertFalse(java.nio.file.Files.exists(base.getParent().resolve("escape.bin")),
                "拒绝时不得在 run/ 外写文件");
    }
}