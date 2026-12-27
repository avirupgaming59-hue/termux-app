package com.termux.app.security;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;

import java.lang.reflect.Method;

/**
 * Runtime adapter for Android's opt-in Advanced Protection Mode.
 *
 * Reflection keeps the app loadable on older Android releases (including API 21-35).
 * On Android API 36+, a missing permission/service or failed query is treated
 * conservatively as strict mode so an unavailable query cannot bypass the
 * additional font-source policy. Older Android versions have no AAPM API.
 */
public final class TermuxSecurityPolicy {

    private static final int ADVANCED_PROTECTION_API = 36;
    private static final String QUERY_PERMISSION =
        "android.permission.QUERY_ADVANCED_PROTECTION_MODE";
    private static final String ADVANCED_PROTECTION_SERVICE = Context.ADVANCED_PROTECTION_SERVICE;

    private TermuxSecurityPolicy() { }

    public static boolean isAdvancedProtectionEnabled(Context context) {
        if (context == null || Build.VERSION.SDK_INT < ADVANCED_PROTECTION_API) return false;

        try {
            if (context.checkSelfPermission(QUERY_PERMISSION) != PackageManager.PERMISSION_GRANTED) {
                return true;
            }

            Object manager = context.getSystemService(ADVANCED_PROTECTION_SERVICE);
            if (manager == null) return true;

            Method query = manager.getClass().getMethod("isAdvancedProtectionEnabled");
            Object result = query.invoke(manager);
            return !(result instanceof Boolean) || (Boolean) result;
        } catch (ReflectiveOperationException | SecurityException | LinkageError error) {
            return true;
        }
    }
}
