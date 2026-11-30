package com.simplecounter.mobile;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

final class HistoryData {
    static final int PAGE_SIZE = 100;
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("uuuu年M月d日", Locale.CHINA);
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("uuuu年M月", Locale.CHINA);

    enum Kind { SECTION, TOTAL, ENTRY }

    static final class Row {
        final Kind kind;
        final String title;
        final String totals;
        final CounterStore.Entry entry;

        Row(Kind kind, String title, String totals, CounterStore.Entry entry) {
            this.kind = kind;
            this.title = title;
            this.totals = totals;
            this.entry = entry;
        }
    }

    static final class Series {
        final String name;
        final int colorIndex;
        final long[] points;

        Series(String name, int colorIndex, long[] points) {
            this.name = name;
            this.colorIndex = colorIndex;
            this.points = points;
        }
    }

    static final class Trend {
        final String title;
        final List<String> labels;
        final List<Series> series;

        Trend(String title, List<String> labels, List<Series> series) {
            this.title = title;
            this.labels = labels;
            this.series = series;
        }
    }

    private final CounterStore store;
    private final long projectId;
    private final CounterStore.HistoryUnit unit;
    private final LocalDate today;
    private final Map<Long, String> names = new LinkedHashMap<>();
    private final Set<Long> activeIds = new HashSet<>();
    private final List<Row> rows = new ArrayList<>();
    private Map<String, Map<Long, Long>> dailyTotals = Collections.emptyMap();
    private Map<String, Map<Long, Long>> monthlyTotals = Collections.emptyMap();
    private LocalDate nextSummaryDate;
    private LocalDate firstSummaryDate;
    private YearMonth currentSection;
    private boolean more;
    private CounterStore.Entry oldest;

    HistoryData(CounterStore store, long projectId, CounterStore.HistoryUnit unit, LocalDate today, int position) {
        this.store = store;
        this.projectId = projectId;
        this.unit = unit;
        this.today = today;
        for (CounterStore.Category category : store.categories(projectId, true)) {
            names.put(category.id, category.name);
            activeIds.add(category.id);
        }
        for (CounterStore.Category category : store.categories(projectId, false)) {
            names.put(category.id, category.name);
        }
        prepareSummaries();
        loadOlder(Math.max(PAGE_SIZE, position + PAGE_SIZE / 2));
    }

    int size() {
        return rows.size();
    }

    Row get(int position) {
        return rows.get(position);
    }

    boolean hasOlder() {
        return more;
    }

    boolean hasMultipleCategories() {
        return names.size() > 1;
    }

    void loadOlder(int limit) {
        if (unit == CounterStore.HistoryUnit.DAY) {
            loadEntries(limit);
        } else {
            loadSummaries(limit);
        }
    }

    private void loadEntries(int limit) {
        List<CounterStore.Entry> page = store.historyEntries(projectId, today, oldest, limit);
        more = page.size() == limit;
        if (page.isEmpty()) {
            return;
        }
        LocalDate priorDay = oldest == null ? null : oldest.day;
        int firstNewDay = 0;
        while (firstNewDay < page.size() && page.get(firstNewDay).day.equals(priorDay)) {
            firstNewDay++;
        }
        oldest = page.get(page.size() - 1);
        Map<String, Map<Long, Long>> totals = firstNewDay == page.size() ? Collections.emptyMap()
                : store.historyTotals(projectId, CounterStore.HistoryUnit.DAY, oldest.day,
                        page.get(firstNewDay).day.plusDays(1));
        for (CounterStore.Entry entry : page) {
            if (!entry.day.equals(priorDay)) {
                addSummary(Kind.SECTION, entry.day.format(DAY),
                        totals.getOrDefault(entry.day.toString(), Collections.emptyMap()));
                priorDay = entry.day;
            }
            rows.add(new Row(Kind.ENTRY, names.get(entry.categoryId), null, entry));
        }
    }

