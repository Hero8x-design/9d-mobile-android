package com.limelight;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.net.UnknownHostException;
import java.util.concurrent.atomic.AtomicBoolean;

import com.limelight.binding.PlatformBinding;
import com.limelight.binding.crypto.AndroidCryptoProvider;
import com.limelight.computers.ComputerManagerListener;
import com.limelight.computers.ComputerManagerService;
import com.limelight.grid.PcGridAdapter;
import com.limelight.grid.assets.DiskAssetLoader;
import com.limelight.ninedm.QrPayload;
import com.limelight.nvstream.http.ComputerDetails;
import com.limelight.nvstream.http.HostHttpResponseException;
import com.limelight.nvstream.http.NineDApp;
import com.limelight.nvstream.http.NvApp;
import com.limelight.nvstream.http.NvHTTP;
import com.limelight.nvstream.http.PairingManager;
import com.limelight.nvstream.http.PairingManager.PairState;
import com.limelight.nvstream.wol.WakeOnLanSender;
import com.limelight.preferences.AddComputerManually;
import com.limelight.preferences.GlPreferences;
import com.limelight.preferences.PreferenceConfiguration;
import com.limelight.preferences.StreamSettings;
import com.limelight.ui.AdapterFragment;
import com.limelight.ui.AdapterFragmentCallbacks;
import com.limelight.utils.CacheHelper;
import com.limelight.utils.Dialog;
import com.limelight.utils.HelpLauncher;
import com.limelight.utils.ServerHelper;
import com.limelight.utils.ShortcutHelper;
import com.limelight.utils.SpinnerDialog;
import com.limelight.utils.UiHelper;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.app.Service;
import android.content.ComponentName;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.res.Configuration;
import android.opengl.GLSurfaceView;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.preference.PreferenceManager;
import android.view.ContextMenu;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ContextMenu.ContextMenuInfo;
import android.view.View.OnClickListener;
import android.widget.AbsListView;
import android.widget.AdapterView;
import android.widget.AdapterView.OnItemClickListener;
import android.widget.ImageButton;
import android.widget.RelativeLayout;
import android.widget.Toast;
import android.widget.AdapterView.AdapterContextMenuInfo;

import com.journeyapps.barcodescanner.ScanIntentResult;
import com.journeyapps.barcodescanner.ScanOptions;

import org.xmlpull.v1.XmlPullParserException;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

public class PcView extends Activity implements AdapterFragmentCallbacks {
    // 9D Mobile: QR pairing with the 9D launcher
    public static final String EXTRA_QR = "online.ninedragons.QR";
    /** Give up waiting for the launcher to enter the PIN after this long */
    private static final long QR_PAIR_TIMEOUT_MS = 150000;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    /** QR code received before the ComputerManager service was ready (UI thread only) */
    private QrPayload pendingQr;
    /** The user already confirmed pendingQr (it came from a link) */
    private boolean pendingQrConfirmed;
    /** A QR pairing is being handled (UI thread only) */
    private boolean qrBusy;
    /** Confirm dialog of a ninedm:// (or legacy 9dm://) link, shown before any network contact */
    private AlertDialog qrLinkDialog;

    // 9D Mobile: on a cold start, open the 9D game on the known PC by itself.
    // Static so returning from the game never chains again in the same app run.
    private static boolean sAutoChainDone;
    /** Cold start with the option on, and the user has not gone anywhere else yet */
    private boolean autoChainArmed;

