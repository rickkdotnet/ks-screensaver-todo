// SPDX-License-Identifier: Apache-2.0
package screensavertodo.ks;

import java.util.Map;
import me.jxl.kiosk.plugins.OverlaySpec;

final class TodoDisplay {
    final Map<String, Object> values;
    final int[] night;
    final float scale;
    TodoDisplay(Map<String, Object> values, int[] night) {
        this.values = values;
        this.night = night;
        scale = number("scale", 100, 60, 200) / 100f;
    }
    String text(String key, String fallback) {
        Object value = values.get(key);
        return value instanceof String ? (String) value : fallback;
    }
    String formatTime(java.time.LocalTime time) {
        return time == null ? "" : time.format(CardStrings.clock("24-hour".equals(values.get("clock"))));
    }
    boolean flag(String key) { return !Boolean.FALSE.equals(values.get(key)); }
    int number(String key, int fallback, int min, int max) {
        Object value = values.get(key);
        return value instanceof Number ? Math.max(min, Math.min(max, ((Number) value).intValue())) : fallback;
    }
    // Preserve the saved value from older versions.
    boolean undatedFirst() { return "Above".equals(values.get("undatedOrder")) || "Boven".equals(values.get("undatedOrder")); }
    String undatedHeading() { return text("undatedHeading", "").trim(); }
    OverlaySpec spec() { return spec(false); }
    OverlaySpec spec(boolean touchable) {
        String corner = text("corner", "Top right");
        String anchor;
        switch (corner) {
            case "Top middle": anchor = OverlaySpec.TOP; break;
            case "Bottom middle": anchor = OverlaySpec.BOTTOM; break;
            case "Left middle": anchor = OverlaySpec.LEFT; break;
            case "Right middle": anchor = OverlaySpec.RIGHT; break;
            case "Center": anchor = OverlaySpec.CENTER; break;
            case "Top left": case "Custom": anchor = OverlaySpec.TOP_LEFT; break;
            case "Bottom left": anchor = OverlaySpec.BOTTOM_LEFT; break;
            case "Bottom right": anchor = OverlaySpec.BOTTOM_RIGHT; break;
            default: anchor = OverlaySpec.TOP_RIGHT;
        }
        OverlaySpec spec = OverlaySpec.at(anchor).onTop(true).touchable(touchable).closeOnBack(false);
        int width = number("maxWidth", 0, 0, 4096);
        if (width > 0) spec.size(width, OverlaySpec.WRAP);
        return "Custom".equals(corner) ? spec.offset(number("x", 24, 0, 4096), number("y", 24, 0, 4096))
            : spec.inset(Math.round(24 * scale));
    }
    int textColor(String sizeKey, int fallback) {
        if (night != null || !Boolean.TRUE.equals(values.get("customTextColors"))) return fallback;
        String key = sizeKey.substring(0, sizeKey.length() - 4) + "Color";
        String hex = text(key, "");
        return hex.matches("#[0-9a-fA-F]{6}") ? 0xFF000000 | Integer.parseInt(hex.substring(1), 16) : fallback;
    }
    int shadowAlpha() { return Math.round(number("shadowStrength", 60, 0, 100) * 255f / 100f); }
    int glass() {
        int alpha = Math.round(number("opacity", 55, 0, 90) * 255f / 100f);
        return (alpha << 24) | (night == null ? 0 : night[1] & 0xFFFFFF);
    }
}