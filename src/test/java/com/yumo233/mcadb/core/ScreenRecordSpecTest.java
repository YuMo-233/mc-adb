package com.yumo233.mcadb.core;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 步骤 5：录屏产物的纯参数与 manifest 形状（{@code client.screenRecord}）。
 *
 * <p>只验证 {@link ScreenRecordSpec}，不启动 Minecraft、不写真实帧目录。
 */
class ScreenRecordSpecTest {

    @Test
    @DisplayName("manifest.json 六个字段齐全：fps/requestedSeconds/frames/durationMs/width/height")
    void manifestHasAllContractFields() {
        Map<String, Object> manifest = ScreenRecordSpec.manifest(5, 10, 50, 10_000L, 1920, 1080);
        for (String key : new String[]{"fps", "requestedSeconds", "frames", "durationMs", "width", "height"}) {
            assertTrue(manifest.containsKey(key), "manifest 缺字段 " + key);
        }
        assertEquals(5, manifest.get("fps"));
        assertEquals(10, manifest.get("requestedSeconds"));
        assertEquals(50, manifest.get("frames"));
        assertEquals(10_000L, manifest.get("durationMs"));
        assertEquals(1920, manifest.get("width"));
        assertEquals(1080, manifest.get("height"));
    }

    @Test
    @DisplayName("fps 上限 10、时长上限 30，越界被夹到边界")
    void clampsToSpecLimits() {
        assertEquals(10, ScreenRecordSpec.clampFps(11));
        assertEquals(10, ScreenRecordSpec.clampFps(10));
        assertEquals(1, ScreenRecordSpec.clampFps(0));
        assertEquals(30, ScreenRecordSpec.clampSeconds(99));
        assertEquals(30, ScreenRecordSpec.clampSeconds(30));
        assertEquals(5 * 30, ScreenRecordSpec.framesFor(5, 30), "帧数 = fps × 秒数");
    }

    @Test
    @DisplayName("帧目录名带 mcadb-frames- 前缀，帧文件名 frame-00001.png")
    void frameNamesFollowConvention() {
        String dir = ScreenRecordSpec.frameDirName(1_700_000_000_000L);
        assertTrue(dir.startsWith("mcadb-frames-"), "帧目录名必须带 mcadb-frames- 前缀");
        assertEquals("frame-00001.png", ScreenRecordSpec.frameFileName(1));
        assertEquals("frame-00030.png", ScreenRecordSpec.frameFileName(30));
    }

    @Test
    @DisplayName("从 PNG 的 IHDR 读出宽高，非法 PNG 返回 null")
    void readsPngSizeOrNull() {
        byte[] png = new byte[24];
        png[0] = (byte) 0x89; png[1] = 0x50; png[2] = 0x4E; png[3] = 0x47;
        png[12] = 'I'; png[13] = 'H'; png[14] = 'D'; png[15] = 'R';
        png[16] = 0; png[17] = 0; png[18] = 0x07; png[19] = 0x80;   // 1920
        png[20] = 0; png[21] = 0; png[22] = 0x04; png[23] = 0x38;   // 1080
        int[] size = ScreenRecordSpec.pngSize(png);
        assertEquals(1920, size[0]);
        assertEquals(1080, size[1]);
        assertNull(ScreenRecordSpec.pngSize(new byte[]{1, 2, 3}));
    }
}