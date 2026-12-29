package com.termux.app.github;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Persistent private list for repositories saved with the Save now action.
 * There is intentionally no expiry, automatic cleanup, or delete action.
 */
public final class SavedGitHubRepositoryStore {
    private static final String PREFS = "saved_github_repositories";
    private static final String KEY_ITEMS = "items";

    private SavedGitHubRepositoryStore() {}

    public static synchronized void save(Context context,
            GitHubRepositoryAnalyzer.Analysis analysis, String originalUrl) throws JSONException {
        SharedPreferences preferences = context.getApplicationContext()
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        JSONArray current = new JSONArray(preferences.getString(KEY_ITEMS, "[]"));
        JSONArray updated = new JSONArray();
        boolean replaced = false;

        for (int i = 0; i < current.length(); i++) {
            JSONObject item = current.optJSONObject(i);
            if (item == null) continue;
            if (originalUrl.equalsIgnoreCase(item.optString("url"))) {
                updated.put(toJson(analysis, originalUrl));
                replaced = true;
            } else {
                updated.put(item);
            }
        }
        if (!replaced) updated.put(toJson(analysis, originalUrl));

        if (!preferences.edit().putString(KEY_ITEMS, updated.toString()).commit())
            throw new JSONException("Could not persist the saved repository list.");
    }

    public static synchronized List<SavedRepository> list(Context context) throws JSONException {
        SharedPreferences preferences = context.getApplicationContext()
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        JSONArray current = new JSONArray(preferences.getString(KEY_ITEMS, "[]"));
        List<SavedRepository> items = new ArrayList<>();
        for (int i = current.length() - 1; i >= 0; i--) {
            JSONObject item = current.optJSONObject(i);
            if (item == null) continue;
            items.add(new SavedRepository(
                item.optString("url"),
                item.optString("fullName"),
                item.optString("branch"),
                item.optString("description"),
                item.optLong("savedAt", 0L)
            ));
        }
        return items;
    }

    private static JSONObject toJson(GitHubRepositoryAnalyzer.Analysis analysis, String url)
        throws JSONException {
        JSONObject item = new JSONObject();
        item.put("url", url);
        item.put("fullName", analysis.fullName);
        item.put("branch", analysis.branch);
        item.put("description", analysis.description);
        item.put("type", analysis.type);
        item.put("savedAt", System.currentTimeMillis());
        return item;
    }

    public static final class SavedRepository {
        public final String url;
        public final String fullName;
        public final String branch;
        public final String description;
        public final long savedAt;

        SavedRepository(String url, String fullName, String branch,
                        String description, long savedAt) {
            this.url = url;
            this.fullName = fullName;
            this.branch = branch;
            this.description = description;
            this.savedAt = savedAt;
        }
    }
}
