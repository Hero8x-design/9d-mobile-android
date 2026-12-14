package com.limelight.utils;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.graphics.Typeface;
import android.media.MediaCodecInfo;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import com.limelight.LimeLog;
import com.limelight.R;
import com.limelight.binding.video.MediaCodecHelper;
import com.limelight.preferences.GlPreferences;

import java.util.ArrayList;
import java.util.List;

/**
 * 9D Remote: "Choose the game frame" list shown before every fresh launch of the game
 * (MOBILE-FRAME.md section 2). One tap = start with that frame; Cancel = start nothing.
 */
public final class NineDFramePicker {
    public interface Callback {
        /** {@link NineDFrame#FIT} or "WxH". */
        void onFrameChosen(String frame);
    }

    private static final int HIGHLIGHT_COLOR = 0x55D4A017;

    private NineDFramePicker() {
    }

    private static final class Row {
        final String frame;
        final String title;
        final String summary;

        Row(String frame, String title, String summary) {
            this.frame = frame;
            this.title = title;
            this.summary = summary;
        }
    }

    /**
     * Shows the picker. {@code onCancel} runs on Cancel, Back or a tap outside.
     * Returns the dialog so the caller can dismiss it when it goes away.
     */
    public static AlertDialog show(final Activity activity, String pcUuid,
                                   final Callback callback, final Runnable onCancel) {
        final List<Row> rows = new ArrayList<>();
        rows.add(new Row(NineDFrame.FIT,
                activity.getString(R.string.nd_frame_fit),
                activity.getString(R.string.nd_frame_fit_summary)));
        for (int[] size : decodableSizes(activity)) {
            rows.add(new Row(NineDFrame.format(size[0], size[1]),
                    size[0] + " x " + size[1],
                    NineDFrame.ratioLabel(size[0], size[1])));
        }

        // Last choice for this PC is highlighted (fit if it is no longer offered)
        String last = NineDFrame.lastChoice(activity, pcUuid);
        int selected = 0;
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).frame.equals(last)) {
                selected = i;
                break;
            }
        }
        final int selectedRow = selected;
        final String lastSuffix = activity.getString(R.string.nd_frame_last);
        final float dp = activity.getResources().getDisplayMetrics().density;

        final ListView list = new ListView(activity);
        TextView explain = new TextView(activity);
        explain.setText(R.string.nd_frame_explain);
        explain.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        explain.setPadding(Math.round(24 * dp), Math.round(4 * dp), Math.round(24 * dp), Math.round(10 * dp));
        list.addHeaderView(explain, null, false);

        list.setAdapter(new BaseAdapter() {
            @Override
            public int getCount() {
                return rows.size();
            }

            @Override
            public Object getItem(int position) {
                return rows.get(position);
            }

            @Override
            public long getItemId(int position) {
                return position;
            }

            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                Row row = rows.get(position);
                LinearLayout layout = new LinearLayout(activity);
                layout.setOrientation(LinearLayout.VERTICAL);
                layout.setPadding(Math.round(24 * dp), Math.round(8 * dp), Math.round(24 * dp), Math.round(8 * dp));
                layout.setLayoutParams(new AbsListView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

                TextView title = new TextView(activity);
                title.setText(row.title);
                title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
                layout.addView(title);

                TextView summary = new TextView(activity);
                summary.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
                if (position == selectedRow) {
                    summary.setText(row.summary + "  " + lastSuffix);
                    title.setTypeface(Typeface.DEFAULT_BOLD);
                    layout.setBackgroundColor(HIGHLIGHT_COLOR);
                }
                else {
                    summary.setText(row.summary);
                }
                summary.setAlpha(0.8f);
                layout.addView(summary);
                return layout;
            }
        });

        final boolean[] done = {false};
        final AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(R.string.nd_frame_title)
                .setView(list)
                .setNegativeButton(R.string.nd_quit_cancel, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        if (!done[0]) {
                            done[0] = true;
                            if (onCancel != null) {
                                onCancel.run();
                            }
                        }
                    }
                })
                .setOnCancelListener(new DialogInterface.OnCancelListener() {
                    @Override
                    public void onCancel(DialogInterface d) {
                        if (!done[0]) {
                            done[0] = true;
                            if (onCancel != null) {
                                onCancel.run();
                            }
                        }
                    }
                })
                .create();

        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                // position counts the header view
                Object item = parent.getItemAtPosition(position);
                if (!(item instanceof Row) || done[0]) {
                    return;
                }
                done[0] = true;
                dialog.dismiss();
                LimeLog.info("9D frame chosen: " + ((Row) item).frame);
                callback.onFrameChosen(((Row) item).frame);
            }
        });

        dialog.show();
        if (selectedRow > 0) {
            // Bring the highlighted row into view, scrolling only as far as needed so the
            // explanation stays on screen when it can (+ header count for the position)
            final int position = selectedRow + list.getHeaderViewsCount();
            list.post(new Runnable() {
                @Override
                public void run() {
                    list.smoothScrollToPosition(position);
                }
            });
        }
        return dialog;
    }

    // Sizes the decoders of this phone can take, worked out once per process
    private static List<int[]> cachedDecodableSizes;

    /**
     * The entries of {@link NineDFrame#SIZES} that the H.264 decoder the stream would use (and
     * the HEVC one, if the phone has one) can take. Unknown answers count as supported.
     */
    private static synchronized List<int[]> decodableSizes(Activity activity) {
        if (cachedDecodableSizes != null) {
            return cachedDecodableSizes;
        }

        // The picker runs before Game (which is where MediaCodecHelper normally gets set up), so
        // set it up here the same way Game.onCreate does. Calling it again later is a no-op.
        MediaCodecInfo avc = null, hevc = null;
        boolean decodersKnown;
        try {
            MediaCodecHelper.initialize(activity, GlPreferences.readPreferences(activity).glRenderer);
            avc = MediaCodecHelper.findProbableSafeDecoder("video/avc",
                    MediaCodecInfo.CodecProfileLevel.AVCProfileHigh);
            if (avc == null) {
                avc = MediaCodecHelper.findFirstDecoder("video/avc");
            }
            hevc = MediaCodecHelper.findProbableSafeDecoder("video/hevc", -1);
            decodersKnown = true;
        } catch (Exception e) {
            LimeLog.warning("9D frame: decoder lookup failed, every size is offered: " + e);
            decodersKnown = false;
        }

        List<int[]> sizes = new ArrayList<>();
        for (int[] size : NineDFrame.SIZES) {
            if (decodersKnown && (!supports(avc, "video/avc", size[0], size[1]) ||
                    !supports(hevc, "video/hevc", size[0], size[1]))) {
                LimeLog.info("9D frame " + size[0] + "x" + size[1] + " hidden: not supported by the decoder");
                continue;
            }
            sizes.add(size);
        }
        LimeLog.info("9D frame: decoders " + (avc != null ? avc.getName() : "none") + " / " +
                (hevc != null ? hevc.getName() : "none") + ", " + sizes.size() + " of " +
                NineDFrame.SIZES.length + " sizes offered");

        // Keep the answer only when the decoders could be looked up (try again next time if not)
        if (decodersKnown) {
            cachedDecodableSizes = sizes;
        }
        return sizes;
    }

    private static boolean supports(MediaCodecInfo info, String mime, int width, int height) {
        if (info == null) {
            return true;
        }
        try {
            boolean hasType = false;
            for (String type : info.getSupportedTypes()) {
                if (type.equalsIgnoreCase(mime)) {
                    hasType = true;
                    break;
                }
            }
            if (!hasType) {
                // findPreferredDecoder() may return a decoder of another type
                return true;
            }
            MediaCodecInfo.VideoCapabilities caps = info.getCapabilitiesForType(mime).getVideoCapabilities();
            return caps == null || caps.isSizeSupported(width, height);
        } catch (Exception e) {
            // Some decoders throw from getCapabilitiesForType(): do not hide sizes for that
            LimeLog.warning("9D frame: capability check failed for " + info.getName() + ": " + e);
            return true;
        }
    }
}
