package com.limelight.preferences;

import android.content.Context;
import android.content.DialogInterface;
import android.preference.DialogPreference;
import android.util.AttributeSet;
import android.widget.Toast;

import com.limelight.R;

/**
 * 9D Mobile: "Reset 9D key positions" setting. Clears the saved layout of the
 * on-screen 9D keys so the default layout is used again on the next stream.
 */
public class ConfirmDelete9dKeysPreference extends DialogPreference {
    // Same file name as NineDKeyOverlay.PREFS
    static final String PREFS_9D_KEYS = "OSC_9D";

    public ConfirmDelete9dKeysPreference(Context context, AttributeSet attrs, int defStyleAttr, int defStyleRes) {
        super(context, attrs, defStyleAttr, defStyleRes);
    }

    public ConfirmDelete9dKeysPreference(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    public ConfirmDelete9dKeysPreference(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public ConfirmDelete9dKeysPreference(Context context) {
        super(context);
    }

    public void onClick(DialogInterface dialog, int which) {
        if (which == DialogInterface.BUTTON_POSITIVE) {
            getContext().getSharedPreferences(PREFS_9D_KEYS, Context.MODE_PRIVATE).edit().clear().apply();
            Toast.makeText(getContext(), R.string.toast_reset_9d_keys_success, Toast.LENGTH_SHORT).show();
        }
    }
}