    private RelativeLayout noPcFoundLayout;
    private PcGridAdapter pcGridAdapter;
    private ShortcutHelper shortcutHelper;
    private ComputerManagerService.ComputerManagerBinder managerBinder;
    private boolean freezeUpdates, runningPolling, inForeground, completeOnCreateCalled;
    private final ServiceConnection serviceConnection = new ServiceConnection() {
        public void onServiceConnected(ComponentName className, IBinder binder) {
            final ComputerManagerService.ComputerManagerBinder localBinder =
                    ((ComputerManagerService.ComputerManagerBinder)binder);

            // Wait in a separate thread to avoid stalling the UI
            new Thread() {
                @Override
                public void run() {
                    // Wait for the binder to be ready
                    localBinder.waitForReady();

                    // Now make the binder visible
                    managerBinder = localBinder;

                    // Start updates
                    startComputerUpdates();

                    // 9D Mobile: handle a QR code that arrived before the service was ready
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (pendingQr != null) {
                                QrPayload q = pendingQr;
                                pendingQr = null;
                                startQr(q, pendingQrConfirmed);
                            }
                        }
                    });

                    // Force a keypair to be generated early to avoid discovery delays
                    new AndroidCryptoProvider(PcView.this).getClientCertificate();
                }
            }.start();
        }

        public void onServiceDisconnected(ComponentName className) {
            managerBinder = null;
        }
    };

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);

        // Only reinitialize views if completeOnCreate() was called
        // before this callback. If it was not, completeOnCreate() will
        // handle initializing views with the config change accounted for.
        // This is not prone to races because both callbacks are invoked
        // in the main thread.
        if (completeOnCreateCalled) {
            // Reinitialize views just in case orientation changed
            initializeViews();
        }
    }

    private final static int PAIR_ID = 2;
    private final static int UNPAIR_ID = 3;
    private final static int WOL_ID = 4;
    private final static int DELETE_ID = 5;
    private final static int RESUME_ID = 6;
    private final static int QUIT_ID = 7;
    private final static int VIEW_DETAILS_ID = 8;
    private final static int TEST_NETWORK_ID = 10;
    private final static int GAMESTREAM_EOL_ID = 11;

    private void initializeViews() {
        setContentView(R.layout.activity_pc_view);

        UiHelper.notifyNewRootView(this);

        // Allow floating expanded PiP overlays while browsing PCs
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setShouldDockBigOverlays(false);
        }

        // Set default preferences if we've never been run
        PreferenceManager.setDefaultValues(this, R.xml.preferences, false);

        // Set the correct layout for the PC grid
        pcGridAdapter.updateLayoutWithPreferences(this, PreferenceConfiguration.readPreferences(this));

        // Setup the list view
        // 9D Remote: no "add PC by IP" button, PCs are only added by the 9D launcher's QR code
        ImageButton settingsButton = findViewById(R.id.settingsButton);
        ImageButton helpButton = findViewById(R.id.helpButton);
        ImageButton scanQrButton = findViewById(R.id.scanQrButton);

        settingsButton.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(PcView.this, StreamSettings.class));
            }
        });
        helpButton.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                HelpLauncher.launchSetupGuide(PcView.this);
            }
        });
        scanQrButton.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                startQrScan();
            }
        });

        // Amazon review didn't like the help button because the wiki was not entirely
        // navigable via the Fire TV remote (though the relevant parts were). Let's hide
        // it on Fire TV.
        if (getPackageManager().hasSystemFeature("amazon.hardware.fire_tv")) {
            helpButton.setVisibility(View.GONE);
        }

        getFragmentManager().beginTransaction()
            .replace(R.id.pcFragmentContainer, new AdapterFragment())
            .commitAllowingStateLoss();

        noPcFoundLayout = findViewById(R.id.no_pc_found_layout);
        if (pcGridAdapter.getCount() == 0) {
            noPcFoundLayout.setVisibility(View.VISIBLE);
        }
        else {
            noPcFoundLayout.setVisibility(View.INVISIBLE);
        }
        pcGridAdapter.notifyDataSetChanged();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // Assume we're in the foreground when created to avoid a race
        // between binding to CMS and onResume()
        inForeground = true;

        // 9D Mobile: auto start the game (a QR link below cancels it). Only on a real launcher
        // start: shortcuts and the settings restart also recreate PcView, but must not chain.
        if (savedInstanceState == null && !sAutoChainDone && isLauncherStart()) {
            autoChainArmed = PreferenceManager.getDefaultSharedPreferences(this).getBoolean(
                    PreferenceConfiguration.NINE_D_AUTO_START_PREF_STRING,
                    PreferenceConfiguration.DEFAULT_NINE_D_AUTO_START);
        }

        // 9D Mobile: opened from a ninedm://pair (or legacy 9dm://pair) link (QrLinkActivity)
        if (savedInstanceState == null) {
            handleQrIntent(getIntent());
        }

        // Create a GLSurfaceView to fetch GLRenderer unless we have
        // a cached result already.
        final GlPreferences glPrefs = GlPreferences.readPreferences(this);
        if (!glPrefs.savedFingerprint.equals(Build.FINGERPRINT) || glPrefs.glRenderer.isEmpty()) {
            GLSurfaceView surfaceView = new GLSurfaceView(this);
            surfaceView.setRenderer(new GLSurfaceView.Renderer() {
                @Override
                public void onSurfaceCreated(GL10 gl10, EGLConfig eglConfig) {
                    // Save the GLRenderer string so we don't need to do this next time
                    glPrefs.glRenderer = gl10.glGetString(GL10.GL_RENDERER);
                    glPrefs.savedFingerprint = Build.FINGERPRINT;
                    glPrefs.writePreferences();

                    LimeLog.info("Fetched GL Renderer: " + glPrefs.glRenderer);

                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            completeOnCreate();
                        }
                    });
                }

                @Override
                public void onSurfaceChanged(GL10 gl10, int i, int i1) {
                }

                @Override
                public void onDrawFrame(GL10 gl10) {
                }
            });
            setContentView(surfaceView);
        }
        else {
            LimeLog.info("Cached GL Renderer: " + glPrefs.glRenderer);
            completeOnCreate();
        }
    }

    private void completeOnCreate() {
        completeOnCreateCalled = true;

        shortcutHelper = new ShortcutHelper(this);

        UiHelper.setLocale(this);

        // Bind to the computer manager service
        bindService(new Intent(PcView.this, ComputerManagerService.class), serviceConnection,
                Service.BIND_AUTO_CREATE);

        pcGridAdapter = new PcGridAdapter(this, PreferenceConfiguration.readPreferences(this));

        initializeViews();
    }

    private void startComputerUpdates() {
        // Only allow polling to start if we're bound to CMS, polling is not already running,
        // and our activity is in the foreground.
        if (managerBinder != null && !runningPolling && inForeground) {
            freezeUpdates = false;
            managerBinder.startPolling(new ComputerManagerListener() {
                @Override
                public void notifyComputerUpdated(final ComputerDetails details) {
                    if (!freezeUpdates) {
                        PcView.this.runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                updateComputer(details);
                            }
                        });

                        // Add a launcher shortcut for this PC (off the main thread to prevent ANRs)
                        if (details.pairState == PairState.PAIRED) {
                            shortcutHelper.createAppViewShortcutForOnlineHost(details);
                        }
                    }
                }
            });
            runningPolling = true;
        }
    }

    private void stopComputerUpdates(boolean wait) {
        if (managerBinder != null) {
            if (!runningPolling) {
                return;
            }

            freezeUpdates = true;

            managerBinder.stopPolling();

            if (wait) {
                managerBinder.waitForPollingStopped();
            }

            runningPolling = false;
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();

        if (qrLinkDialog != null) {
            qrLinkDialog.dismiss();
            qrLinkDialog = null;
        }

        // 9D Mobile: leaving the app (not a rotation) allows the next launch to auto start again
        if (isFinishing()) {
            sAutoChainDone = false;
        }

        if (managerBinder != null) {
            unbindService(serviceConnection);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();

        // Display a decoder crash notification if we've returned after a crash
        UiHelper.showDecoderCrashDialog(this);

        inForeground = true;
        startComputerUpdates();
    }

    @Override
    protected void onPause() {
        super.onPause();

        inForeground = false;
        stopComputerUpdates(false);
    }

    @Override
    protected void onStop() {
        super.onStop();

        // 9D Mobile: the user went somewhere else (settings, add PC, a PC's apps...)
        autoChainArmed = false;

        Dialog.closeDialogs();
    }

    @Override
    public void onCreateContextMenu(ContextMenu menu, View v, ContextMenuInfo menuInfo) {
        stopComputerUpdates(false);

        // Call superclass
        super.onCreateContextMenu(menu, v, menuInfo);
                
        AdapterContextMenuInfo info = (AdapterContextMenuInfo) menuInfo;
        ComputerObject computer = (ComputerObject) pcGridAdapter.getItem(info.position);

        // Add a header with PC status details
        menu.clearHeader();
        String headerTitle = computer.details.name + " - ";
        switch (computer.details.state)
        {
            case ONLINE:
                headerTitle += getResources().getString(R.string.pcview_menu_header_online);
                break;
            case OFFLINE:
                menu.setHeaderIcon(R.drawable.ic_pc_offline);
                headerTitle += getResources().getString(R.string.pcview_menu_header_offline);
                break;
            case UNKNOWN:
                headerTitle += getResources().getString(R.string.pcview_menu_header_unknown);
                break;
        }

        menu.setHeaderTitle(headerTitle);

        // Inflate the context menu
        if (computer.details.state == ComputerDetails.State.OFFLINE ||
            computer.details.state == ComputerDetails.State.UNKNOWN) {
            menu.add(Menu.NONE, WOL_ID, 1, getResources().getString(R.string.pcview_menu_send_wol));
            menu.add(Menu.NONE, GAMESTREAM_EOL_ID, 2, getResources().getString(R.string.pcview_menu_eol));
        }
        else if (computer.details.pairState != PairState.PAIRED) {
            menu.add(Menu.NONE, PAIR_ID, 1, getResources().getString(R.string.pcview_menu_pair_pc));
            if (computer.details.nvidiaServer) {
                menu.add(Menu.NONE, GAMESTREAM_EOL_ID, 2, getResources().getString(R.string.pcview_menu_eol));
            }
        }
        else {
            // 9D Remote: resume/quit only while the PC runs its 9D entry; no "View All Apps"
            if (runningNineDApp(computer.details) != null) {
                menu.add(Menu.NONE, RESUME_ID, 1, getResources().getString(R.string.applist_menu_resume));
                menu.add(Menu.NONE, QUIT_ID, 2, getResources().getString(R.string.applist_menu_quit));
            }

            if (computer.details.nvidiaServer) {
                menu.add(Menu.NONE, GAMESTREAM_EOL_ID, 3, getResources().getString(R.string.pcview_menu_eol));
            }
        }

        menu.add(Menu.NONE, TEST_NETWORK_ID, 5, getResources().getString(R.string.pcview_menu_test_network));
        menu.add(Menu.NONE, DELETE_ID, 6, getResources().getString(R.string.pcview_menu_delete_pc));
        menu.add(Menu.NONE, VIEW_DETAILS_ID, 7,  getResources().getString(R.string.pcview_menu_details));
    }

    @Override
    public void onContextMenuClosed(Menu menu) {
        // For some reason, this gets called again _after_ onPause() is called on this activity.
        // startComputerUpdates() manages this and won't actual start polling until the activity
        // returns to the foreground.
        startComputerUpdates();
    }

    private void doPair(final ComputerDetails computer) {
        doPair(computer, null);
    }

    /** 9D Remote: pairing is only possible with the 9D launcher's QR code. */
    private void showScanQrToPair() {
        if (isFinishing()) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.qr_title)
                .setMessage(R.string.nd_pair_scan_qr)
                .setPositiveButton(R.string.qr_scan_button, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        startQrScan();
                    }
                })
                .setNegativeButton(R.string.applist_menu_cancel, null)
                .show();
    }

    /**
     * 9D Remote: the running app of a paired PC if it is the PC's 9D entry (from the last
     * app list seen in this run, else the cached one), or null.
     */
    private NvApp runningNineDApp(ComputerDetails details) {
        if (details.runningGameId == 0) {
            return null;
        }
        String raw = details.rawAppList;
        if (raw == null && details.uuid != null) {
            try {
                raw = CacheHelper.readInputStreamToString(
                        CacheHelper.openCacheFileForInput(getCacheDir(), "applist", details.uuid));
            } catch (IOException e) {
                return null;
            }
        }
        return NineDApp.findById(NineDApp.parse(raw), details.runningGameId);
    }

    /**
     * @param presetPin 9D Mobile: PIN taken from the launcher's QR code (the launcher types
     *                  the same PIN into Sunshine). 9D Remote: required, a null PIN (no QR
     *                  code) only tells the user to scan the launcher's QR code.
     */
    private void doPair(final ComputerDetails computer, final String presetPin) {
        if (presetPin == null) {
            showScanQrToPair();
            return;
        }
        if (computer.state == ComputerDetails.State.OFFLINE || computer.activeAddress == null) {
            Toast.makeText(PcView.this, getResources().getString(R.string.pair_pc_offline), Toast.LENGTH_SHORT).show();
            return;
        }
        if (managerBinder == null) {
            Toast.makeText(PcView.this, getResources().getString(R.string.error_manager_not_running), Toast.LENGTH_LONG).show();
            return;
        }

        Toast.makeText(PcView.this, getResources().getString(R.string.pairing), Toast.LENGTH_SHORT).show();

        // 9D Mobile: QR pairing watchdog. getservercert has no read timeout, so if the
        // launcher never enters the PIN the phone would wait until Sunshine gives up.
        final AtomicBoolean pairFinished = new AtomicBoolean(false);
        final AtomicBoolean pairTimedOut = new AtomicBoolean(false);
        final Runnable pairWatchdog = new Runnable() {
            @Override
            public void run() {
                if (!pairFinished.get()) {
                    pairTimedOut.set(true);
                    Dialog.closeDialogs();
                    Toast.makeText(PcView.this, R.string.qr_timeout, Toast.LENGTH_LONG).show();
                    // The pairing thread may stay blocked until Sunshine drops the request
                    // (up to 5 minutes): keep the PC list refreshing meanwhile
                    startComputerUpdates();
                }
            }
        };

        new Thread(new Runnable() {
            @Override
            public void run() {
                NvHTTP httpConn;
                String message;
                boolean success = false;
                try {
                    // Stop updates and wait while pairing
                    stopComputerUpdates(true);

                    httpConn = new NvHTTP(ServerHelper.getCurrentAddressFromComputer(computer),
                            computer.httpsPort, managerBinder.getUniqueId(), computer.serverCert,
                            PlatformBinding.getCryptoProvider(PcView.this));
                    if (httpConn.getPairState() == PairState.PAIRED) {
                        // Don't display any toast, but open the app list
                        message = null;
                        success = true;
                    }
                    else {
                        final String pinStr = presetPin != null ? presetPin : PairingManager.generatePinString();

                        // Spin the dialog off in a thread because it blocks
                        if (presetPin != null) {
                            // QR pairing: the launcher enters the PIN, nothing to type
                            Dialog.displayDialog(PcView.this, getResources().getString(R.string.pair_pairing_title),
                                    getResources().getString(R.string.qr_pairing_auto), false);
                            uiHandler.postDelayed(pairWatchdog, QR_PAIR_TIMEOUT_MS);
                        }
                        else {
                            Dialog.displayDialog(PcView.this, getResources().getString(R.string.pair_pairing_title),
                                    getResources().getString(R.string.pair_pairing_msg)+" "+pinStr+"\n\n"+
                                    getResources().getString(R.string.pair_pairing_help), false);
                        }

                        PairingManager pm = httpConn.getPairingManager();

                        // 9D Mobile: "9DMobile" only with the QR's PIN (the launcher answers it by
                        // itself); a manual pairing sends the phone model, and its PIN is typed in
                        // the launcher's "Ghép không dùng QR" row
                        httpConn.setPairingFromQr(presetPin != null);

                        PairState pairState = pm.pair(httpConn.getServerInfo(true), pinStr);
                        if (pairState == PairState.PIN_WRONG) {
                            message = getResources().getString(R.string.pair_incorrect_pin);
                            if (presetPin != null) {
                                // The QR code is old: the launcher made a new PIN since
                                message += "\n" + getResources().getString(R.string.qr_expired);
                            }
                        }
                        else if (pairState == PairState.FAILED) {
                            if (computer.runningGameId != 0) {
                                message = getResources().getString(R.string.pair_pc_ingame);
                            }
                            else {
                                message = getResources().getString(R.string.pair_fail);
                            }
                        }
                        else if (pairState == PairState.ALREADY_IN_PROGRESS) {
                            message = getResources().getString(R.string.pair_already_in_progress);
                        }
                        else if (pairState == PairState.PAIRED) {
                            // Just navigate to the app view without displaying a toast
                            message = null;
                            success = true;

                            // Pin this certificate for later HTTPS use
                            managerBinder.getComputer(computer.uuid).serverCert = pm.getPairedCert();

                            // Invalidate reachability information after pairing to force
                            // a refresh before reading pair state again
                            managerBinder.invalidateStateForComputer(computer.uuid);
                        }
                        else {
                            // Should be no other values
                            message = null;
                        }
                    }
                } catch (UnknownHostException e) {
                    message = getResources().getString(R.string.error_unknown_host);
                } catch (FileNotFoundException e) {
                    message = getResources().getString(R.string.error_404);
                } catch (HostHttpResponseException e) {
                    e.printStackTrace();
                    if (e.getErrorCode() == 409) {
                        // 9D Mobile: Sunshine still holds an earlier pairing session of this
                        // phone ("A pairing session with this uniqueid already exists")
                        message = getResources().getString(R.string.pair_session_busy);
                    }
                    else {
                        message = e.getMessage();
                    }
                } catch (XmlPullParserException | IOException e) {
                    e.printStackTrace();
                    message = e.getMessage();
                }

                pairFinished.set(true);
                uiHandler.removeCallbacks(pairWatchdog);
                if (pairTimedOut.get() && !success) {
                    // The user already saw the timeout message
                    message = null;
                }

                Dialog.closeDialogs();

                final String toastMessage = message;
                final boolean toastSuccess = success;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (toastMessage != null) {
                            Toast.makeText(PcView.this, toastMessage, Toast.LENGTH_LONG).show();
                        }

                        if (toastSuccess) {
                            // Open the app list after a successful pairing attempt
                            doAppList(computer, true);
                        }
                        else {
                            // Start polling again if we're still in the foreground
                            startComputerUpdates();
                        }
                    }
                });
            }
        }).start();
    }

    // ------------------------------------------------------------------
    // 9D Mobile: QR pairing with the 9D launcher

    private static final int REQUEST_QR_SCAN = 0x9D01;

    private void startQrScan() {
        // ScanOptions + startActivityForResult instead of IntentIntegrator, which has
        // androidx.fragment overloads that this (non-AndroidX) app does not ship
        ScanOptions options = new ScanOptions()
                .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                .setOrientationLocked(false)
                .setBeepEnabled(false)
                .setPrompt(getString(R.string.qr_scan_prompt));
        try {
            startActivityForResult(options.createScanIntent(this), REQUEST_QR_SCAN);
        } catch (Exception e) {
            e.printStackTrace();
            Toast.makeText(this, R.string.qr_invalid, Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQUEST_QR_SCAN) {
            ScanIntentResult result = ScanIntentResult.parseActivityResult(resultCode, data);
            // null contents = the user backed out of the scanner
            if (result != null && result.getContents() != null) {
                handleQr(result.getContents(), false);
            }
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleQrIntent(intent);
    }

    private void handleQrIntent(Intent intent) {
        if (intent == null) {
            return;
        }
        String qr = intent.getStringExtra(EXTRA_QR);
        if (qr != null) {
            intent.removeExtra(EXTRA_QR);
            // Any web page or app can fire a ninedm:// / 9dm:// link or this extra: confirm first
            handleQr(qr, true);
        }
    }

    /**
     * UI thread. A QR code from the in-app scanner starts a search and asks before pairing.
     * A link (fromLink) asks first, before the phone contacts any host.
     */
    private void handleQr(String raw, boolean fromLink) {
        // The user is pairing: do not jump into a game on another PC
        autoChainArmed = false;

        final QrPayload payload;
        try {
            payload = QrPayload.parse(raw);
        } catch (QrPayload.ParseException e) {
            // Never log the raw text: it contains the PIN
            LimeLog.warning("QR code rejected: " + e.getMessage());
            Toast.makeText(this, e.reason == QrPayload.Reason.UNSUPPORTED_VERSION ?
                    R.string.qr_unsupported : R.string.qr_invalid, Toast.LENGTH_LONG).show();
            return;
        }

        if (!fromLink) {
            startQr(payload, false);
            return;
        }
        if (isFinishing()) {
            return;
        }
        if (qrLinkDialog != null && qrLinkDialog.isShowing()) {
            qrLinkDialog.dismiss();
        }
        qrLinkDialog = new AlertDialog.Builder(this)
                .setTitle(R.string.qr_title)
                .setMessage(getString(R.string.qr_link_confirm, payload.pcName, payload.hostsForDisplay()))
                .setPositiveButton(R.string.qr_link_ok, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        startQr(payload, true);
                    }
                })
                .setNegativeButton(R.string.applist_menu_cancel, null)
                .show();
    }

    /** UI thread. @param confirmed the user already agreed to pair with this code */
    private void startQr(final QrPayload payload, final boolean confirmed) {
        if (managerBinder == null) {
            // Handled once the ComputerManager service is ready
            pendingQr = payload;
            pendingQrConfirmed = confirmed;
            return;
        }
        if (qrBusy) {
            return;
        }
        qrBusy = true;

        new Thread(new Runnable() {
            @Override
            public void run() {
                qrAddAndPair(payload, confirmed);
            }
        }, "QR-Pair").start();
    }

    /** Background thread: find the PC from the QR hosts, then pair or open its apps. */
    private void qrAddAndPair(final QrPayload payload, final boolean confirmed) {
        final ComputerManagerService.ComputerManagerBinder binder = managerBinder;
        if (binder == null) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    qrBusy = false;
                    Toast.makeText(PcView.this, R.string.error_manager_not_running, Toast.LENGTH_LONG).show();
                }
            });
            return;
        }

        SpinnerDialog spinner = SpinnerDialog.displayDialog(this, getString(R.string.qr_title),
                getString(R.string.qr_searching, payload.pcName), false);

        ComputerDetails found = null;
        String foundHost = null;
        try {
            stopComputerUpdates(true);

            for (String host : payload.hosts) {
                ComputerDetails details = new ComputerDetails();
                details.manualAddress = new ComputerDetails.AddressTuple(host, payload.port);
                try {
                    if (binder.addComputerBlocking(details)) {
                        found = details;
                        foundHost = host;
                        break;
                    }
                } catch (IllegalArgumentException e) {
                    // OkHttp can throw this for a host it cannot canonicalize
                    e.printStackTrace();
                }
            }

            // Away-from-home play: also keep the PC's Tailscale address from the code (not
            // contacted now, it is often unreachable at home). A code without one keeps the
            // address saved by an earlier scan.
            if (found != null) {
                String vpnHost = payload.tailscaleHostBesides(foundHost);
                if (vpnHost != null) {
                    ComputerDetails.AddressTuple vpnAddress =
                            new ComputerDetails.AddressTuple(vpnHost, payload.port);
                    found.vpnAddress = vpnAddress;
                    binder.setVpnAddress(found.uuid, vpnAddress);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            spinner.dismiss();
        }

        if (found == null) {
            boolean wrongSubnet = AddComputerManually.isWrongSubnetSiteLocalAddress(payload.hosts.get(0));
            final String msg = getString(R.string.qr_not_found) +
                    (wrongSubnet ? "\n\n" + getString(R.string.qr_wrong_subnet) : "");
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    qrBusy = false;
                    startComputerUpdates();
                    Dialog.displayDialog(PcView.this, getString(R.string.conn_error_title), msg, false);
                }
            });
            return;
        }

        final ComputerDetails computer = found;
        final String host = foundHost;
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                qrBusy = false;
                if (isFinishing()) {
                    return;
                }

                if (computer.pairState == PairState.PAIRED) {
                    // Already paired (e.g. scanned twice): go straight to the game list
                    doAppList(computer, false);
                    return;
                }
                if (confirmed) {
                    // The link's confirm dialog already named this PC and its addresses
                    doPair(computer, payload.pin);
                    return;
                }

                new AlertDialog.Builder(PcView.this)
                        .setTitle(R.string.qr_title)
                        .setMessage(getString(R.string.qr_confirm, payload.pcName, host))
                        .setPositiveButton(R.string.qr_pair_ok, new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                doPair(computer, payload.pin);
                            }
                        })
                        .setNegativeButton(R.string.applist_menu_cancel, new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                startComputerUpdates();
                            }
                        })
                        .setOnCancelListener(new DialogInterface.OnCancelListener() {
                            @Override
                            public void onCancel(DialogInterface dialog) {
                                startComputerUpdates();
                            }
                        })
                        .show();
            }
        });
    }

    private void doWakeOnLan(final ComputerDetails computer) {
        if (computer.state == ComputerDetails.State.ONLINE) {
            Toast.makeText(PcView.this, getResources().getString(R.string.wol_pc_online), Toast.LENGTH_SHORT).show();
            return;
        }

        if (computer.macAddress == null) {
            Toast.makeText(PcView.this, getResources().getString(R.string.wol_no_mac), Toast.LENGTH_SHORT).show();
            return;
        }

        new Thread(new Runnable() {
            @Override
            public void run() {
                String message;
                try {
                    WakeOnLanSender.sendWolPacket(computer);
                    message = getResources().getString(R.string.wol_waking_msg);
                } catch (IOException e) {
                    message = getResources().getString(R.string.wol_fail);
                }

                final String toastMessage = message;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        Toast.makeText(PcView.this, toastMessage, Toast.LENGTH_LONG).show();
                    }
                });
            }
        }).start();
    }

    private void doUnpair(final ComputerDetails computer) {
        if (computer.state == ComputerDetails.State.OFFLINE || computer.activeAddress == null) {
            Toast.makeText(PcView.this, getResources().getString(R.string.error_pc_offline), Toast.LENGTH_SHORT).show();
            return;
        }
        if (managerBinder == null) {
            Toast.makeText(PcView.this, getResources().getString(R.string.error_manager_not_running), Toast.LENGTH_LONG).show();
            return;
        }

        Toast.makeText(PcView.this, getResources().getString(R.string.unpairing), Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                NvHTTP httpConn;
                String message;
                try {
                    httpConn = new NvHTTP(ServerHelper.getCurrentAddressFromComputer(computer),
                            computer.httpsPort, managerBinder.getUniqueId(), computer.serverCert,
                            PlatformBinding.getCryptoProvider(PcView.this));
                    if (httpConn.getPairState() == PairingManager.PairState.PAIRED) {
                        httpConn.unpair();
                        if (httpConn.getPairState() == PairingManager.PairState.NOT_PAIRED) {
                            message = getResources().getString(R.string.unpair_success);
                        }
                        else {
                            message = getResources().getString(R.string.unpair_fail);
                        }
                    }
                    else {
                        message = getResources().getString(R.string.unpair_error);
                    }
                } catch (UnknownHostException e) {
                    message = getResources().getString(R.string.error_unknown_host);
                } catch (FileNotFoundException e) {
                    message = getResources().getString(R.string.error_404);
                } catch (XmlPullParserException | IOException e) {
                    message = e.getMessage();
                    e.printStackTrace();
                }

                final String toastMessage = message;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        Toast.makeText(PcView.this, toastMessage, Toast.LENGTH_LONG).show();
                    }
                });
            }
        }).start();
    }

    private void doAppList(ComputerDetails computer, boolean newlyPaired) {
        doAppList(computer, newlyPaired, null);
    }

    /**
     * @param autoStartApp app AppView starts by itself once the PC lists it, or null.
     *                     9D Remote: there is no "show hidden apps" variant any more.
     */
    private void doAppList(ComputerDetails computer, boolean newlyPaired, String autoStartApp) {
        if (computer.state == ComputerDetails.State.OFFLINE) {
            Toast.makeText(PcView.this, getResources().getString(R.string.error_pc_offline), Toast.LENGTH_SHORT).show();
            return;
        }
        if (managerBinder == null) {
            Toast.makeText(PcView.this, getResources().getString(R.string.error_manager_not_running), Toast.LENGTH_LONG).show();
            return;
        }

        Intent i = new Intent(this, AppView.class);
        i.putExtra(AppView.NAME_EXTRA, computer.name);
        i.putExtra(AppView.UUID_EXTRA, computer.uuid);
        i.putExtra(AppView.NEW_PAIR_EXTRA, newlyPaired);
        if (autoStartApp != null) {
            i.putExtra(AppView.EXTRA_AUTO_START, autoStartApp);
        }
        startActivity(i);
    }

    /** 9D Mobile: started from the app icon (phone or TV launcher), as the root of its task. */
    private boolean isLauncherStart() {
        Intent intent = getIntent();
        return intent != null && isTaskRoot() &&
                Intent.ACTION_MAIN.equals(intent.getAction()) &&
                (intent.hasCategory(Intent.CATEGORY_LAUNCHER) ||
                        intent.hasCategory(Intent.CATEGORY_LEANBACK_LAUNCHER));
    }

    /**
     * 9D Mobile (UI thread): on a cold start, open the 9D game on the last used PC, or on
     * the only paired PC that is online, as soon as it is known to be reachable.
     */
    private void maybeAutoChain() {
        if (!autoChainArmed || sAutoChainDone || !inForeground || qrBusy || pendingQr != null ||
                managerBinder == null) {
            return;
        }

        String lastPc = PreferenceManager.getDefaultSharedPreferences(this)
                .getString(PreferenceConfiguration.NINE_D_LAST_PC_PREF_STRING, null);
        ComputerDetails lastMatch = null, onlyReady = null;
        int ready = 0;
        boolean stillPolling = false;
        for (int i = 0; i < pcGridAdapter.getCount(); i++) {
            ComputerDetails d = ((ComputerObject) pcGridAdapter.getItem(i)).details;
            if (d.state == ComputerDetails.State.ONLINE && d.pairState == PairState.PAIRED) {
                ready++;
                onlyReady = d;
                if (d.uuid != null && d.uuid.equals(lastPc)) {
                    lastMatch = d;
                }
            }
            else if (d.state == ComputerDetails.State.UNKNOWN) {
                stillPolling = true;
            }
        }

        ComputerDetails target;
        if (lastMatch != null) {
            target = lastMatch;
        }
        else if (ready == 1 && !stillPolling) {
            target = onlyReady;
        }
        else {
            // Several PCs, or still waiting for one: the user picks
            return;
        }

        sAutoChainDone = true;
        autoChainArmed = false;
        LimeLog.info("9D auto start on PC " + target.name);
        doAppList(target, false, AppView.NINE_D_APP_NAME);
    }

    @Override
    public boolean onContextItemSelected(MenuItem item) {
        AdapterContextMenuInfo info = (AdapterContextMenuInfo) item.getMenuInfo();
        final ComputerObject computer = (ComputerObject) pcGridAdapter.getItem(info.position);
        switch (item.getItemId()) {
            case PAIR_ID:
                doPair(computer.details);
                return true;

            case UNPAIR_ID:
                doUnpair(computer.details);
                return true;

            case WOL_ID:
                doWakeOnLan(computer.details);
                return true;

            case DELETE_ID:
                if (ActivityManager.isUserAMonkey()) {
                    LimeLog.info("Ignoring delete PC request from monkey");
                    return true;
                }
                UiHelper.displayDeletePcConfirmationDialog(this, computer.details, new Runnable() {
                    @Override
                    public void run() {
                        if (managerBinder == null) {
                            Toast.makeText(PcView.this, getResources().getString(R.string.error_manager_not_running), Toast.LENGTH_LONG).show();
                            return;
                        }
                        removeComputer(computer.details);
                    }
                }, null);
                return true;

            case RESUME_ID: {
                if (managerBinder == null) {
                    Toast.makeText(PcView.this, getResources().getString(R.string.error_manager_not_running), Toast.LENGTH_LONG).show();
                    return true;
                }

                // 9D Remote: only the 9D entry is resumed (checked again by NvConnection)
                NvApp running = runningNineDApp(computer.details);
                if (running == null) {
                    Toast.makeText(PcView.this, R.string.nd_only_9d_app, Toast.LENGTH_LONG).show();
                    return true;
                }
                // Running already: no frame picker, the session keeps its frame
                ServerHelper.doResume(this, running, computer.details, managerBinder);
                return true;
            }

            case QUIT_ID:
                if (managerBinder == null) {
                    Toast.makeText(PcView.this, getResources().getString(R.string.error_manager_not_running), Toast.LENGTH_LONG).show();
                    return true;
                }
                if (runningNineDApp(computer.details) == null) {
                    return true;
                }

                // Display a confirmation dialog first
                UiHelper.displayQuitConfirmationDialog(this, new Runnable() {
                    @Override
                    public void run() {
                        ServerHelper.doQuit(PcView.this, computer.details,
                                new NvApp("app", 0, false), managerBinder, null);
                    }
                }, null);
                return true;

            case VIEW_DETAILS_ID:
                Dialog.displayDialog(PcView.this, getResources().getString(R.string.title_details), computer.details.toString(), false);
                return true;

            case TEST_NETWORK_ID:
                ServerHelper.doNetworkTest(PcView.this);
                return true;

            case GAMESTREAM_EOL_ID:
                HelpLauncher.launchGameStreamEolFaq(PcView.this);
                return true;

            default:
                return super.onContextItemSelected(item);
        }
    }
    
    private void removeComputer(ComputerDetails details) {
        managerBinder.removeComputer(details);

        new DiskAssetLoader(this).deleteAssetsForComputer(details.uuid);

        // Delete hidden games preference value
        getSharedPreferences(AppView.HIDDEN_APPS_PREF_FILENAME, MODE_PRIVATE)
                .edit()
                .remove(details.uuid)
                .apply();

        for (int i = 0; i < pcGridAdapter.getCount(); i++) {
            ComputerObject computer = (ComputerObject) pcGridAdapter.getItem(i);

            if (details.equals(computer.details)) {
                // Disable or delete shortcuts referencing this PC
                shortcutHelper.disableComputerShortcut(details,
                        getResources().getString(R.string.scut_deleted_pc));

                pcGridAdapter.removeComputer(computer);
                pcGridAdapter.notifyDataSetChanged();

                if (pcGridAdapter.getCount() == 0) {
                    // Show the "Discovery in progress" view
                    noPcFoundLayout.setVisibility(View.VISIBLE);
                }

                break;
            }
        }
    }
    
    private void updateComputer(ComputerDetails details) {
        ComputerObject existingEntry = null;

        for (int i = 0; i < pcGridAdapter.getCount(); i++) {
            ComputerObject computer = (ComputerObject) pcGridAdapter.getItem(i);

            // Check if this is the same computer
            if (details.uuid.equals(computer.details.uuid)) {
                existingEntry = computer;
                break;
            }
        }

        if (existingEntry != null) {
            // Replace the information in the existing entry
            existingEntry.details = details;
        }
        else {
            // Add a new entry
            pcGridAdapter.addComputer(new ComputerObject(details));

            // Remove the "Discovery in progress" view
            noPcFoundLayout.setVisibility(View.INVISIBLE);
        }

        // Notify the view that the data has changed
        pcGridAdapter.notifyDataSetChanged();

        maybeAutoChain();
    }

    @Override
    public int getAdapterFragmentLayoutId() {
        return R.layout.pc_grid_view;
    }

    @Override
    public void receiveAbsListView(AbsListView listView) {
        listView.setAdapter(pcGridAdapter);
        listView.setOnItemClickListener(new OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> arg0, View arg1, int pos,
                                    long id) {
                ComputerObject computer = (ComputerObject) pcGridAdapter.getItem(pos);
                if (computer.details.state == ComputerDetails.State.UNKNOWN ||
                    computer.details.state == ComputerDetails.State.OFFLINE) {
                    // Open the context menu if a PC is offline or refreshing
                    openContextMenu(arg1);
                } else if (computer.details.pairState != PairState.PAIRED) {
                    // Pair an unpaired machine by default
                    doPair(computer.details);
                } else {
                    doAppList(computer.details, false);
                }
            }
        });
        UiHelper.applyStatusBarPadding(listView);
        registerForContextMenu(listView);
    }

    public static class ComputerObject {
        public ComputerDetails details;

        public ComputerObject(ComputerDetails details) {
            if (details == null) {
                throw new IllegalArgumentException("details must not be null");
            }
            this.details = details;
        }

        @Override
        public String toString() {
            return details.name;
        }
    }
}
