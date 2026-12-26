package dev.local.sunwindowdemo;

import android.graphics.Path;
import android.graphics.RectF;

import io.relimus.zflow.contracts.EngineKeys;
import org.junit.Test;

import java.lang.reflect.Field;

import static org.junit.Assert.*;

/** 贴边把手形状解析、系统蒙版回退与开关切换。 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner.class)
@org.robolectric.annotation.Config(sdk=35,manifest=org.robolectric.annotation.Config.NONE)
public class EdgeIconTest {

    private static Object field(EdgeIcon icon, String name) throws Exception {
        Field field = EdgeIcon.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(icon);
    }

    private static RectF bounds(Path path) {
        RectF bounds = new RectF();
        path.computeBounds(bounds, true);
        return bounds;
    }

    @Test public void parsesViewportPathsAndRejectsMalformedInput() {
        Path circle = EdgeIcon.parseMask(EngineKeys.CIRCLE_MASK);
        assertNotNull(circle);
        assertEquals(100f, bounds(circle).width(), .01f);

        Path square = EdgeIcon.parseMask("M0 0 L100 0 L100 100 L0 100 Z");
        assertNotNull(square);
        assertEquals(100f, bounds(square).width(), .01f);
        assertEquals(100f, bounds(square).height(), .01f);

        assertNull("空轮廓不能当成蒙版", EdgeIcon.parseMask("M0 0 Z"));
        assertNull("非路径字符", EdgeIcon.parseMask("M0 0 L100 0 <script>"));
        assertNull("超出 100×100 视口", EdgeIcon.parseMask("M0 0 L1000 0 L1000 1000 Z"));
        assertNull("空值", EdgeIcon.parseMask(null));
        assertNull("超长路径", EdgeIcon.parseMask("M0 0" + " L1 1".repeat(1000) + " Z"));
    }

    @Test public void missingSnapshotFallsBackToSystemMask() throws Exception {
        EdgeIcon icon = new EdgeIcon();
        icon.update(null, 60, true);
        Path mask = (Path) field(icon, "mask");
        assertNotNull("无桌面快照时仍要有可绘制轮廓", mask);
        assertEquals(60f, bounds(mask).width(), 1f);
        assertEquals(60f, bounds(mask).height(), 1f);
    }

    @Test public void switchOffRestoresLegacyStateAndSwitchOnRebuildsMask() throws Exception {
        EdgeIcon icon = new EdgeIcon();
        icon.update(EngineKeys.CIRCLE_MASK, 60, true);
        assertNotNull(field(icon, "mask"));
        assertEquals(true, field(icon, "shapeSync"));

        icon.update(EngineKeys.CIRCLE_MASK, 60, false);
        assertNull("关闭后不再使用桌面轮廓", field(icon, "mask"));
        assertEquals(false, field(icon, "shapeSync"));

        icon.update(EngineKeys.CIRCLE_MASK, 60, true);
        assertEquals(true, field(icon, "shapeSync"));
        assertEquals(60f, bounds((Path) field(icon, "mask")).width(), 1f);
    }
}
