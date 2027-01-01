package com.termux.app.storage;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Receives a private, local-only signal emitted after a terminal command or settings change. */
public final class AdaptiveStorageEngineReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !AdaptiveStorageEngine.ACTION_TRIGGER.equals(intent.getAction())) return;
        AdaptiveStorageEngine.schedule(context);
    }
}
