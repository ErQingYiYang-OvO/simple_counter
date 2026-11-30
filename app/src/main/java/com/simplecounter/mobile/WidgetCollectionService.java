package com.simplecounter.mobile;

import android.content.Intent;
import android.widget.RemoteViews;
import android.widget.RemoteViewsService;

public final class WidgetCollectionService extends RemoteViewsService {
    @Override
    public RemoteViewsFactory onGetViewFactory(Intent intent) {
        return new Collection();
    }

    private final class Collection implements RemoteViewsFactory {
        private volatile CounterWidget.Snapshot snapshot;

        @Override
        public void onCreate() {
            onDataSetChanged();
        }

        @Override
        public void onDataSetChanged() {
            try (CounterStore store = new CounterStore(WidgetCollectionService.this)) {
                snapshot = new CounterWidget.Snapshot(WidgetCollectionService.this, store);
            }
        }

        @Override
        public void onDestroy() {
            snapshot = null;
        }

        @Override
        public int getCount() {
            CounterWidget.Snapshot data = snapshot;
            return data == null ? 0 : data.categories.size();
        }

        @Override
        public RemoteViews getViewAt(int position) {
            CounterWidget.Snapshot data = snapshot;
            if (data == null || position < 0 || position >= data.categories.size()) {
                return null;
            }
            return CounterWidget.gridTile(WidgetCollectionService.this, data, data.categories.get(position));
        }

        @Override
        public RemoteViews getLoadingView() {
            return null;
        }

        @Override
        public int getViewTypeCount() {
            return 1;
        }

        @Override
        public long getItemId(int position) {
            CounterWidget.Snapshot data = snapshot;
            return data != null && position >= 0 && position < data.categories.size()
                    ? data.categories.get(position).id : -1;
        }

        @Override
        public boolean hasStableIds() {
            return true;
        }
    }
}
