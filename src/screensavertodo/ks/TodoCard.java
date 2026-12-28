// SPDX-License-Identifier: Apache-2.0
package screensavertodo.ks;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import me.jxl.kiosk.plugins.KsTheme;

final class TodoCard extends LinearLayout {
    private final KsTheme theme;
    private final CardStrings strings;
    private final TodoDisplay style;
    private final CombinedRows rows;
    private final String empty, warning;
    private final int ink, muted;
    private final Paint vignette;
    private final Runnable tick = this::update;

    TodoCard(Context context, KsTheme theme, CombinedRows rows, String empty, String warning, TodoDisplay style, Runnable tap) {
        super(context);
        this.theme = theme;
        this.rows = rows;
        this.empty = empty;
        this.warning = warning;
        this.style = style;
        strings = new CardStrings();
        ink = style.night == null ? Color.WHITE : style.night[0];
        muted = style.night == null ? 0xFFD0D0D0 : ink;
        setOrientation(VERTICAL);
        vignette = style.vignette() ? new Paint(Paint.ANTI_ALIAS_FLAG) : null;
        if (vignette == null) {
            GradientDrawable glass = new GradientDrawable();
            glass.setColor(style.glass());
            glass.setCornerRadius(dp(theme.radiusCard()));
            setBackground(glass);
        } else {
            setWillNotDraw(false);
        }
        if (tap != null) setOnClickListener(view -> tap.run());
        drawContent();
    }

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); schedule(); }
    @Override protected void onDetachedFromWindow() { removeCallbacks(tick); super.onDetachedFromWindow(); }
    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        if (vignette == null || width <= 0 || height <= 0) return;
        int color = style.glass();
        if (style.widgetCorner()) {
            String corner = style.text("corner", "Top left");
            int x = corner.endsWith("right") ? width : 0;
            int y = corner.startsWith("Bottom") ? height : 0;
            Matrix frame = new Matrix();
            frame.setScale(width, height);
            frame.postTranslate(x, y);
            // Mirror the stock widget's opacity stops inside the plugin overlay bounds.
            int midway = (color & 0x00FFFFFF) | (Math.round((color >>> 24) * .75f) << 24);
            RadialGradient fade = new RadialGradient(0f, 0f, 1f,
                new int[] {color, midway, color & 0x00FFFFFF}, new float[] {0f, .4f, 1f}, Shader.TileMode.CLAMP);
            fade.setLocalMatrix(frame);
            vignette.setShader(fade);
            return;
        }
        RadialGradient fade = new RadialGradient(0f, 0f, 1f,
            new int[] {color, color, color & 0x00FFFFFF}, new float[] {0f, 0.25f, 1f}, Shader.TileMode.CLAMP);
        Matrix bounds = new Matrix();
        // Fade equally over each dimension, regardless of the aspect ratio.
        bounds.setScale(width, height);
        fade.setLocalMatrix(bounds);
        vignette.setShader(fade);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (vignette != null && vignette.getShader() != null) {
            if (style.widgetCorner()) {
                canvas.drawRect(0, 0, getWidth(), getHeight(), vignette);
            } else {
                int radius = dp(theme.radiusCard());
                canvas.drawRoundRect(0, 0, getWidth(), getHeight(), radius, radius, vignette);
            }
        }
    }

    private void schedule() { postDelayed(tick, 60_000 - System.currentTimeMillis() % 60_000 + 250); }
    private void update() {
        if (!isAttachedToWindow()) return;
        try { drawContent(); } catch (RuntimeException e) { removeAllViews(); setVisibility(GONE); }
        schedule();
    }

    @Override protected void onMeasure(int width, int height) {
        int limit = style.maxWidth();
        int mode = MeasureSpec.getMode(width);
        if (limit > 0) {
            int px = Math.max(1, Math.round(limit * getResources().getDisplayMetrics().density));
            width = MeasureSpec.makeMeasureSpec(mode == MeasureSpec.UNSPECIFIED ? px : Math.min(px, MeasureSpec.getSize(width)),
                MeasureSpec.EXACTLY);
        }
        super.onMeasure(width, height);
    }

    private void drawContent() {
        ZonedDateTime now = ZonedDateTime.now();
        List<TodoPlugin.Task> visible = rows.at(now);
        removeAllViews();
        if (visible.isEmpty() && empty.isEmpty() && warning.isEmpty()) { setVisibility(GONE); return; }
        setVisibility(VISIBLE);
        if (style.widgetCorner()) {
            int inset = Math.round(TodoDisplay.WIDGET_PADDING_DP * getResources().getDisplayMetrics().density);
            setPadding(inset, inset, inset, inset);
        } else {
            setPadding(dp(18), dp(16), dp(22), dp(16));
        }
        if (!warning.isEmpty()) addView(label(warning, "detailSize", 14, 500, ink, 3), below(0));
        if (visible.isEmpty()) {
            if (!empty.isEmpty()) addView(label(empty, "eventSize", 17, 500, ink, 3), below(0));
            return;
        }
        Map<LocalDate, List<TodoPlugin.Task>> groups = new LinkedHashMap<>();
        for (TodoPlugin.Task task : visible) groups.computeIfAbsent(task.date, d -> new ArrayList<>()).add(task);
        boolean dateColumn = style.flag("dateColumn");
        Map<LocalDate, View> dates = new LinkedHashMap<>();
        int dateWidth = dp(56);
        if (dateColumn) {
            int unconstrained = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
            for (LocalDate day : groups.keySet()) {
                if (day == null) continue;
                View date = dateBlock(day);
                date.measure(unconstrained, unconstrained);
                dateWidth = Math.max(dateWidth, date.getMeasuredWidth());
                dates.put(day, date);
            }
        }
        for (Map.Entry<LocalDate, List<TodoPlugin.Task>> group : groups.entrySet()) {
            LocalDate day = group.getKey();
            LinearLayout row = horizontal();
            row.setGravity(Gravity.CENTER_VERTICAL);
            if (dateColumn) {
                View date = day == null ? new View(getContext()) : dates.get(day);
                row.addView(date, new LayoutParams(dateWidth, day == null ? 0 : LayoutParams.WRAP_CONTENT));
            }
            LinearLayout items = vertical();
            String heading = day == null ? style.undatedHeading() : dateColumn ? ""
                : day.equals(now.toLocalDate()) ? strings.today()
                : day.equals(now.toLocalDate().plusDays(1)) ? strings.tomorrow()
                : strings.weekday(day) + " " + day.getDayOfMonth() + " " + strings.month(day);
            if (!heading.isEmpty()) items.addView(label(heading, "headingSize", 13, 500, muted, 1));
            for (TodoPlugin.Task task : group.getValue()) items.addView(taskRow(task, now), below(items.getChildCount() == 0 ? 0 : 7));
            row.addView(items, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
            addView(row, below(getChildCount() == 0 ? 0 : 12));
        }
    }

    private LinearLayout dateBlock(LocalDate day) {
        LinearLayout date = vertical();
        date.setMinimumWidth(dp(56));
        String alignment = style.text("dateAlign", "Center");
        int gravity = "Left".equals(alignment) ? Gravity.LEFT : "Right".equals(alignment) ? Gravity.RIGHT : Gravity.CENTER_HORIZONTAL;
        String[] parts = {strings.weekday(day).toUpperCase(CardStrings.LOCALE),
            Integer.toString(day.getDayOfMonth()), strings.month(day).toUpperCase(CardStrings.LOCALE)};
        String[] keys = {"weekdaySize", "daySize", "monthSize"};
        int[] sizes = {15, 34, 13};
        for (int i = 0; i < parts.length; i++) {
            TextView view = label(parts[i], keys[i], sizes[i], 500, i == 2 ? muted : ink, 1);
            view.setGravity(gravity);
            date.addView(view, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        }
        date.setPadding(0, 0, dp(12), 0);
        return date;
    }

    private LinearLayout taskRow(TodoPlugin.Task task, ZonedDateTime now) {
        LinearLayout row = horizontal();
        int color = accent(task);
        if (style.flag("accentBar")) {
            View bar = new View(getContext());
            bar.setBackgroundColor(color);
            LayoutParams params = new LayoutParams(dp(3), LayoutParams.MATCH_PARENT);
            params.rightMargin = dp(12);
            row.addView(bar, params);
        }
        LinearLayout column = new TaskColumn();
        row.addView(column, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        LinearLayout title = horizontal();
        icon(title, task.style.get("icon"), color, style.number("eventSize", 17, 8, 36) + 2);
        title.addView(label(task.title.trim(), "eventSize", 17, 500, ink, style.number("titleLines", 2, 1, 3)),
            new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        column.addView(title, fullBelow(0));
        LinearLayout details = horizontal();
        details.setGravity(Gravity.CENTER_VERTICAL);
        String name = task.style.get("name") instanceof String ? ((String) task.style.get("name")).trim() : "";
        String time = task.event != null ? task.event.time : style.formatTime(task.time);
        if (!time.isEmpty() && style.flag("timeIcon")) icon(details, "mdi:clock-outline", muted, style.number("detailSize", 14, 8, 30));
        String detail = time.isEmpty() ? name : name.isEmpty() ? time : time + " · " + name;
        if (!detail.isEmpty()) details.addView(label(detail, "detailSize", 14, 400, color, 1));
        String countdown = task.event != null ? task.event.relative : task.date == null ? "" : relative(task, now, strings);
        LinearLayout detailRow = details;
        boolean right = Boolean.TRUE.equals(style.values.get("relativeRight"));
        if (style.flag("relativeTime") && !countdown.isEmpty()) {
            if (right) {
                detailRow = horizontal();
                detailRow.setGravity(Gravity.CENTER_VERTICAL);
                detailRow.addView(details, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
            }
            TextView relative = label(countdown, "relativeSize", 14, 400, muted, 1);
            LayoutParams params = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            params.leftMargin = detail.isEmpty() ? 0 : dp(10);
            detailRow.addView(relative, params);
        }
        if (detailRow.getChildCount() > 0) column.addView(detailRow, detailRow == details ? below(3) : fullBelow(3));
        if (Boolean.TRUE.equals(style.values.get(task.event == null ? "showDescription" : "showLocation")) && !task.description.trim().isEmpty())
            column.addView(label(task.description, "detailSize", 14, 400, muted, 2), fullBelow(2));
        return row;
    }

    // Same exact-width column strategy as AgendaCard.Column. Parent rows deduct the date and accent widths.
    private final class TaskColumn extends LinearLayout {
        TaskColumn() {
            super(TodoCard.this.getContext());
            setOrientation(VERTICAL);
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int requested = style.maxWidth();
            int width = requested == 0 ? dp(400) : theme.px(requested);
            if (MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED) {
                width = Math.min(width, MeasureSpec.getSize(widthSpec));
            }
            super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), heightSpec);
        }
    }

    static String relative(TodoPlugin.Task task, ZonedDateTime now, CardStrings strings) {
        task = task.inZone(now.getZone());
        if (task.instant != null && task.instant.isBefore(now.toInstant())) return strings.overdue();
        long days = ChronoUnit.DAYS.between(now.toLocalDate(), task.date);
        if (days < 0) return strings.overdue();
        if (days == 1) return strings.tomorrow();
        if (days > 1) return strings.days(days);
        if (task.instant == null) return strings.today();
        long minutes = ChronoUnit.MINUTES.between(now.toInstant(), task.instant);
        if (minutes == 0) return strings.now();
        return minutes < 60 ? strings.minutes(minutes) : strings.hours(minutes / 60);
    }

    private int accent(TodoPlugin.Task task) {
        if (style.night != null) return ink;
        Object color = task.style.get("color");
        try { if (color instanceof String) return Color.parseColor((String) color); }
        catch (IllegalArgumentException ignored) { }
        return 0xFF4FA3E0;
    }
    private void icon(LinearLayout row, Object name, int tint, int size) {
        if (!(name instanceof String) || ((String) name).isEmpty()) return;
        Drawable drawable = theme.icon((String) name, "primary");
        if (drawable == null) return;
        drawable.setTint(tint);
        ImageView image = new ImageView(getContext());
        image.setImageDrawable(drawable);
        LayoutParams params = new LayoutParams(dp(size), dp(size));
        params.rightMargin = dp(6);
        row.addView(image, params);
    }
    private TextView label(String value, String key, int fallback, int weight, int color, int lines) {
        TextView view = new TextView(getContext());
        view.setText(value);
        view.setTextSize(style.textSize(key, fallback) * style.scale);
        int chosenWeight = style.fontWeight(weight);
        String family = style.systemFont();
        if (family == null) {
            view.setTypeface(theme.typeface(chosenWeight));
        } else if (android.os.Build.VERSION.SDK_INT >= 28) {
            view.setTypeface(Typeface.create(Typeface.create(family, Typeface.NORMAL), chosenWeight, false));
        } else {
            view.setTypeface(Typeface.create(family, chosenWeight >= 600 ? Typeface.BOLD : Typeface.NORMAL));
        }
        view.setTextColor(style.textColor(key, color));
        if (style.flag("textShadow")) {
            float density = getResources().getDisplayMetrics().density;
            view.setShadowLayer(TodoDisplay.WIDGET_SHADOW_BLUR_DP * density, 0,
                TodoDisplay.WIDGET_SHADOW_Y_DP * density, TodoDisplay.WIDGET_SHADOW_COLOR);
        }
        view.setIncludeFontPadding(false);
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            view.setFallbackLineSpacing(false);
            view.setLineHeight(Math.round(view.getTextSize() * 1.2f));
        }
        // Let the parent measure the text against the card width, after padding and icons.
        view.setMaxLines(lines);
        view.setEllipsize(TextUtils.TruncateAt.END);
        return view;
    }
    private LinearLayout horizontal() { return new LinearLayout(getContext()); }
    private LinearLayout vertical() { LinearLayout view = horizontal(); view.setOrientation(VERTICAL); return view; }
    private LayoutParams below(int margin) {
        LayoutParams params = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(margin);
        return params;
    }
    private LayoutParams fullBelow(int margin) {
        LayoutParams params = below(margin);
        params.width = LayoutParams.MATCH_PARENT;
        return params;
    }
    private int dp(int value) { return Math.round(value * style.scale * getResources().getDisplayMetrics().density); }
}