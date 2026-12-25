package com.adasplus.adas.adas;

import android.app.IntentService;
import android.content.Intent;
import android.util.Log;

/**
 * Minimal stub replacing the original online-update service.
 * ADAS engine files are loaded from the bundled asset zip at install time;
 * online engine updates are intentionally disabled in this ADAS-only build.
 */
public class AdasService extends IntentService {
    public AdasService() {
        super("AdasService");
    }

    @Override
    protected void onHandleIntent(Intent intent) {
        Log.i("Adas", "AdasService stub: online update disabled");
    }
}
