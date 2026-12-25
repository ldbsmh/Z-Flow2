package dev.local.sunwindowdemo;

import android.content.Intent;

import org.junit.Test;

import java.util.ArrayList;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * 只有迷你窗、没有默认窗时引擎 state=idle，但 pinnedFrames 照样下发；
 * 宿主不能按 state 把它丢弃，否则 pinnedTasks 清空、前台检测把自家
 * 迷你窗当全屏前台（通知点击 foreground-same）。
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner.class)
@org.robolectric.annotation.Config(sdk=35,manifest=org.robolectric.annotation.Config.NONE)
public class SystemUiHostFramesTest {

    @Test
    public void idleFrameStillCarriesPinnedMinis() {
        Intent frame = new Intent().putExtra("state", "idle");
        ArrayList<Intent> pinned = new ArrayList<>();
        pinned.add(new Intent().putExtra("taskId", 42));
        pinned.add(new Intent().putExtra("taskId", 43));
        frame.putParcelableArrayListExtra("pinnedFrames", pinned);

        ArrayList<Intent> parsed = SystemUiHost.pinnedFramesOf(frame);
        assertEquals(2, parsed.size());
        assertEquals(42, parsed.get(0).getIntExtra("taskId", -1));
        assertEquals(43, parsed.get(1).getIntExtra("taskId", -1));
    }

    @Test
    public void singlePinnedFrameFallbackAndEmpty() {
        Intent single = new Intent().putExtra("state", "idle")
                .putExtra("pinnedFrame", new Intent().putExtra("taskId", 7));
        ArrayList<Intent> parsed = SystemUiHost.pinnedFramesOf(single);
        assertEquals(1, parsed.size());
        assertEquals(7, parsed.get(0).getIntExtra("taskId", -1));

        assertTrue(SystemUiHost.pinnedFramesOf(new Intent().putExtra("state", "idle")).isEmpty());
    }
}
