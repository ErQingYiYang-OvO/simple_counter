package com.simplecounter.mobile;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.database.sqlite.SQLiteStatement;

import java.io.IOException;
import java.io.Writer;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

final class CounterStore extends SQLiteOpenHelper {
    static final long ALL_PROJECTS = -1;
    static final String SELECTED_PROJECT = "selected_project";
    private static final long DEFAULT_PROJECT = 1;
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT);

    enum Period {
        DAY("今天"), MONTH("本月"), ALL("长期");

        final String title;

        Period(String title) {
            this.title = title;
        }
    }

    static final class Project {
        final long id;
        final String name;
        final Period period;

        Project(long id, String name, Period period) {
            this.id = id;
            this.name = name;
            this.period = period;
        }
    }

    static final class Category {
        final long id;
        final String name;

        Category(long id, String name) {
            this.id = id;
            this.name = name;
        }
    }

    static final class Entry {
        final long id;
        final String category;
        final String time;
        final boolean revoked;

        Entry(long id, String category, String time, boolean revoked) {
            this.id = id;
            this.category = category;
            this.time = time;
            this.revoked = revoked;
        }
    }

    CounterStore(Context context) {
        super(context.getApplicationContext(), "counter.db", null, 1);
        setWriteAheadLoggingEnabled(true);
    }

    static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("counter_settings", Context.MODE_PRIVATE);
    }

    @Override
    public void onConfigure(SQLiteDatabase db) {
        db.setForeignKeyConstraintsEnabled(true);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE projects (id INTEGER PRIMARY KEY, name TEXT NOT NULL,"
                + " period TEXT NOT NULL)");
        db.execSQL("CREATE TABLE categories (id INTEGER PRIMARY KEY,"
                + " project_id INTEGER NOT NULL REFERENCES projects(id), name TEXT NOT NULL,"
                + " position INTEGER NOT NULL, active INTEGER NOT NULL DEFAULT 1)");
        db.execSQL("CREATE TABLE entries (id INTEGER PRIMARY KEY,"
                + " project_id INTEGER NOT NULL REFERENCES projects(id),"
                + " category_id INTEGER NOT NULL REFERENCES categories(id),"
                + " day TEXT NOT NULL, time TEXT NOT NULL, revoked_day TEXT)");
        db.execSQL("CREATE INDEX categories_by_project ON categories(project_id, active, position)");
        db.execSQL("CREATE INDEX entries_by_project_day ON entries(project_id, day, time, id)");
        db.execSQL("CREATE INDEX entries_by_revocation ON entries(revoked_day)"
                + " WHERE revoked_day IS NOT NULL");
        db.execSQL("INSERT INTO projects (id, name, period) VALUES (1, '我的计数', 'DAY')");
        db.execSQL("INSERT INTO categories (project_id, name, position) VALUES (1, '计数', 0)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        throw new IllegalStateException("Unknown database upgrade");
    }

    List<Project> projects() {
        List<Project> projects = new ArrayList<>();
        try (Cursor rows = getReadableDatabase().rawQuery("SELECT id, name, period FROM projects ORDER BY id", null)) {
            while (rows.moveToNext()) {
                projects.add(new Project(rows.getLong(0), rows.getString(1), Period.valueOf(rows.getString(2))));
            }
        }
        return projects;
    }

    Project selectedProject(SharedPreferences preferences) {
        return project(preferences.getLong(SELECTED_PROJECT, DEFAULT_PROJECT));
    }

    Project project(long id) {
        List<Project> projects = projects();
        for (Project candidate : projects) {
            if (candidate.id == id) {
                return candidate;
            }
        }
        return projects.get(0);
    }

    List<Category> categories(long projectId, boolean active) {
        List<Category> categories = new ArrayList<>();
        try (Cursor rows = getReadableDatabase().rawQuery(
                "SELECT id, name FROM categories WHERE project_id = ? AND active = ? ORDER BY position, id",
                new String[] {Long.toString(projectId), active ? "1" : "0"})) {
            while (rows.moveToNext()) {
                categories.add(new Category(rows.getLong(0), rows.getString(1)));
            }
        }
        return categories;
    }

    long saveProject(long projectId, String name, List<Category> categories) {
        if (categories.isEmpty() || categories.size() > 16) {
            throw new IllegalArgumentException("Expected one to sixteen categories");
        }
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            ContentValues project = new ContentValues();
            project.put("name", name);
            if (projectId == 0) {
                project.put("period", Period.DAY.name());
                projectId = db.insertOrThrow("projects", null, project);
            } else {
                db.update("projects", project, "id = ?", new String[] {Long.toString(projectId)});
            }

            Set<Long> retained = new HashSet<>();
            for (int i = 0; i < categories.size(); i++) {
                Category category = categories.get(i);
                ContentValues values = new ContentValues();
                values.put("name", category.name);
                values.put("position", i);
                values.put("active", 1);
                if (category.id == 0) {
                    values.put("project_id", projectId);
                    retained.add(db.insertOrThrow("categories", null, values));
                } else {
                    int changed = db.update("categories", values, "id = ? AND project_id = ?",
                            new String[] {Long.toString(category.id), Long.toString(projectId)});
                    if (changed != 1) {
                        throw new IllegalArgumentException("Category does not belong to project");
                    }
                    retained.add(category.id);
                }
            }
            ContentValues inactive = new ContentValues();
            inactive.put("active", 0);
            for (Category category : categories(projectId, true)) {
                if (!retained.contains(category.id)) {
                    db.update("categories", inactive, "id = ?", new String[] {Long.toString(category.id)});
                }
            }
            db.setTransactionSuccessful();
            return projectId;
        } finally {
            db.endTransaction();
        }
    }

    void setPeriod(long projectId, Period period) {
        ContentValues values = new ContentValues();
        values.put("period", period.name());
        getWritableDatabase().update("projects", values, "id = ?", new String[] {Long.toString(projectId)});
    }

    boolean count(long projectId, long categoryId, LocalDateTime now) {
        try (SQLiteStatement insert = getWritableDatabase().compileStatement(
                "INSERT INTO entries (project_id, category_id, day, time)"
                        + " SELECT project_id, id, ?, ? FROM categories"
                        + " WHERE project_id = ? AND id = ? AND active = 1")) {
            insert.bindString(1, now.toLocalDate().toString());
            insert.bindString(2, now.format(CLOCK));
            insert.bindLong(3, projectId);
            insert.bindLong(4, categoryId);
            return insert.executeInsert() != -1;
        }
    }

    Map<Long, Long> totals(long projectId, Period period, LocalDate today) {
        String query = "SELECT category_id, COUNT(*) FROM entries WHERE project_id = ? AND revoked_day IS NULL";
        List<String> args = new ArrayList<>();
        args.add(Long.toString(projectId));
        switch (period) {
            case DAY:
                query += " AND day = ?";
                args.add(today.toString());
                break;
            case MONTH:
                LocalDate first = today.withDayOfMonth(1);
                query += " AND day >= ? AND day < ?";
                args.add(first.toString());
                args.add(first.plusMonths(1).toString());
                break;
            case ALL:
                break;
        }
        Map<Long, Long> totals = new HashMap<>();
        try (Cursor rows = getReadableDatabase().rawQuery(query + " GROUP BY category_id", args.toArray(new String[0]))) {
            while (rows.moveToNext()) {
                totals.put(rows.getLong(0), rows.getLong(1));
            }
        }
        return totals;
    }

    boolean revoke(long projectId, long entryId, LocalDate today) {
        ContentValues values = new ContentValues();
        values.put("revoked_day", today.toString());
        return getWritableDatabase().update("entries", values,
                "project_id = ? AND id = ? AND revoked_day IS NULL",
                new String[] {Long.toString(projectId), Long.toString(entryId)}) == 1;
    }

    void purgeRevocations(LocalDate today) {
        getWritableDatabase().delete("entries", "revoked_day < ?", new String[] {today.toString()});
    }

    List<Entry> entries(long projectId, LocalDate day, LocalDate today) {
        List<Entry> entries = new ArrayList<>();
        try (Cursor rows = getReadableDatabase().rawQuery(
                "SELECT e.id, c.name, e.time, e.revoked_day FROM entries e"
                        + " JOIN categories c ON e.category_id = c.id"
                        + " WHERE e.project_id = ? AND e.day = ? AND (e.revoked_day IS NULL OR e.revoked_day >= ?)"
                        + " ORDER BY e.time DESC, e.id DESC",
                new String[] {Long.toString(projectId), day.toString(), today.toString()})) {
            while (rows.moveToNext()) {
                entries.add(new Entry(rows.getLong(0), rows.getString(1), rows.getString(2), !rows.isNull(3)));
            }
        }
        return entries;
    }

    LocalDate adjacentDay(long projectId, LocalDate day, LocalDate today, boolean older) {
        String direction = older ? "< ? ORDER BY day DESC" : "> ? ORDER BY day ASC";
        try (Cursor rows = getReadableDatabase().rawQuery(
                "SELECT day FROM entries WHERE project_id = ?"
                        + " AND (revoked_day IS NULL OR revoked_day >= ?) AND day " + direction + " LIMIT 1",
                new String[] {Long.toString(projectId), today.toString(), day.toString()})) {
            return rows.moveToFirst() ? LocalDate.parse(rows.getString(0)) : null;
        }
    }

    void writeCsv(long projectId, Writer writer) throws IOException {
        writer.write("\uFEFF项目,类别,日期,时间,增量\r\n");
        SQLiteDatabase db = getReadableDatabase();
        boolean all = projectId == ALL_PROJECTS;
        String projectFilter = all ? "" : " AND e.project_id = ?";
        String[] args = all ? null : new String[] {Long.toString(projectId)};
        db.beginTransactionNonExclusive();
        try (Cursor rows = db.rawQuery(
                "SELECT p.name, c.name, e.day, e.time FROM entries e"
                        + " JOIN projects p ON e.project_id = p.id JOIN categories c ON e.category_id = c.id"
                        + " WHERE e.revoked_day IS NULL" + projectFilter + " ORDER BY e.day, e.time, e.id", args)) {
            while (rows.moveToNext()) {
                writeName(writer, rows.getString(0));
                writer.write(',');
                writeName(writer, rows.getString(1));
                writer.write(',');
                writer.write(rows.getString(2));
                writer.write(',');
                writer.write(rows.getString(3));
                writer.write(",1\r\n");
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    private void writeName(Writer writer, String name) throws IOException {
        writer.write('"');
        if (!name.isEmpty() && "=+-@＝＋－＠".indexOf(name.charAt(0)) >= 0) {
            writer.write('\'');
        }
        writer.write(name.replace("\"", "\"\""));
        writer.write('"');
    }
}
