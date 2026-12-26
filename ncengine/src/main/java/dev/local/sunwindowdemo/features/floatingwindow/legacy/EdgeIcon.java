package dev.local.sunwindowdemo;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;

import androidx.core.graphics.PathParser;

import java.util.Objects;

import io.relimus.zflow.contracts.EngineKeys;

/** 把手底衬和图标共享桌面轮廓。只在尺寸或设置变化时重建路径。 */
final class EdgeIcon {
    private final Paint backing = new Paint(Paint.ANTI_ALIAS_FLAG);
    private Path mask;
    private String source;
    private int size;
    private boolean shapeSync;

    EdgeIcon() { backing.setColor(0xf2ffffff); }

    /** Launcher3 使用 100×100 视口，不能按紧包围盒拉伸带留白的非对称形状。 */
    static Path parseMask(String value) {
        if (EngineKeys.CIRCLE_MASK.equals(value)) {
            Path circle = new Path();
            circle.addCircle(50, 50, 50, Path.Direction.CW);
            return circle;
        }
        if (value == null || value.length() > 4096 || !value.matches("[Mm][MmZzLlHhVvCcSsQqTtAaEe0-9.,+\\s-]+")) return null;
        try {
            Path path = PathParser.createPathFromPathData(value);
            if (path == null || path.isEmpty()) return null;
            RectF bounds = new RectF();
            path.computeBounds(bounds, true);
            if (!(bounds.left >= -50 && bounds.top >= -50 && bounds.right <= 150 && bounds.bottom <= 150
                    && bounds.width() >= 50 && bounds.height() >= 50)) return null;
            return path;
        } catch (RuntimeException invalid) {
            return null;
        }
    }

    void update(String source, int size, boolean shapeSync) {
        if (size == this.size && shapeSync == this.shapeSync
                && (!shapeSync || Objects.equals(source, this.source))) return;
        this.size = size;
        this.shapeSync = shapeSync;
        if (!shapeSync) {
            this.mask = null;
            this.source = source;
            return;
        }
        Path path = parseMask(source);
        if (path == null) {
            // 未收到桌面快照时用 ROM 自适应图标蒙版，不借用当前应用的图层。
            AdaptiveIconDrawable system = new AdaptiveIconDrawable(new ColorDrawable(Color.WHITE), null);
            system.setBounds(0, 0, 100, 100);
            Path systemMask = system.getIconMask();
            path = systemMask == null ? new Path() : new Path(systemMask);
            if (path.isEmpty()) path.addCircle(50, 50, 50, Path.Direction.CW);
        }
        Matrix scale = new Matrix();
        scale.setScale(size / 100f, size / 100f);
        path.transform(scale);
        this.mask = path;
        this.source = source;
    }

    void draw(Canvas canvas, Drawable icon, float left, float top) {
        if (size <= 0) return;
        int save = canvas.save();
        try {
            if (!shapeSync) {
                // 关闭形状同步时恢复改动前的白色圆角底衬 + 80% 图标。
                float radius = size * .45f;
                canvas.drawRoundRect(left, top, left + size, top + size, radius, radius, backing);
                if (icon == null) return;
                float iconSize = size * .8f, inset = (size - iconSize) / 2f;
                icon.setBounds(Math.round(left + inset), Math.round(top + inset),
                        Math.round(left + inset + iconSize), Math.round(top + inset + iconSize));
                icon.draw(canvas);
                return;
            }
            if (mask == null) return;
            canvas.translate(left, top);
            canvas.drawPath(mask, backing);
            if (icon == null) return;
            canvas.scale(.8f, .8f, size / 2f, size / 2f);
            canvas.clipPath(mask);
            icon.setBounds(0, 0, size, size);
            if (icon instanceof AdaptiveIconDrawable adaptive) {
                // setBounds 已按系统安全区扩大两层；直接 adaptive.draw 会再次套用系统圆形。
                Drawable bg = adaptive.getBackground(), fg = adaptive.getForeground();
                if (bg != null) bg.draw(canvas);
                if (fg != null) fg.draw(canvas);
            } else {
                icon.draw(canvas);
            }
        } finally {
            canvas.restoreToCount(save);
        }
    }
}