    private void prepareSummaries() {
        if (unit == CounterStore.HistoryUnit.DAY) {
            return;
        }
        if (unit == CounterStore.HistoryUnit.MONTH) {
            dailyTotals = store.historyTotals(projectId, CounterStore.HistoryUnit.DAY, null, null);
            if (dailyTotals.isEmpty()) {
                return;
            }
            monthlyTotals = new HashMap<>();
            dailyTotals.forEach((date, totals) -> {
                String month = date.substring(0, CounterStore.HistoryUnit.MONTH.keyLength);
                Map<Long, Long> sum = monthlyTotals.computeIfAbsent(month, key -> new HashMap<>());
                totals.forEach((category, value) -> sum.merge(category, value, Long::sum));
            });
            firstSummaryDate = LocalDate.parse(Collections.min(dailyTotals.keySet()));
            nextSummaryDate = LocalDate.parse(Collections.max(dailyTotals.keySet()));
            if (nextSummaryDate.isBefore(today)) {
                nextSummaryDate = today;
            }
        } else {
            monthlyTotals = store.historyTotals(projectId, CounterStore.HistoryUnit.MONTH, null, null);
            if (monthlyTotals.isEmpty()) {
                return;
            }
            firstSummaryDate = YearMonth.parse(Collections.min(monthlyTotals.keySet())).atDay(1);
            nextSummaryDate = YearMonth.parse(Collections.max(monthlyTotals.keySet())).atDay(1);
            LocalDate thisMonth = today.withDayOfMonth(1);
            if (nextSummaryDate.isBefore(thisMonth)) {
                nextSummaryDate = thisMonth;
            }
        }
        more = true;
    }

    private void loadSummaries(int limit) {
        int target = rows.size() + limit;
        while (more && rows.size() < target) {
            YearMonth month = YearMonth.from(nextSummaryDate);
            if (!month.equals(currentSection)) {
                addSummary(Kind.SECTION, month.format(MONTH),
                        monthlyTotals.getOrDefault(month.toString(), Collections.emptyMap()));
                currentSection = month;
            }
            if (unit == CounterStore.HistoryUnit.MONTH) {
                addSummary(Kind.TOTAL, nextSummaryDate.getDayOfMonth() + "日",
                        dailyTotals.getOrDefault(nextSummaryDate.toString(), Collections.emptyMap()));
                nextSummaryDate = nextSummaryDate.minusDays(1);
            } else {
                nextSummaryDate = nextSummaryDate.minusMonths(1);
            }
            more = !nextSummaryDate.isBefore(firstSummaryDate);
        }
    }

    private void addSummary(Kind kind, String title, Map<Long, Long> totals) {
        StringBuilder summary = new StringBuilder();
        names.forEach((id, name) -> {
            if (activeIds.contains(id) || totals.containsKey(id)) {
                if (summary.length() > 0) {
                    summary.append("  ");
                }
                summary.append(name).append(':').append(totals.getOrDefault(id, 0L));
            }
        });
        rows.add(new Row(kind, title, summary.toString(), null));
    }

    Trend trend() {
        LocalDate first = null;
        if (unit == CounterStore.HistoryUnit.DAY) {
            first = today.withDayOfMonth(1);
        } else if (unit == CounterStore.HistoryUnit.MONTH) {
            first = today.withDayOfYear(1);
        }
        Map<String, Map<Long, Long>> totals = store.historyTotals(projectId, unit, first, today.plusDays(1));
        List<String> keys = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        String title;
        int elapsed;
        switch (unit) {
            case DAY:
                title = today.format(MONTH) + " · 每日";
                elapsed = today.getDayOfMonth();
                for (int day = 1; day <= today.lengthOfMonth(); day++) {
                    keys.add(today.withDayOfMonth(day).toString());
                    labels.add(day + "日");
                }
                break;
            case MONTH:
                title = today.getYear() + "年 · 每月";
                elapsed = today.getMonthValue();
                for (int month = 1; month <= 12; month++) {
                    keys.add(YearMonth.of(today.getYear(), month).toString());
                    labels.add(month + "月");
                }
                break;
            case YEAR:
                title = "历年";
                int firstYear = today.getYear();
                for (String key : totals.keySet()) {
                    firstYear = Math.min(firstYear, Integer.parseInt(key));
                }
                for (int year = firstYear; year <= today.getYear(); year++) {
                    keys.add(Integer.toString(year));
                    labels.add(year + "年");
                }
                elapsed = labels.size();
                break;
            default:
                throw new IllegalStateException("Unsupported history unit");
        }

        Set<Long> counted = new HashSet<>();
        totals.values().forEach(bucket -> counted.addAll(bucket.keySet()));
        List<Series> series = new ArrayList<>();
        int color = 0;
        for (Map.Entry<Long, String> category : names.entrySet()) {
            long id = category.getKey();
            if (activeIds.contains(id) || counted.contains(id)) {
                long[] points = new long[elapsed];
                for (int i = 0; i < elapsed; i++) {
                    points[i] = totals.getOrDefault(keys.get(i), Collections.emptyMap()).getOrDefault(id, 0L);
                }
                series.add(new Series(category.getValue(), color, points));
            }
            color++;
        }
        return new Trend(title, labels, series);
    }
}
