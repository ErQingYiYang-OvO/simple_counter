package com.simplecounter.mobile;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.appwidget.AppWidgetManager;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.database.sqlite.SQLiteException;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class MainActivity extends Activity {
    private static final int BACKGROUND = 0xFFF6F5FB;
    private static final int SURFACE = Color.WHITE;
    private static final int INK = 0xFF222034;
    private static final int MUTED = 0xFF615D73;
    private static final int BORDER = 0xFFE4E1EF;
    private static final int PRIMARY = 0xFF4F46AA;
    private static final int SOFT = 0xFFEDEAFF;
    private static final int DISABLED = 0xFF777483;
    private static final int REVOKED = 0xFFF0EFF3;
    private static final int DANGER = 0xFFA43F54;
    private static final int SAVE_CSV = 10;
    private static final int MAX_CATEGORIES = 16;
    private static final int MAX_NAME = 32;
    private static final DateTimeFormatter SHORT_DAY = DateTimeFormatter.ofPattern("yyyy年M月d日", Locale.CHINA);
    private static final DateTimeFormatter WEEKDAY = DateTimeFormatter.ofPattern("EEEE", Locale.CHINA);

    private enum Screen { HOME, HISTORY, EDITOR }

    private CounterStore store;
    private SharedPreferences prefs;
    private CounterStore.Project project;
    private LocalDate today;
    private Screen screen = Screen.HOME;
    private LocalDate historyDay;
    private boolean historyFollowsToday;
    private int homeScrollY;
    private ScrollView homeScroll;
    private ListView historyList;
    private LinearLayout content;
    private final Map<Long, TextView> countViews = new HashMap<>();
    private final Map<Long, Long> shownTotals = new HashMap<>();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable midnight = this::refreshCalendar;

    private long editorProjectId;
    private EditText editorName;
    private LinearLayout editorRows;
    private ScrollView editorScroll;
    private Button addCategoryButton;
    private Button restoreCategoryButton;
    private final ArrayList<CategoryInput> categoryInputs = new ArrayList<>();
    private long pendingSaveProject;
    private boolean sharing;

    private final BroadcastReceiver dataChange = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (CounterWidget.ACTION_COUNTED.equals(intent.getAction())) {
                refreshVisibleRecords();
            } else {
                refreshCalendar();
            }
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
        }
        store = new CounterStore(this);
        prefs = CounterStore.preferences(this);
        today = LocalDate.now();
        store.purgeRevocations(today);
        project = store.selectedProject(prefs);
        if (state != null) {
            screen = Screen.valueOf(state.getString("screen", Screen.HOME.name()));
            homeScrollY = state.getInt("home_scroll");
            pendingSaveProject = state.getLong("save_project");
        }
        if (screen == Screen.HISTORY) {
            historyFollowsToday = state.getBoolean("follow_today");
            historyDay = historyFollowsToday ? today : LocalDate.parse(state.getString("history_day"));
            showHistory(state.getInt("history_position"), state.getInt("history_offset"));
        } else if (screen == Screen.EDITOR) {
            ArrayList<CounterStore.Category> categories = new ArrayList<>();
            long[] ids = state.getLongArray("draft_ids");
            ArrayList<String> names = state.getStringArrayList("draft_names");
            for (int i = 0; i < ids.length; i++) {
                categories.add(new CounterStore.Category(ids[i], names.get(i)));
            }
            showEditor(state.getLong("edit_project"), state.getString("draft_project"), categories);
            editorScroll.post(() -> editorScroll.scrollTo(0, state.getInt("editor_scroll")));
        } else {
            showHome();
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        IntentFilter filter = new IntentFilter(Intent.ACTION_DATE_CHANGED);
        filter.addAction(Intent.ACTION_TIME_CHANGED);
        filter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        filter.addAction(CounterWidget.ACTION_COUNTED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(dataChange, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(dataChange, filter);
        }
        refreshVisibleRecords();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshCalendar();
    }

    @Override
    protected void onStop() {
        handler.removeCallbacks(midnight);
        unregisterReceiver(dataChange);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        store.close();
        super.onDestroy();
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("screen", screen.name());
        state.putInt("home_scroll", screen == Screen.HOME ? homeScroll.getScrollY() : homeScrollY);
        state.putLong("save_project", pendingSaveProject);
        if (screen == Screen.HISTORY) {
            state.putString("history_day", historyDay.toString());
            state.putBoolean("follow_today", historyFollowsToday);
            state.putInt("history_position", historyList.getFirstVisiblePosition());
            View first = historyList.getChildAt(0);
            state.putInt("history_offset", first == null ? 0 : first.getTop());
        } else if (screen == Screen.EDITOR) {
            state.putLong("edit_project", editorProjectId);
            state.putString("draft_project", editorName.getText().toString());
            state.putInt("editor_scroll", editorScroll.getScrollY());
            long[] ids = new long[categoryInputs.size()];
            ArrayList<String> names = new ArrayList<>();
            for (int i = 0; i < categoryInputs.size(); i++) {
                CategoryInput input = categoryInputs.get(i);
                ids[i] = input.id;
                names.add(input.field.getText().toString());
            }
            state.putLongArray("draft_ids", ids);
            state.putStringArrayList("draft_names", names);
        }
    }

    @Override
    public void onBackPressed() {
        if (screen == Screen.EDITOR) {
            hideKeyboard();
            showHome();
        } else if (screen == Screen.HISTORY) {
            showHome();
        } else {
            super.onBackPressed();
        }
    }

    private void refreshCalendar() {
        handler.removeCallbacks(midnight);
        ZonedDateTime now = ZonedDateTime.now();
        long delay = Duration.between(now, now.toLocalDate().plusDays(1).atStartOfDay(now.getZone())).toMillis();
        handler.postDelayed(midnight, Math.max(1, delay));
        LocalDate newDay = now.toLocalDate();
        if (today.equals(newDay)) {
            return;
        }
        today = newDay;
        store.purgeRevocations(today);
        CounterWidget.refresh(this);
        if (screen == Screen.HOME) {
            refreshTotals();
        } else if (screen == Screen.HISTORY) {
            if (historyFollowsToday) {
                historyDay = today;
            }
            showHistory(0, 0);
        }
    }

    private void refreshVisibleRecords() {
        LocalDate previousDay = today;
        refreshCalendar();
        if (!today.equals(previousDay)) {
            return;
        }
        if (screen == Screen.HOME) {
            refreshTotals();
        } else if (screen == Screen.HISTORY && historyList.isLaidOut()) {
            int position = historyList.getFirstVisiblePosition();
            View first = historyList.getChildAt(0);
            showHistory(position, first == null ? 0 : first.getTop());
        }
    }

    private void selectProject(long id) {
        project = store.project(id);
        prefs.edit().putLong(CounterStore.SELECTED_PROJECT, project.id).apply();
        homeScrollY = 0;
        showHome();
        CounterWidget.refresh(this);
    }

    private void showHome() {
        screen = Screen.HOME;
        prepareScreen();
        LinearLayout title = row();
        pad(title, 20, 14, 20, 14);
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.addView(label("简单计数器", 28, INK, true), new LinearLayout.LayoutParams(0, -2, 1));
        Button widget = action("桌面组件", PRIMARY, SOFT);
        widget.setTextSize(13);
        title.addView(widget, new LinearLayout.LayoutParams(-2, dp(44)));
        widget.setOnClickListener(view -> chooseWidgetSize());
        content.addView(title);

        LinearLayout selector = row();
        pad(selector, 20, 0, 20, 0);
        Button projectPicker = action(project.name + "  ▾", INK, SURFACE);
        projectPicker.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        projectPicker.setTextSize(16);
        projectPicker.setSingleLine(true);
        projectPicker.setEllipsize(TextUtils.TruncateAt.END);
        projectPicker.setContentDescription("切换项目，当前为" + project.name);
        LinearLayout.LayoutParams stretch = new LinearLayout.LayoutParams(0, dp(51), 1);
        stretch.setMarginEnd(dp(8));
        selector.addView(projectPicker, stretch);
        projectPicker.setOnClickListener(view -> chooseProject());
        Button edit = action("项目设置", PRIMARY, SOFT);
        selector.addView(edit, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(51)));
        edit.setOnClickListener(view -> {
            homeScrollY = homeScroll.getScrollY();
            showEditor(project.id, project.name, store.categories(project.id, true));
        });
        content.addView(selector);

        LinearLayout periods = row();
        pad(periods, 20, 14, 20, 0);
        for (CounterStore.Period period : CounterStore.Period.values()) {
            boolean selected = project.period == period;
            Button button = action(period.title, selected ? Color.WHITE : MUTED, selected ? PRIMARY : SURFACE);
            button.setSelected(selected);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(46), 1);
            if (period != CounterStore.Period.ALL) {
                params.setMarginEnd(dp(8));
            }
            periods.addView(button, params);
            button.setOnClickListener(view -> {
                if (project.period != period) {
                    homeScrollY = homeScroll.getScrollY();
                    store.setPeriod(project.id, period);
                    project = store.project(project.id);
                    showHome();
                    CounterWidget.refresh(this);
                }
            });
        }
        content.addView(periods);

        homeScroll = scrollView();
        content.addView(homeScroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout cards = column();
        pad(cards, 20, 14, 20, 18);
        homeScroll.addView(cards);
        countViews.clear();
        List<CounterStore.Category> categories = store.categories(project.id, true);
        int columns = categories.size() == 1 ? 1 : 2;
        for (int start = 0; start < categories.size(); start += columns) {
            LinearLayout cardRow = row();
            cardRow.setGravity(Gravity.TOP);
            LinearLayout.LayoutParams line = new LinearLayout.LayoutParams(-1, -2);
            line.bottomMargin = dp(10);
            cards.addView(cardRow, line);
            for (int column = 0; column < columns; column++) {
                LinearLayout.LayoutParams cell = new LinearLayout.LayoutParams(0, -2, 1);
                if (column == 0 && columns == 2) {
                    cell.setMarginEnd(dp(10));
                }
                int index = start + column;
                View card = index < categories.size()
                        ? categoryCard(categories.get(index), columns == 1) : new View(this);
                cardRow.addView(card, cell);
            }
        }
        refreshTotals();
        ScrollView currentScroll = homeScroll;
        currentScroll.post(() -> currentScroll.scrollTo(0, homeScrollY));

        LinearLayout bottom = bottomBar();
        addBarButton(bottom, "查看明细", false, view -> {
            homeScrollY = homeScroll.getScrollY();
            historyDay = LocalDate.now();
            historyFollowsToday = true;
            showHistory(0, 0);
        });
        addBarButton(bottom, "导出记录", true, view -> chooseExport());
    }

    private View categoryCard(CounterStore.Category category, boolean single) {
        LinearLayout card = column();
        pad(card, 14, 14, 14, 14);
        card.setBackground(shape(SURFACE, 18, BORDER));
        TextView title = label(category.name, 16, INK, true);
        title.setMinLines(single ? 2 : 3);
        title.setMaxLines(single ? 2 : 3);
        title.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(title, new LinearLayout.LayoutParams(-1, -2));

        TextView count = label("0", single ? 60 : 44, INK, true);
        count.setFontFeatureSettings("tnum");
        count.setSingleLine(true);
        count.setAutoSizeTextTypeUniformWithConfiguration(16, single ? 60 : 44, 1,
                android.util.TypedValue.COMPLEX_UNIT_SP);
        card.addView(count, new LinearLayout.LayoutParams(-1, dp(single ? 92 : 68)));
        countViews.put(category.id, count);

        Button increment = action("+1", Color.WHITE, PRIMARY);
        increment.setTextSize(single ? 30 : 24);
        increment.setContentDescription(category.name + "加一");
        card.addView(increment, new LinearLayout.LayoutParams(-1, dp(single ? 126 : 82)));
        increment.setOnClickListener(view -> increment(category));
        return card;
    }

    private void refreshTotals() {
        shownTotals.clear();
        shownTotals.putAll(store.totals(project.id, project.period, today));
        countViews.forEach((id, view) -> view.setText(Long.toString(shownTotals.getOrDefault(id, 0L))));
    }

    private void increment(CounterStore.Category category) {
        LocalDateTime now = LocalDateTime.now();
        if (!now.toLocalDate().equals(today)) {
            refreshCalendar();
        }
        try {
            if (!store.count(project.id, category.id, now)) {
                refreshTotals();
                return;
            }
            long total = shownTotals.getOrDefault(category.id, 0L) + 1;
            shownTotals.put(category.id, total);
            countViews.get(category.id).setText(Long.toString(total));
            CounterWidget.refresh(this);
        } catch (SQLiteException exception) {
            toast("计数未保存，请检查手机存储空间后重试");
        }
    }

    private void chooseWidgetSize() {
        CounterWidget.Size[] sizes = CounterWidget.Size.values();
        String[] titles = new String[sizes.length];
        for (int i = 0; i < sizes.length; i++) {
            titles[i] = sizes[i].title;
        }
        new AlertDialog.Builder(this)
                .setTitle("选择桌面组件尺寸")
                .setItems(titles, (dialog, index) -> pinWidget(sizes[index]))
                .setNegativeButton("取消", null)
                .show();
    }

    private void pinWidget(CounterWidget.Size size) {
        AppWidgetManager manager = AppWidgetManager.getInstance(this);
        if (manager.isRequestPinAppWidgetSupported()
                && manager.requestPinAppWidget(size.component(this), null, null)) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("添加桌面组件")
                .setMessage("长按手机桌面空白处，打开「小组件」或「窗口小工具」，在「简单计数器」下选择 "
                        + size.title + "。")
                .setPositiveButton("知道了", null)
                .show();
    }

    private void chooseProject() {
        List<CounterStore.Project> projects = store.projects();
        String[] names = new String[projects.size()];
        int selection = 0;
        for (int i = 0; i < projects.size(); i++) {
            names[i] = projects.get(i).name;
            if (projects.get(i).id == project.id) {
                selection = i;
            }
        }
        new AlertDialog.Builder(this)
                .setTitle("切换项目")
                .setSingleChoiceItems(names, selection, (dialog, position) -> {
                    dialog.dismiss();
                    if (project.id != projects.get(position).id) {
                        selectProject(projects.get(position).id);
                    }
                })
                .setNeutralButton("新建项目", (dialog, which) -> {
                    homeScrollY = homeScroll.getScrollY();
                    showEditor(0, "", Collections.singletonList(new CounterStore.Category(0, "")));
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showHistory(int position, int offset) {
        screen = Screen.HISTORY;
        prepareScreen();
        pageHeader("计数明细");

        LinearLayout controls = column();
        pad(controls, 20, 0, 20, 8);
        TextView owner = label(project.name, 15, MUTED, true);
        owner.setMaxLines(1);
        owner.setEllipsize(TextUtils.TruncateAt.END);
        controls.addView(owner);
        LinearLayout dateRow = row();
        LinearLayout.LayoutParams dateParams = new LinearLayout.LayoutParams(-1, -2);
        dateParams.topMargin = dp(10);
        controls.addView(dateRow, dateParams);
        Button older = action("‹", PRIMARY, SURFACE);
        Button newer = action("›", PRIMARY, SURFACE);
        older.setTextSize(24);
        newer.setTextSize(24);
        older.setContentDescription("上一有记录的日期");
        newer.setContentDescription("下一有记录的日期");
        dateRow.addView(older, new LinearLayout.LayoutParams(dp(47), dp(50)));
        Button current = action(historyDay.format(SHORT_DAY) + "  ▾", INK, SURFACE);
        current.setContentDescription("选择日期，当前为" + historyDay.format(SHORT_DAY));
        LinearLayout.LayoutParams dateWidth = new LinearLayout.LayoutParams(0, dp(50), 1);
        dateWidth.setMarginStart(dp(8));
        dateWidth.setMarginEnd(dp(8));
        dateRow.addView(current, dateWidth);
        dateRow.addView(newer, new LinearLayout.LayoutParams(dp(47), dp(50)));
        LocalDate previous = store.adjacentDay(project.id, historyDay, today, true);
        LocalDate next = store.adjacentDay(project.id, historyDay, today, false);
        older.setEnabled(previous != null);
        newer.setEnabled(next != null);
        older.setOnClickListener(view -> selectHistoryDay(previous));
        newer.setOnClickListener(view -> selectHistoryDay(next));
        current.setOnClickListener(view -> {
            DatePickerDialog picker = new DatePickerDialog(this, (datePicker, year, month, day) ->
                    selectHistoryDay(LocalDate.of(year, month + 1, day)), historyDay.getYear(),
                    historyDay.getMonthValue() - 1, historyDay.getDayOfMonth());
            picker.setButton(DatePickerDialog.BUTTON_NEUTRAL, "回到今天",
                    (dialog, which) -> selectHistoryDay(LocalDate.now()));
            picker.show();
        });

        List<CounterStore.Entry> entries = store.entries(project.id, historyDay, today);
        int valid = 0;
        for (CounterStore.Entry entry : entries) {
            if (!entry.revoked) {
                valid++;
            }
        }
        TextView summary = label(historyDay.format(WEEKDAY) + " · " + valid + " 条有效记录", 14, MUTED, false);
        LinearLayout.LayoutParams summaryParams = new LinearLayout.LayoutParams(-1, -2);
        summaryParams.topMargin = dp(12);
        controls.addView(summary, summaryParams);
        content.addView(controls);

        FrameLayout results = new FrameLayout(this);
        content.addView(results, new LinearLayout.LayoutParams(-1, 0, 1));
        historyList = new ListView(this);
        pad(historyList, 20, 2, 20, 12);
        historyList.setClipToPadding(false);
        historyList.setDivider(null);
        historyList.setCacheColorHint(Color.TRANSPARENT);
        historyList.setAdapter(new EntryAdapter(entries));
        results.addView(historyList, new FrameLayout.LayoutParams(-1, -1));
        TextView empty = label("这一天还没有计数", 17, MUTED, false);
        empty.setGravity(Gravity.CENTER);
        results.addView(empty, new FrameLayout.LayoutParams(-1, -1));
        historyList.setEmptyView(empty);
        historyList.setSelectionFromTop(position, offset);
    }

    private void selectHistoryDay(LocalDate day) {
        if (day == null) {
            return;
        }
        historyDay = day;
        historyFollowsToday = day.equals(today);
        showHistory(0, 0);
    }

    private final class EntryAdapter extends BaseAdapter {
        private final List<CounterStore.Entry> entries;

        EntryAdapter(List<CounterStore.Entry> entries) {
            this.entries = entries;
        }

        @Override
        public int getCount() {
            return entries.size();
        }

        @Override
        public CounterStore.Entry getItem(int position) {
            return entries.get(position);
        }

        @Override
        public long getItemId(int position) {
            return getItem(position).id;
        }

        @Override
        public boolean hasStableIds() {
            return true;
        }

        @Override
        public View getView(int position, View recycled, ViewGroup parent) {
            FrameLayout wrapper;
            EntryRow views;
            if (recycled == null) {
                wrapper = new FrameLayout(MainActivity.this);
                pad(wrapper, 0, 0, 0, 8);
                views = new EntryRow();
                wrapper.addView(views.container, new FrameLayout.LayoutParams(-1, -2));
                wrapper.setTag(views);
            } else {
                wrapper = (FrameLayout) recycled;
                views = (EntryRow) wrapper.getTag();
            }
            CounterStore.Entry entry = getItem(position);
            views.container.setBackground(shape(entry.revoked ? REVOKED : SURFACE, 14, BORDER));
            views.name.setText(entry.category);
            views.name.setTextColor(entry.revoked ? DISABLED : INK);
            views.time.setText(entry.time + (entry.revoked ? " · 已撤销" : ""));
            views.time.setTextColor(entry.revoked ? DISABLED : MUTED);
            views.revoke.setVisibility(entry.revoked ? View.GONE : View.VISIBLE);
            views.revoke.setContentDescription("撤销" + entry.time + "的" + entry.category);
            views.revoke.setOnClickListener(view -> {
                int firstPosition = historyList.getFirstVisiblePosition();
                View first = historyList.getChildAt(0);
                int top = first == null ? 0 : first.getTop();
                try {
                    if (store.revoke(project.id, entry.id, LocalDate.now())) {
                        CounterWidget.refresh(MainActivity.this);
                    }
                    showHistory(firstPosition, top);
                } catch (SQLiteException exception) {
                    toast("撤销失败，请重试");
                }
            });
            return wrapper;
        }
    }

    private final class EntryRow {
        final LinearLayout container = row();
        final TextView name = label("", 16, INK, true);
        final TextView time = label("", 14, MUTED, false);
        final Button revoke = action("撤销", DANGER, 0xFFFFF0F2);

        EntryRow() {
            container.setGravity(Gravity.CENTER_VERTICAL);
            pad(container, 14, 8, 10, 8);
            LinearLayout details = column();
            pad(details, 0, 0, 8, 0);
            name.setMaxLines(2);
            name.setEllipsize(TextUtils.TruncateAt.END);
            details.addView(name, new LinearLayout.LayoutParams(-1, -2));
            details.addView(time);
            container.addView(details, new LinearLayout.LayoutParams(0, -2, 1));
            container.addView(revoke, new LinearLayout.LayoutParams(-2, dp(48)));
        }
    }

    private static final class CategoryInput {
        final long id;
        final LinearLayout row;
        final EditText field;
        final Button remove;

        CategoryInput(long id, LinearLayout row, EditText field, Button remove) {
            this.id = id;
            this.row = row;
            this.field = field;
            this.remove = remove;
        }
    }

    private void showEditor(long id, String name, List<CounterStore.Category> categories) {
        screen = Screen.EDITOR;
        editorProjectId = id;
        categoryInputs.clear();
        prepareScreen();
        content.setFocusableInTouchMode(true);
        content.requestFocus();
        pageHeader(id == 0 ? "新建项目" : "项目设置");

        editorScroll = scrollView();
        content.addView(editorScroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout form = column();
        pad(form, 20, 0, 20, 24);
        editorScroll.addView(form);
        form.addView(label("项目名称", 16, INK, true));
        editorName = nameField(name, "输入项目名称");
        form.addView(editorName, new LinearLayout.LayoutParams(-1, -2));

        TextView heading = label("类别（1–16 个）", 16, INK, true);
        pad(heading, 0, 22, 0, 4);
        form.addView(heading);
        editorRows = column();
        form.addView(editorRows);
        LinearLayout additions = row();
        LinearLayout.LayoutParams additionsParams = new LinearLayout.LayoutParams(-1, -2);
        additionsParams.topMargin = dp(14);
        form.addView(additions, additionsParams);
        addCategoryButton = action("+ 添加类别", PRIMARY, SOFT);
        additions.addView(addCategoryButton, new LinearLayout.LayoutParams(0, dp(48), 1));
        addCategoryButton.setOnClickListener(view -> {
            addCategoryInput(new CounterStore.Category(0, ""));
            focusField(categoryInputs.get(categoryInputs.size() - 1).field);
        });
        restoreCategoryButton = action("恢复类别", PRIMARY, SURFACE);
        LinearLayout.LayoutParams restoreParams = new LinearLayout.LayoutParams(0, dp(48), 1);
        restoreParams.setMarginStart(dp(8));
        additions.addView(restoreCategoryButton, restoreParams);
        restoreCategoryButton.setOnClickListener(view -> chooseArchivedCategory());
        for (CounterStore.Category category : categories) {
            addCategoryInput(category);
        }
        refreshEditorActions();
        addBarButton(bottomBar(), "保存项目", true, view -> saveEditor());
    }

    private void addCategoryInput(CounterStore.Category category) {
        LinearLayout line = row();
        line.setGravity(Gravity.CENTER_VERTICAL);
        EditText field = nameField(category.name, "输入类别名称");
        LinearLayout.LayoutParams fieldParams = new LinearLayout.LayoutParams(0, -2, 1);
        fieldParams.setMarginEnd(dp(8));
        line.addView(field, fieldParams);
        Button remove = action("移除", DANGER, SURFACE);
        line.addView(remove, new LinearLayout.LayoutParams(-2, dp(48)));
        LinearLayout.LayoutParams lineParams = new LinearLayout.LayoutParams(-1, -2);
        lineParams.topMargin = dp(6);
        editorRows.addView(line, lineParams);
        CategoryInput input = new CategoryInput(category.id, line, field, remove);
        categoryInputs.add(input);
        remove.setOnClickListener(view -> {
            categoryInputs.remove(input);
            editorRows.removeView(input.row);
            refreshEditorActions();
        });
        refreshEditorActions();
    }

    private void refreshEditorActions() {
        int size = categoryInputs.size();
        for (int i = 0; i < size; i++) {
            CategoryInput input = categoryInputs.get(i);
            input.field.setHint("类别 " + (i + 1) + " 的名称");
            input.remove.setContentDescription("移除类别 " + (i + 1));
            input.remove.setEnabled(size > 1);
        }
        addCategoryButton.setEnabled(size < MAX_CATEGORIES);
        restoreCategoryButton.setEnabled(size < MAX_CATEGORIES);
        restoreCategoryButton.setVisibility(availableArchives().isEmpty() ? View.GONE : View.VISIBLE);
    }

    private List<CounterStore.Category> availableArchives() {
        if (editorProjectId == 0) {
            return Collections.emptyList();
        }
        List<CounterStore.Category> archived = store.categories(editorProjectId, false);
        for (CategoryInput input : categoryInputs) {
            archived.removeIf(category -> category.id == input.id);
        }
        return archived;
    }

    private void chooseArchivedCategory() {
        List<CounterStore.Category> archived = availableArchives();
        String[] names = new String[archived.size()];
        for (int i = 0; i < archived.size(); i++) {
            names[i] = archived.get(i).name;
        }
        new AlertDialog.Builder(this)
                .setTitle("恢复类别")
                .setItems(names, (dialog, index) -> addCategoryInput(archived.get(index)))
                .setNegativeButton("取消", null)
                .show();
    }

    private EditText nameField(String name, String hint) {
        EditText edit = new EditText(this);
        edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        edit.setSingleLine(true);
        edit.setFilters(new InputFilter[] {new InputFilter.LengthFilter(MAX_NAME)});
        edit.setTextSize(16);
        edit.setTextColor(INK);
        edit.setHintTextColor(MUTED);
        edit.setHint(hint);
        edit.setText(name);
        edit.setMinHeight(dp(52));
        edit.setBackground(shape(SURFACE, 12, BORDER));
        pad(edit, 12, 8, 12, 8);
        return edit;
    }

    private void saveEditor() {
        String name = editorName.getText().toString().trim();
        if (name.isEmpty()) {
            editorName.setError("请输入项目名称");
            focusField(editorName);
            return;
        }
        for (CounterStore.Project candidate : store.projects()) {
            if (candidate.id != editorProjectId && candidate.name.equalsIgnoreCase(name)) {
                editorName.setError("已有同名项目");
                focusField(editorName);
                return;
            }
        }
        List<CounterStore.Category> categories = new ArrayList<>();
        Set<String> names = new HashSet<>();
        for (CategoryInput input : categoryInputs) {
            String category = input.field.getText().toString().trim();
            if (category.isEmpty() || !names.add(category.toLowerCase(Locale.ROOT))) {
                input.field.setError(category.isEmpty() ? "请输入类别名称" : "同一项目的类别名称不能重复");
                focusField(input.field);
                return;
            }
            categories.add(new CounterStore.Category(input.id, category));
        }
        try {
            long id = store.saveProject(editorProjectId, name, categories);
            hideKeyboard();
            selectProject(id);
        } catch (SQLiteException exception) {
            toast("项目未保存，请检查手机存储空间后重试");
        }
    }

    private void chooseExport() {
        if (sharing) {
            toast("正在准备分享文件");
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("导出 CSV")
                .setSingleChoiceItems(new String[] {"当前项目 · " + project.name, "全部项目"}, 0, null)
                .setNeutralButton("保存到手机", (dialog, button) -> exportChoice((AlertDialog) dialog, false))
                .setPositiveButton("分享文件", (dialog, button) -> exportChoice((AlertDialog) dialog, true))
                .setNegativeButton("取消", null)
                .show();
    }

    private void exportChoice(AlertDialog dialog, boolean share) {
        boolean all = dialog.getListView().getCheckedItemPosition() == 1;
        long id = all ? CounterStore.ALL_PROJECTS : project.id;
        String name = all ? "全部项目" : project.name;
        if (share) {
            shareProject(id, name);
        } else {
            chooseSaveLocation(id, name);
        }
    }

    private String exportName(String name, String suffix) {
        for (char invalid : new char[] {'<', '>', ':', '"', '/', '\\', '|', '?', '*'}) {
            name = name.replace(invalid, '_');
        }
        name = name.replaceAll("\\p{Cntrl}", "_");
        return "计数-" + name + "-" + LocalDate.now() + suffix + ".csv";
    }

    private void chooseSaveLocation(long id, String name) {
        Intent pickFile = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType(ExportProvider.MIME_TYPE)
                .putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                .putExtra(Intent.EXTRA_TITLE, exportName(name, ""));
        pendingSaveProject = id;
        try {
            startActivityForResult(pickFile, SAVE_CSV);
        } catch (android.content.ActivityNotFoundException exception) {
            pendingSaveProject = 0;
            toast("手机没有可用的文件管理器，可以尝试分享文件");
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != SAVE_CSV) {
            return;
        }
        long id = pendingSaveProject;
        pendingSaveProject = 0;
        if (result != RESULT_OK || data == null || data.getData() == null || id == 0) {
            return;
        }
        Uri destination = data.getData();
        Context app = getApplicationContext();
        new Thread(() -> {
            String message;
            try {
                writeCsv(app, id, app.getContentResolver().openOutputStream(destination, "wt"));
                message = "CSV 已保存";
            } catch (IOException | SQLiteException | SecurityException exception) {
                message = "保存失败，请重新选择文件位置";
            }
            String resultMessage = message;
            handler.post(() -> Toast.makeText(app, resultMessage, Toast.LENGTH_SHORT).show());
        }, "counter-save").start();
    }

    private void shareProject(long id, String projectName) {
        sharing = true;
        String name = exportName(projectName, "-" + UUID.randomUUID().toString().substring(0, 8));
        Context app = getApplicationContext();
        new Thread(() -> {
            File directory = new File(app.getCacheDir(), ExportProvider.DIRECTORY);
            File file = new File(directory, name);
            try {
                if (!directory.isDirectory() && !directory.mkdirs()) {
                    throw new IOException("Could not create export directory");
                }
                File[] outdated = directory.listFiles(
                        item -> System.currentTimeMillis() - item.lastModified() > Duration.ofDays(3).toMillis());
                if (outdated != null) {
                    for (File cached : outdated) {
                        cached.delete();
                    }
                }
                writeCsv(app, id, new FileOutputStream(file));
                handler.post(() -> showShareSheet(name));
            } catch (IOException | SQLiteException | SecurityException exception) {
                file.delete();
                handler.post(() -> {
                    sharing = false;
                    toast("无法生成分享文件，请检查手机存储空间后重试");
                });
            }
        }, "counter-share").start();
    }

    private static void writeCsv(Context app, long id, OutputStream output) throws IOException {
        if (output == null) {
            throw new IOException("Cannot open export file");
        }
        try (Writer writer = new BufferedWriter(new OutputStreamWriter(output, StandardCharsets.UTF_8));
             CounterStore exportStore = new CounterStore(app)) {
            exportStore.writeCsv(id, writer);
        }
    }

    private void showShareSheet(String name) {
        sharing = false;
        if (isFinishing() || isDestroyed()) {
            return;
        }
        Uri uri = new Uri.Builder().scheme("content").authority(ExportProvider.AUTHORITY).appendPath(name).build();
        Intent send = new Intent(Intent.ACTION_SEND)
                .setType(ExportProvider.MIME_TYPE)
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        send.setClipData(ClipData.newRawUri(name, uri));
        startActivity(Intent.createChooser(send, "分享计数记录"));
    }

    private void prepareScreen() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(BACKGROUND);
        if (Build.VERSION.SDK_INT >= 30) {
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                Insets bounds = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                Insets keyboard = insets.getInsets(WindowInsets.Type.ime());
                view.setPadding(bounds.left, bounds.top, bounds.right, Math.max(bounds.bottom, keyboard.bottom));
                return insets;
            });
        }
        content = column();
        int width = getResources().getConfiguration().screenWidthDp >= 680 ? dp(640) : -1;
        root.addView(content, new FrameLayout.LayoutParams(width, -1, Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        setContentView(root);
        root.requestApplyInsets();
    }

    private void pageHeader(String name) {
        LinearLayout header = row();
        header.setGravity(Gravity.CENTER_VERTICAL);
        pad(header, 20, 10, 20, 14);
        Button back = action("‹", PRIMARY, SOFT);
        back.setTextSize(25);
        back.setContentDescription("返回计数");
        back.setOnClickListener(view -> onBackPressed());
        LinearLayout.LayoutParams backParams = new LinearLayout.LayoutParams(dp(48), dp(48));
        backParams.setMarginEnd(dp(12));
        header.addView(back, backParams);
        header.addView(label(name, 25, INK, true), new LinearLayout.LayoutParams(0, -2, 1));
        content.addView(header);
    }

    private LinearLayout bottomBar() {
        View divider = new View(this);
        divider.setBackgroundColor(BORDER);
        content.addView(divider, new LinearLayout.LayoutParams(-1, dp(1)));
        LinearLayout bar = row();
        pad(bar, 20, 10, 20, 12);
        bar.setBackgroundColor(SURFACE);
        content.addView(bar, new LinearLayout.LayoutParams(-1, -2));
        return bar;
    }

    private void addBarButton(LinearLayout bar, String name, boolean primary, View.OnClickListener listener) {
        Button button = action(name, primary ? Color.WHITE : PRIMARY, primary ? PRIMARY : SOFT);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(52), 1);
        if (bar.getChildCount() != 0) {
            params.setMarginStart(dp(10));
        }
        bar.addView(button, params);
        button.setOnClickListener(listener);
    }

    private ScrollView scrollView() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        return scroll;
    }

    private LinearLayout column() {
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    private LinearLayout row() {
        return new LinearLayout(this);
    }

    private TextView label(String value, int size, int color, boolean bold) {
        TextView label = new TextView(this);
        label.setText(value);
        label.setTextSize(size);
        label.setTextColor(color);
        if (bold) {
            label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        }
        return label;
    }

    private Button action(String value, int color, int fill) {
        Button button = new Button(this);
        button.setText(value);
        button.setAllCaps(false);
        button.setTextSize(15);
        button.setLetterSpacing(0);
        button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        button.setMinWidth(0);
        button.setMinHeight(0);
        button.setMinimumWidth(0);
        button.setMinimumHeight(0);
        button.setGravity(Gravity.CENTER);
        button.setTextColor(new ColorStateList(
                new int[][] {new int[] {-android.R.attr.state_enabled}, new int[] {}},
                new int[] {DISABLED, color}));
        button.setStateListAnimator(null);
        button.setBackgroundTintList(null);
        int ripple = fill == PRIMARY ? 0x37FFFFFF : 0x22594CA5;
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(ripple),
                shape(fill, 12, fill == SURFACE ? BORDER : 0), null));
        pad(button, 10, 0, 10, 0);
        return button;
    }

    private GradientDrawable shape(int color, int radius, int stroke) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        if (stroke != 0) {
            shape.setStroke(dp(1), stroke);
        }
        return shape;
    }

    private void pad(View view, int left, int top, int right, int bottom) {
        view.setPadding(dp(left), dp(top), dp(right), dp(bottom));
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void focusField(EditText field) {
        field.requestFocus();
        field.post(() -> getSystemService(InputMethodManager.class).showSoftInput(field, InputMethodManager.SHOW_IMPLICIT));
    }

    private void hideKeyboard() {
        View focus = getCurrentFocus();
        if (focus != null) {
            getSystemService(InputMethodManager.class).hideSoftInputFromWindow(focus.getWindowToken(), 0);
        }
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }
}
