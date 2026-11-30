package com.simplecounter.mobile;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.util.SizeF;
import android.widget.RemoteViews;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

public class CounterWidget extends AppWidgetProvider {
    static final String ACTION_COUNTED = "com.simplecounter.mobile.widget.COUNTED";
    private static final String ACTION_INCREMENT = "com.simplecounter.mobile.widget.INCREMENT";
    private static final String ACTION_MIDNIGHT = "com.simplecounter.mobile.widget.MIDNIGHT";
    private static final String EXTRA_PROJECT_ID = "project_id";
    private static final String EXTRA_CATEGORY_ID = "category_id";
    private static final String TAG = "CounterWidget";
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final int[] GRIDS = {
            R.layout.widget_grid_1, R.layout.widget_grid_2, R.layout.widget_grid_3, R.layout.widget_grid_4
    };

    public static final class Compact extends CounterWidget {}

    public static final class Large extends CounterWidget {}

    enum Size {
        COMPACT("2 × 2", Compact.class),
        WIDE("2 × 4（横向）", CounterWidget.class),
        LARGE("4 × 4", Large.class);

        final String title;
        private final Class<? extends CounterWidget> provider;

        Size(String title, Class<? extends CounterWidget> provider) {
            this.title = title;
            this.provider = provider;
        }

        ComponentName component(Context context) {
            return new ComponentName(context, provider);
        }
    }

    private static int[] installedWidgets(Context context, AppWidgetManager manager) {
        return Arrays.stream(Size.values())
                .flatMapToInt(size -> Arrays.stream(manager.getAppWidgetIds(size.component(context))))
                .toArray();
    }

