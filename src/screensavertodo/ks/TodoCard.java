// SPDX-License-Identifier: Apache-2.0
package screensavertodo.ks;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.time.LocalDate;
import java.time.LocalDateTime;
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
        GradientDrawable glass = new GradientDrawable();
        glass.setColor(style.glass());
        glass.setCornerRadius(dp(theme.radiusCard()));
        setBackground(glass);
        if (tap != null) setOnClickListener(view -> tap.run());
        drawContent();
    }

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); schedule(); }
    @Override protected void onDetachedFromWindow() { removeCallbacks(tick); super.onDetachedFromWindow(); }
    private void schedule() { postDelayed(tick, 60_000 - System.currentTimeMillis() % 60_000 + 250); }
    private void update() {
        if (!isAttachedToWindow()) return;
        try { drawContent(); } catch (RuntimeException e) { removeAllViews(); setVisibility(GONE); }
        schedule();
    }

    @Override protected void onMeasure(int width, int height) {
        int limit = style.number("maxWidth", 0, 0, 4096);
        int mode = MeasureSpec.getMode(width);
        if (limit > 0) {
            int px = Math.max(1, Math.round(limit * getResources().getDisplayMetrics().density));
            width = MeasureSpec.makeMeasureSpec(mode == MeasureSpec.UNSPECIFIED ? px : Math.min(px, MeasureSpec.getSize(width)),
                MeasureSpec.EXACTLY);
        }
        super.onMeasure(width, height);
    }

    private void drawContent() {
        java.time.ZonedDateTime clock = java.time.ZonedDateTime.now();
        LocalDateTime now = clock.toLocalDateTime();
        List<TodoPlugin.Task> visible = rows.at(clock);
        removeAllViews();
        if (visible.isEmpty() && empty.isEmpty() && warning.isEmpty()) { setVisibility(GONE); return; }
        setVisibility(VISIBLE);
        setPadding(dp(18), dp(16), dp(22), dp(16));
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

    private LinearLayout taskRow(TodoPlugin.Task task, LocalDateTime now) {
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
            int requested = style.number("maxWidth", 0, 0, 4096);
            int width = requested == 0 ? dp(400) : theme.px(requested);
            if (MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED) {
                width = Math.min(width, MeasureSpec.getSize(widthSpec));
            }
            super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), heightSpec);
        }
    }

    static String relative(TodoPlugin.Task task, LocalDateTime now, CardStrings strings) {
        long days = ChronoUnit.DAYS.between(now.toLocalDate(), task.date);
        if (days < 0) return strings.overdue();
        if (days == 1) return strings.tomorrow();
        if (days > 1) return strings.days(days);
        if (task.time == null) return strings.today();
        LocalDateTime due = task.date.atTime(task.time);
        if (due.isBefore(now)) return strings.overdue();
        long minutes = ChronoUnit.MINUTES.between(now, due);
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
        view.setTextSize(style.number(key, fallback, 8, 60) * style.scale);
        view.setTypeface(theme.typeface(weight));
        view.setTextColor(style.textColor(key, color));
        if (Boolean.TRUE.equals(style.values.get("textShadow"))) {
            int alpha = style.shadowAlpha();
            if (alpha > 0) view.setShadowLayer(dp(3), 0, dp(1), alpha << 24);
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