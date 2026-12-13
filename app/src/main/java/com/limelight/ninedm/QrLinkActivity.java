package com.limelight.ninedm;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

import com.limelight.PcView;

/**
 * 9D Mobile: opened by a ninedm://pair link (or the legacy 9dm://pair; e.g. when the phone's camera app scans the
 * launcher's QR code). It only hands the link to PcView, which asks the user to confirm
 * before pairing: a link alone never pairs anything.
 */
public class QrLinkActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        String data = getIntent() != null ? getIntent().getDataString() : null;
        if (data != null) {
            Intent i = new Intent(this, PcView.class);
            i.putExtra(PcView.EXTRA_QR, data);
            // NEW_TASK: the link may come from another app's task (camera, browser);
            // PcView must open in our own task and reuse the existing PcView if there is one.
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(i);
        }
        finish();
    }
}