    static void refresh(Context context) {
        Context app = context.getApplicationContext();
        WORKER.execute(() -> {
            try {
                updateAll(app, false);
            } catch (RuntimeException failure) {
                Log.w(TAG, "Could not refresh counter widgets", failure);
            }
        });
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        switch (String.valueOf(intent.getAction())) {
            case ACTION_INCREMENT:
                LocalDateTime tappedAt = LocalDateTime.now();
                runAsync(context, app -> increment(app, intent, tappedAt));
                break;
            case ACTION_MIDNIGHT:
            case Intent.ACTION_BOOT_COMPLETED:
            case Intent.ACTION_TIME_CHANGED:
            case Intent.ACTION_TIMEZONE_CHANGED:
            case Intent.ACTION_MY_PACKAGE_REPLACED:
                runAsync(context, app -> updateAll(app, true));
                break;
            default:
                super.onReceive(context, intent);
        }
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] widgetIds) {
        runAsync(context, app -> update(app, manager, widgetIds, true));
    }

    @Override
    public void onAppWidgetOptionsChanged(Context context, AppWidgetManager manager,
                                          int widgetId, Bundle options) {
        runAsync(context, app -> update(app, manager, new int[] {widgetId}, false));
    }

    @Override
    public void onDisabled(Context context) {
        runAsync(context, app -> {
            AppWidgetManager manager = AppWidgetManager.getInstance(app);
            if (installedWidgets(app, manager).length == 0) {
                app.getSystemService(AlarmManager.class).cancel(midnightIntent(app));
            }
        });
    }

    private void runAsync(Context context, Consumer<Context> work) {
        PendingResult result = goAsync();
        Context app = context.getApplicationContext();
        WORKER.execute(() -> {
            try {
                work.accept(app);
            } catch (RuntimeException failure) {
                Log.w(TAG, "Could not process counter widget event", failure);
            } finally {
                result.finish();
            }
        });
    }

    private static void increment(Context app, Intent tap, LocalDateTime tappedAt) {
        AppWidgetManager manager = AppWidgetManager.getInstance(app);
        int[] widgets = installedWidgets(app, manager);
        int widgetId = tap.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID);
        boolean installed = false;
        for (int id : widgets) {
            if (id == widgetId) {
                installed = true;
                break;
            }
        }
        if (!installed) {
            return;
        }
        try (CounterStore store = new CounterStore(app)) {
            CounterStore.Project project = store.selectedProject(CounterStore.preferences(app));
            long category = tap.getLongExtra(EXTRA_CATEGORY_ID, 0);
            if (tap.getLongExtra(EXTRA_PROJECT_ID, 0) == project.id && store.count(project.id, category, tappedAt)) {
                app.sendBroadcast(new Intent(ACTION_COUNTED).setPackage(app.getPackageName()));
            }
            render(app, manager, widgets, new Snapshot(app, store));
        }
    }

    private static void updateAll(Context app, boolean reschedule) {
        AppWidgetManager manager = AppWidgetManager.getInstance(app);
        update(app, manager, installedWidgets(app, manager), reschedule);
    }

    private static void update(Context app, AppWidgetManager manager, int[] widgets, boolean reschedule) {
        if (widgets.length == 0) {
            return;
        }
        if (reschedule) {
            ZonedDateTime now = ZonedDateTime.now();
            long midnight = now.toLocalDate().plusDays(1).atStartOfDay(now.getZone()).toInstant().toEpochMilli();
            app.getSystemService(AlarmManager.class).set(AlarmManager.RTC, midnight, midnightIntent(app));
        }
        try (CounterStore store = new CounterStore(app)) {
            if (reschedule) {
                store.purgeRevocations(LocalDate.now());
            }
            render(app, manager, widgets, new Snapshot(app, store));
        }
    }

    private static PendingIntent midnightIntent(Context context) {
        Intent intent = new Intent(context, CounterWidget.class).setAction(ACTION_MIDNIGHT);
        return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE);
    }

    private static void render(Context app, AppWidgetManager manager, int[] widgets, Snapshot snapshot) {
        for (int widgetId : widgets) {
            Bundle options = manager.getAppWidgetOptions(widgetId);
            if (snapshot.categories.size() == 1) {
                RemoteViews view = new RemoteViews(app.getPackageName(), R.layout.widget_single);
                CounterStore.Category category = snapshot.categories.get(0);
                bindTile(app, view, android.R.id.background, snapshot, category);
                Intent click = tapIntent(app, widgetId)
                        .setData(widgetUri(widgetId).buildUpon().appendPath(Long.toString(snapshot.project.id))
                                .appendPath(Long.toString(category.id)).build());
                addCategory(click, snapshot, category);
                view.setOnClickPendingIntent(android.R.id.background, PendingIntent.getBroadcast(
                        app, widgetId, click, PendingIntent.FLAG_IMMUTABLE));
                manager.updateAppWidget(widgetId, view);
            } else {
                manager.updateAppWidget(widgetId, categoryGrid(app, widgetId, options, snapshot));
                if (Build.VERSION.SDK_INT < 31) {
                    manager.notifyAppWidgetViewDataChanged(widgetId, R.id.widget_grid);
                }
            }
        }
    }

    private static RemoteViews categoryGrid(Context app, int widgetId, Bundle options, Snapshot snapshot) {
        if (Build.VERSION.SDK_INT >= 31) {
            ArrayList<SizeF> sizes = options.getParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES);
            if (sizes != null && !sizes.isEmpty() && sizes.size() <= 16) {
                Map<SizeF, RemoteViews> layouts = new HashMap<>();
                for (SizeF size : sizes) {
                    int columns = columns((int) size.getWidth(), snapshot.categories.size());
                    layouts.put(size, grid(app, widgetId, columns, snapshot));
                }
                return new RemoteViews(layouts);
            }
        }
        int width = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 109);
        return grid(app, widgetId, columns(width, snapshot.categories.size()), snapshot);
    }

    static int columns(int width, int categories) {
        int available = Math.max(1, (width - 6) / 92);
        return Math.min(categories, Math.min(GRIDS.length, available));
    }

    private static RemoteViews grid(Context app, int widgetId, int columns, Snapshot snapshot) {
        RemoteViews views = new RemoteViews(app.getPackageName(), GRIDS[columns - 1]);
        if (Build.VERSION.SDK_INT >= 31) {
            RemoteViews.RemoteCollectionItems.Builder items = new RemoteViews.RemoteCollectionItems.Builder()
                    .setHasStableIds(true)
                    .setViewTypeCount(1);
            for (CounterStore.Category category : snapshot.categories) {
                items.addItem(category.id, gridTile(app, snapshot, category));
            }
            views.setRemoteAdapter(R.id.widget_grid, items.build());
        } else {
            Intent service = new Intent(app, WidgetCollectionService.class).setData(widgetUri(widgetId));
            views.setRemoteAdapter(R.id.widget_grid, service);
        }
        int flags = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
        PendingIntent template = PendingIntent.getBroadcast(app, widgetId, tapIntent(app, widgetId), flags);
        views.setPendingIntentTemplate(R.id.widget_grid, template);
        return views;
    }

    static RemoteViews gridTile(Context context, Snapshot snapshot, CounterStore.Category category) {
        RemoteViews view = new RemoteViews(context.getPackageName(), R.layout.widget_tile);
        bindTile(context, view, R.id.widget_tile, snapshot, category);
        view.setOnClickFillInIntent(R.id.widget_tile, addCategory(new Intent(), snapshot, category));
        return view;
    }

    private static void bindTile(Context context, RemoteViews view, int tile, Snapshot snapshot,
                                 CounterStore.Category category) {
        String total = Long.toString(snapshot.totals.getOrDefault(category.id, 0L));
        view.setTextViewText(R.id.widget_name, category.name);
        view.setTextViewText(R.id.widget_count, total);
        view.setContentDescription(tile,
                context.getString(R.string.widget_count_action, category.name, snapshot.project.period.title, total));
    }

    private static Intent tapIntent(Context app, int widgetId) {
        return new Intent(app, CounterWidget.class).setAction(ACTION_INCREMENT).setData(widgetUri(widgetId))
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId);
    }

    private static Intent addCategory(Intent intent, Snapshot snapshot, CounterStore.Category category) {
        return intent.putExtra(EXTRA_PROJECT_ID, snapshot.project.id).putExtra(EXTRA_CATEGORY_ID, category.id);
    }

    private static Uri widgetUri(int widgetId) {
        return new Uri.Builder().scheme("simplecounter").authority("widget")
                .appendPath(Integer.toString(widgetId)).build();
    }

    static final class Snapshot {
        final CounterStore.Project project;
        final List<CounterStore.Category> categories;
        final Map<Long, Long> totals;

        Snapshot(Context app, CounterStore store) {
            project = store.selectedProject(CounterStore.preferences(app));
            categories = store.categories(project.id, true);
            totals = store.totals(project.id, project.period, LocalDate.now());
        }
    }
}
