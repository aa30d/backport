package com.example.backport;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ContentValues;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** A small, dependency-free two-page Backport screen. */
public final class MainActivity extends Activity {
    private static final int PICK_APK = 42;
    private static final int PAGE_SELECTION = 1;
    private static final int PAGE_PATCH = 2;
    private static final int PATCH_LOADING = 0;
    private static final int PATCH_ERROR = 1;
    private static final int PATCH_SUCCESS = 2;
    private static final int SAVE_PERMISSION_REQUEST = 74;
    private static final String APK_MIME = "application/vnd.android.package-archive";

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private int page = PAGE_SELECTION;
    private int patchState = PATCH_LOADING;
    private boolean copying;
    private boolean loadingInstalledApps;
    private boolean patching;
    private int selectedMinSdk;
    private File selectedApk;
    private File patchedApk;
    private Drawable selectedIcon;
    private String selectedName;
    private String selectionError;
    private String patchError;
    private boolean saveAfterPermission;

    private Button chooseButton;
    private Button chooseInstalledButton;
    private Button patchButton;
    private Spinner sdkSpinner;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        selectedMinSdk = Math.max(1, Build.VERSION.SDK_INT);
        showSelectionPage();
        handleIncomingIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingIntent(intent);
    }

    @Override
    public void onBackPressed() {
        if (page == PAGE_PATCH) {
            if (!patching) {
                showSelectionPage();
            }
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }

    private void showSelectionPage() {
        page = PAGE_SELECTION;
        LinearLayout content = pageContent();

        TextView title = heading(getString(R.string.app_name), 30, COLOR_DARK_TEXT);
        title.setGravity(Gravity.CENTER_VERTICAL);
        content.addView(title, margins(0, dp(4), 0, dp(28)));

        content.addView(labelRow(getString(R.string.apk_file_label),
                getString(R.string.step_file)), margins(0, 0, 0, dp(10)));

        chooseButton = button(getString(R.string.choose_apk), COLOR_EMERALD_LIGHT,
                COLOR_DARK_GREEN, 18, 999);
        chooseButton.setEnabled(!copying && !loadingInstalledApps);
        chooseButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                chooseApk();
            }
        });
        content.addView(chooseButton, margins(0, 0, 0, dp(10)));

        chooseInstalledButton = button(getString(R.string.choose_installed_apk),
                COLOR_EMERALD_PALE, COLOR_DARK_GREEN, 16, 999);
        chooseInstalledButton.setEnabled(!copying && !loadingInstalledApps);
        chooseInstalledButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                chooseInstalledApp();
            }
        });
        content.addView(chooseInstalledButton, margins(0, 0, 0, dp(10)));

        if (selectedName != null) {
            content.addView(apkRow(selectedName), margins(0, 0, 0, dp(24)));
        } else {
            content.addView(new View(this), margins(0, 0, 0, dp(14)));
        }

        if (copying) {
            content.addView(messageText(getString(R.string.opening_file), COLOR_MUTED),
                    margins(0, 0, 0, dp(16)));
        } else if (loadingInstalledApps) {
            content.addView(messageText(getString(R.string.loading_apps), COLOR_MUTED),
                    margins(0, 0, 0, dp(16)));
        } else if (selectionError != null) {
            content.addView(errorMessage(selectionError), margins(0, 0, 0, dp(16)));
        }

        TextView minimum = heading(getString(R.string.minimum_sdk_hint,
                androidVersionName(Math.max(1, Build.VERSION.SDK_INT))), 14, COLOR_MUTED);
        content.addView(minimum, margins(0, 0, 0, dp(8)));

        sdkSpinner = new Spinner(this);
        populateSdkSpinner();
        sdkSpinner.setBackground(roundBackground(COLOR_EMERALD_PALE, dp(26), COLOR_BORDER));
        sdkSpinner.setMinimumHeight(dp(64));
        sdkSpinner.setPadding(dp(20), dp(10), dp(20), dp(10));
        sdkSpinner.setGravity(Gravity.CENTER_VERTICAL);
        content.addView(sdkSpinner, margins(0, 0, 0, dp(18)));

        View spacer = new View(this);
        content.addView(spacer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        patchButton = button(getString(R.string.patch_apk), COLOR_EMERALD,
                Color.WHITE, 18, 999);
        patchButton.setEnabled(selectedApk != null && !copying);
        patchButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                patchSelectedApk();
            }
        });
        content.addView(patchButton, margins(0, dp(18), 0, dp(4)));
    }

    private void showPatchPage() {
        page = PAGE_PATCH;
        LinearLayout content = pageContent();

        LinearLayout header = horizontal();
        Button back = button(getString(R.string.back), COLOR_SLATE_LIGHT,
                COLOR_DARK_TEXT, 14, 999);
        back.setEnabled(!patching);
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                showSelectionPage();
            }
        });
        TextView pageTitle = heading(getString(R.string.patch_apk), 19, COLOR_DARK_TEXT);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        LinearLayout.LayoutParams backParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (isRtl()) {
            header.addView(pageTitle, titleParams);
            header.addView(back, backParams);
        } else {
            header.addView(back, backParams);
            header.addView(pageTitle, titleParams);
        }
        content.addView(header, margins(0, 0, 0, dp(24)));

        if (selectedName != null) {
            content.addView(apkRow(selectedName), margins(0, 0, 0, dp(12)));
        }

        View topSpace = new View(this);
        content.addView(topSpace, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout center = vertical();
        center.setGravity(Gravity.CENTER_HORIZONTAL);
        if (patchState == PATCH_LOADING) {
            ProgressBar loader = new ProgressBar(this, null, android.R.attr.progressBarStyleLarge);
            loader.setIndeterminate(true);
            center.addView(loader, new LinearLayout.LayoutParams(dp(64), dp(64)));
            TextView patchingText = heading(getString(R.string.patching), 20, COLOR_DARK_TEXT);
            patchingText.setGravity(Gravity.CENTER);
            center.addView(patchingText, margins(0, dp(20), 0, 0));
        } else if (patchState == PATCH_ERROR) {
            center.addView(statusIcon("!", COLOR_ROSE_LIGHT, COLOR_ROSE),
                    new LinearLayout.LayoutParams(dp(92), dp(92)));
            center.addView(heading(getString(R.string.patch_failed), 22, COLOR_ROSE),
                    margins(0, dp(18), 0, dp(12)));
            TextView details = errorMessage(patchError == null
                    ? getString(R.string.unsupported_manifest) : patchError);
            details.setMaxLines(6);
            details.setEllipsize(TextUtils.TruncateAt.END);
            center.addView(details, margins(0, 0, 0, dp(18)));

            LinearLayout errorActions = horizontal();
            Button retry = button(getString(R.string.retry), COLOR_EMERALD,
                    Color.WHITE, 16, 999);
            retry.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    retryPatch();
                }
            });
            Button change = button(getString(R.string.change_settings), COLOR_AMBER_LIGHT,
                    COLOR_AMBER_DARK, 16, 999);
            change.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    showSelectionPage();
                }
            });
            errorActions.addView(retry, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            errorActions.addView(change, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            center.addView(errorActions, matchWrap(0));
        } else {
            center.addView(statusIcon("✓", COLOR_EMERALD_PALE, COLOR_DARK_GREEN),
                    new LinearLayout.LayoutParams(dp(92), dp(92)));
            TextView successText = heading(getString(R.string.patch_success), 22, COLOR_DARK_TEXT);
            successText.setGravity(Gravity.CENTER);
            center.addView(successText, margins(0, dp(18), 0, dp(6)));
            String targetLabel = getString(R.string.api_version, selectedMinSdk,
                    androidVersionName(selectedMinSdk));
            TextView changedText = messageText(getString(R.string.minimum_changed, targetLabel),
                    COLOR_MUTED);
            changedText.setGravity(Gravity.CENTER);
            center.addView(changedText, margins(0, 0, 0, dp(18)));

            Button install = button(getString(R.string.install_apk), COLOR_EMERALD,
                    Color.WHITE, 16, 999);
            install.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    installPatchedApk();
                }
            });
            center.addView(install, margins(0, 0, 0, dp(10)));
            Button share = button(getString(R.string.share_apk), COLOR_EMERALD_LIGHT,
                    COLOR_DARK_GREEN, 16, 999);
            share.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    sharePatchedApk();
                }
            });
            center.addView(share, margins(0, 0, 0, dp(10)));
            Button save = button(getString(R.string.save_to_downloads), COLOR_EMERALD_PALE,
                    COLOR_DARK_GREEN, 16, 999);
            save.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    savePatchedApk();
                }
            });
            center.addView(save, margins(0, 0, 0, dp(10)));
        }
        content.addView(center, matchWrap(0));

        View bottomSpace = new View(this);
        content.addView(bottomSpace, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
    }

    private LinearLayout pageContent() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout content = vertical();
        content.setPadding(dp(24), dp(38), dp(24), dp(26));
        content.setMinimumHeight(getResources().getDisplayMetrics().heightPixels);
        content.setBackgroundColor(COLOR_BACKGROUND);
        if (Build.VERSION.SDK_INT >= 17) {
            content.setLayoutDirection(getResources().getConfiguration().getLayoutDirection());
        }
        scroll.addView(content, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(scroll);
        return content;
    }

    private void populateSdkSpinner() {
        int deviceSdk = Math.max(1, Build.VERSION.SDK_INT);
        List<Integer> versions = new ArrayList<Integer>();
        List<String> labels = new ArrayList<String>();
        for (int api = 1; api <= deviceSdk; api++) {
            versions.add(api);
            labels.add(getString(R.string.api_version, api, androidVersionName(api)));
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(this,
                android.R.layout.simple_spinner_item, labels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        sdkSpinner.setAdapter(adapter);
        int chosen = Math.max(1, Math.min(deviceSdk, selectedMinSdk));
        sdkSpinner.setSelection(chosen - 1);
        sdkSpinner.setTag(versions);
    }

    @SuppressWarnings("unchecked")
    private int selectedSdk() {
        List<Integer> versions = (List<Integer>) sdkSpinner.getTag();
        return versions.get(sdkSpinner.getSelectedItemPosition());
    }

    private void chooseApk() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType(APK_MIME);
        try {
            startActivityForResult(intent, PICK_APK);
        } catch (ActivityNotFoundException unavailable) {
            Intent fallback = new Intent(Intent.ACTION_GET_CONTENT);
            fallback.addCategory(Intent.CATEGORY_OPENABLE);
            fallback.setType("*/*");
            try {
                startActivityForResult(fallback, PICK_APK);
            } catch (ActivityNotFoundException stillUnavailable) {
                selectionError = getString(R.string.file_picker_unavailable);
                showSelectionPage();
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != PICK_APK || resultCode != RESULT_OK || data == null) {
            return;
        }
        Uri uri = data.getData();
        if (uri == null && data.getClipData() != null && data.getClipData().getItemCount() > 0) {
            uri = data.getClipData().getItemAt(0).getUri();
        }
        if (uri != null) {
            acceptInputUri(uri);
        }
    }

    private void handleIncomingIntent(Intent intent) {
        if (intent == null) {
            return;
        }
        Uri uri = intent.getData();
        if (uri == null && Intent.ACTION_SEND.equals(intent.getAction())) {
            Object extra = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (extra instanceof Uri) {
                uri = (Uri) extra;
            }
        }
        if (uri != null && (Intent.ACTION_VIEW.equals(intent.getAction())
                || Intent.ACTION_SEND.equals(intent.getAction()))) {
            acceptInputUri(uri);
        }
    }

    private void chooseInstalledApp() {
        if (loadingInstalledApps) {
            return;
        }
        loadingInstalledApps = true;
        selectionError = null;
        showSelectionPage();
        worker.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final List<InstalledApp> apps = installedApps();
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            loadingInstalledApps = false;
                            if (apps.isEmpty()) {
                                selectionError = getString(R.string.no_installed_apps);
                                showSelectionPage();
                            } else {
                                showInstalledAppDialog(apps);
                            }
                        }
                    });
                } catch (final Exception error) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            loadingInstalledApps = false;
                            selectionError = rootCauseMessage(error);
                            showSelectionPage();
                        }
                    });
                }
            }
        });
    }

    private List<InstalledApp> installedApps() {
        PackageManager packageManager = getPackageManager();
        List<InstalledApp> apps = new ArrayList<InstalledApp>();
        for (ApplicationInfo applicationInfo : packageManager.getInstalledApplications(0)) {
            if ((applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                    && (applicationInfo.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0) {
                continue;
            }
            if (applicationInfo.sourceDir == null || !applicationInfo.sourceDir.toLowerCase()
                    .endsWith(".apk")) {
                continue;
            }
            CharSequence appLabel = applicationInfo.loadLabel(packageManager);
            String label = appLabel == null ? "" : appLabel.toString();
            if (TextUtils.isEmpty(label)) {
                label = applicationInfo.packageName;
            }
            apps.add(new InstalledApp(label, applicationInfo.packageName,
                    applicationInfo.sourceDir, applicationInfo.loadIcon(packageManager)));
        }
        Collections.sort(apps, new Comparator<InstalledApp>() {
            @Override
            public int compare(InstalledApp left, InstalledApp right) {
                return left.label.compareToIgnoreCase(right.label);
            }
        });
        return apps;
    }

    private void showInstalledAppDialog(final List<InstalledApp> apps) {
        final ListView list = new ListView(this);
        list.setAdapter(new InstalledAppAdapter(apps));
        int horizontal = dp(8);
        list.setPadding(horizontal, dp(8), horizontal, dp(8));
        list.setClipToPadding(false);
        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.choose_installed_title)
                .setView(list)
                .setNegativeButton(R.string.cancel, null)
                .create();
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                InstalledApp app = apps.get(position);
                dialog.dismiss();
                acceptInstalledApp(app);
            }
        });
        dialog.show();
    }

    private void acceptInstalledApp(final InstalledApp app) {
        selectedApk = null;
        patchedApk = null;
        selectedIcon = app.icon;
        selectedName = app.label;
        selectionError = null;
        copying = true;
        showSelectionPage();
        worker.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final File copied = copyFileToCache(new File(app.sourcePath));
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            selectedApk = copied;
                            copying = false;
                            selectionError = null;
                            showSelectionPage();
                        }
                    });
                } catch (final Exception error) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            copying = false;
                            selectionError = rootCauseMessage(error);
                            showSelectionPage();
                        }
                    });
                }
            }
        });
    }

    private void acceptInputUri(final Uri uri) {
        selectedApk = null;
        patchedApk = null;
        selectedIcon = null;
        selectedName = fileName(uri);
        selectionError = null;
        copying = true;
        showSelectionPage();
        worker.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final File copied = copyInputToCache(uri);
                    final Drawable icon = loadSelectedAppIcon(copied);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            selectedApk = copied;
                            selectedIcon = icon;
                            copying = false;
                            selectionError = null;
                            showSelectionPage();
                        }
                    });
                } catch (final Exception error) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            copying = false;
                            selectionError = rootCauseMessage(error);
                            showSelectionPage();
                        }
                    });
                }
            }
        });
    }

    private File copyInputToCache(Uri uri) throws IOException {
        File inputDirectory = new File(getCacheDir(), "input");
        if (!inputDirectory.exists() && !inputDirectory.mkdirs()) {
            throw new IOException("Could not create the input folder");
        }
        File destination = File.createTempFile("input-", ".apk", inputDirectory);
        try (InputStream input = getContentResolver().openInputStream(uri);
             FileOutputStream output = new FileOutputStream(destination)) {
            if (input == null) {
                throw new IOException("Could not read the selected file");
            }
            byte[] buffer = new byte[16 * 1024];
            int read;
            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
            }
        } catch (Exception error) {
            if (destination.exists()) {
                destination.delete();
            }
            if (error instanceof IOException) {
                throw (IOException) error;
            }
            throw new IOException(error.getMessage(), error);
        }
        return destination;
    }

    private File copyFileToCache(File source) throws IOException {
        File inputDirectory = new File(getCacheDir(), "input");
        if (!inputDirectory.exists() && !inputDirectory.mkdirs()) {
            throw new IOException("Could not create the input folder");
        }
        File destination = File.createTempFile("installed-", ".apk", inputDirectory);
        try (InputStream input = new FileInputStream(source);
             FileOutputStream output = new FileOutputStream(destination)) {
            byte[] buffer = new byte[16 * 1024];
            int read;
            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
            }
        } catch (Exception error) {
            if (destination.exists()) {
                destination.delete();
            }
            if (error instanceof IOException) {
                throw (IOException) error;
            }
            throw new IOException(error.getMessage(), error);
        }
        return destination;
    }

    /** Loads the selected package's own launcher icon without installing it. */
    private Drawable loadSelectedAppIcon(File apk) {
        try {
            PackageInfo packageInfo = getPackageManager().getPackageArchiveInfo(apk.getPath(), 0);
            if (packageInfo == null || packageInfo.applicationInfo == null) {
                return null;
            }
            ApplicationInfo applicationInfo = packageInfo.applicationInfo;
            applicationInfo.sourceDir = apk.getPath();
            applicationInfo.publicSourceDir = apk.getPath();
            return getPackageManager().getApplicationIcon(applicationInfo);
        } catch (Exception ignored) {
            // A malformed or icon-less APK gets the friendly generic APK icon.
            return null;
        }
    }

    private void patchSelectedApk() {
        if (selectedApk == null || sdkSpinner == null) {
            selectionError = getString(R.string.choose_file_first);
            showSelectionPage();
            return;
        }
        selectedMinSdk = selectedSdk();
        runPatch();
    }

    private void retryPatch() {
        if (selectedApk != null) {
            runPatch();
        } else {
            showSelectionPage();
        }
    }

    private void runPatch() {
        patching = true;
        patchState = PATCH_LOADING;
        patchError = null;
        showPatchPage();
        worker.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final File result = ApkArchivePatcher.patchAndSign(
                            MainActivity.this, selectedApk, selectedMinSdk);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            patchedApk = result;
                            patching = false;
                            patchState = PATCH_SUCCESS;
                            showPatchPage();
                        }
                    });
                } catch (final Exception error) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            patching = false;
                            patchState = PATCH_ERROR;
                            patchError = rootCauseMessage(error);
                            showPatchPage();
                        }
                    });
                }
            }
        });
    }

    private void installPatchedApk() {
        if (patchedApk == null) {
            return;
        }
        Uri uri = PatchedApkProvider.uriForFile(this, patchedApk);
        Intent install = new Intent(Intent.ACTION_VIEW);
        install.setDataAndType(uri, APK_MIME);
        install.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if (Build.VERSION.SDK_INT >= 16) {
            install.setClipData(ClipData.newRawUri("patched APK", uri));
        }
        try {
            startActivity(install);
        } catch (ActivityNotFoundException error) {
            Toast.makeText(this, R.string.install_unavailable, Toast.LENGTH_LONG).show();
        }
    }

    private void sharePatchedApk() {
        if (patchedApk == null) {
            return;
        }
        Uri uri = PatchedApkProvider.uriForFile(this, patchedApk);
        Intent share = new Intent(Intent.ACTION_SEND);
        share.setType(APK_MIME);
        share.putExtra(Intent.EXTRA_STREAM, uri);
        share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if (Build.VERSION.SDK_INT >= 16) {
            share.setClipData(ClipData.newRawUri("patched APK", uri));
        }
        try {
            startActivity(Intent.createChooser(share, getString(R.string.share_title)));
        } catch (ActivityNotFoundException error) {
            Toast.makeText(this, R.string.share_unavailable, Toast.LENGTH_LONG).show();
        }
    }

    private void savePatchedApk() {
        if (patchedApk == null) {
            return;
        }
        if (Build.VERSION.SDK_INT >= 23 && Build.VERSION.SDK_INT < 29
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            saveAfterPermission = true;
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE},
                    SAVE_PERMISSION_REQUEST);
            return;
        }
        copyPatchedApkToDownloads();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != SAVE_PERMISSION_REQUEST) {
            return;
        }
        boolean granted = grantResults.length > 0
                && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED;
        boolean retry = saveAfterPermission;
        saveAfterPermission = false;
        if (granted && retry) {
            copyPatchedApkToDownloads();
        } else if (!granted) {
            Toast.makeText(this, R.string.storage_permission_required, Toast.LENGTH_LONG).show();
        }
    }

    private void copyPatchedApkToDownloads() {
        final File source = patchedApk;
        if (source == null) {
            return;
        }
        worker.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    if (Build.VERSION.SDK_INT >= 29) {
                        saveWithMediaStore(source);
                    } else {
                        File downloads = Environment.getExternalStoragePublicDirectory(
                                Environment.DIRECTORY_DOWNLOADS);
                        if (!downloads.exists() && !downloads.mkdirs()) {
                            throw new IOException("Could not create the Downloads folder");
                        }
                        File destination = uniqueDownloadFile(downloads, source.getName());
                        copyFile(source, destination);
                    }
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            Toast.makeText(MainActivity.this, R.string.saved_to_downloads,
                                    Toast.LENGTH_LONG).show();
                        }
                    });
                } catch (final Exception error) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            Toast.makeText(MainActivity.this,
                                    getString(R.string.save_failed, rootCauseMessage(error)),
                                    Toast.LENGTH_LONG).show();
                        }
                    });
                }
            }
        });
    }

    private void saveWithMediaStore(File source) throws IOException {
        ContentValues values = new ContentValues();
        values.put(MediaStore.Downloads.DISPLAY_NAME, source.getName());
        values.put(MediaStore.Downloads.MIME_TYPE, APK_MIME);
        values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
        values.put(MediaStore.Downloads.IS_PENDING, 1);
        Uri destination = getContentResolver().insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
        if (destination == null) {
            throw new IOException("Could not create a Downloads file");
        }
        try {
            java.io.OutputStream output = getContentResolver().openOutputStream(destination);
            if (output == null) {
                throw new IOException("Could not open the Downloads file");
            }
            try (InputStream input = new FileInputStream(source);
                 java.io.OutputStream stream = output) {
                copyStream(input, stream);
            }
            ContentValues ready = new ContentValues();
            ready.put(MediaStore.Downloads.IS_PENDING, 0);
            getContentResolver().update(destination, ready, null, null);
        } catch (Exception error) {
            getContentResolver().delete(destination, null, null);
            if (error instanceof IOException) {
                throw (IOException) error;
            }
            throw new IOException(error.getMessage(), error);
        }
    }

    private File uniqueDownloadFile(File directory, String name) {
        File destination = new File(directory, name);
        if (!destination.exists()) {
            return destination;
        }
        String base = name.toLowerCase(Locale.US).endsWith(".apk")
                ? name.substring(0, name.length() - 4) : name;
        int index = 1;
        do {
            destination = new File(directory, base + "-" + index + ".apk");
            index++;
        } while (destination.exists());
        return destination;
    }

    private void copyFile(File source, File destination) throws IOException {
        try (InputStream input = new FileInputStream(source);
             FileOutputStream output = new FileOutputStream(destination)) {
            copyStream(input, output);
        }
    }

    private void copyStream(InputStream input, java.io.OutputStream output) throws IOException {
        byte[] buffer = new byte[16 * 1024];
        int read;
        while ((read = input.read(buffer)) != -1) {
            output.write(buffer, 0, read);
        }
    }

    private String fileName(Uri uri) {
        ContentResolver resolver = getContentResolver();
        Cursor cursor = null;
        try {
            cursor = resolver.query(uri, new String[]{OpenableColumns.DISPLAY_NAME},
                    null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0 && cursor.getString(index) != null) {
                    return cursor.getString(index);
                }
            }
        } catch (Exception ignored) {
            // Fall back to the URI's last path segment below.
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
        String last = uri.getLastPathSegment();
        return last == null ? getString(R.string.selected_none) : last;
    }

    private String rootCauseMessage(Throwable error) {
        StringBuilder result = new StringBuilder();
        Throwable current = error;
        int depth = 0;
        while (current != null && depth < 4) {
            String message = current.getMessage();
            if (message != null && message.trim().length() > 0) {
                if (result.length() > 0 && result.indexOf(message) < 0) {
                    result.append("\n");
                }
                if (result.indexOf(message) < 0) {
                    result.append(message.trim());
                }
            }
            current = current.getCause();
            depth++;
        }
        if (result.length() == 0) {
            return getString(R.string.unsupported_manifest);
        }
        return result.toString();
    }

    private LinearLayout apkRow(String name) {
        LinearLayout row = horizontal();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(9), dp(14), dp(9));
        row.setBackground(roundBackground(COLOR_EMERALD_PALE, dp(26), 0));

        ImageView icon = new ImageView(this);
        if (selectedIcon != null) {
            icon.setImageDrawable(selectedIcon);
        } else {
            icon.setImageResource(R.drawable.ic_apk);
        }
        icon.setContentDescription(getString(R.string.apk_icon_description));
        icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        row.addView(icon, new LinearLayout.LayoutParams(dp(38), dp(38)));

        TextView file = messageText(name, COLOR_DARK_TEXT);
        file.setTextSize(13);
        file.setTypeface(Typeface.create("monospace", Typeface.BOLD));
        file.setSingleLine(true);
        file.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        file.setGravity(Gravity.CENTER_VERTICAL | Gravity.LEFT);
        if (Build.VERSION.SDK_INT >= 17) {
            file.setTextDirection(View.TEXT_DIRECTION_LTR);
        }
        LinearLayout.LayoutParams fileParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        fileParams.leftMargin = dp(10);
        row.addView(file, fileParams);
        return row;
    }

    private TextView statusIcon(String value, int backgroundColor, int textColor) {
        TextView icon = heading(value, 48, textColor);
        icon.setGravity(Gravity.CENTER);
        icon.setBackground(roundBackground(backgroundColor, dp(28), 0));
        return icon;
    }

    private TextView errorMessage(String message) {
        TextView error = messageText(message, COLOR_ROSE);
        error.setTextSize(12);
        error.setGravity(Gravity.CENTER);
        error.setPadding(dp(14), dp(10), dp(14), dp(10));
        error.setTextIsSelectable(true);
        if (Build.VERSION.SDK_INT >= 17) {
            error.setTextDirection(View.TEXT_DIRECTION_LTR);
        }
        error.setBackground(roundBackground(COLOR_ROSE_LIGHT, dp(24), 0));
        return error;
    }

    private LinearLayout labelRow(String label, String step) {
        LinearLayout row = horizontal();
        TextView left = heading(label, 14, COLOR_MUTED);
        TextView right = heading(step, 14, COLOR_DARK_GREEN);
        row.addView(left, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(right, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return row;
    }

    private Button button(String label, int backgroundColor, int textColor,
                          int textSize, float radius) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextSize(textSize);
        button.setTextColor(textColor);
        button.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        button.setGravity(Gravity.CENTER);
        button.setAllCaps(false);
        button.setPadding(dp(18), dp(13), dp(18), dp(13));
        button.setMinHeight(0);
        button.setMinimumHeight(0);
        button.setBackground(roundBackground(backgroundColor, dp((int) radius), 0));
        return button;
    }

    private TextView heading(String value, int size, int color) {
        TextView text = messageText(value, color);
        text.setTextSize(size);
        text.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        return text;
    }

    private TextView messageText(String value, int color) {
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextColor(color);
        text.setGravity(Gravity.CENTER_VERTICAL);
        return text;
    }

    private boolean isRtl() {
        return Build.VERSION.SDK_INT >= 17
                && getResources().getConfiguration().getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
    }

    private LinearLayout horizontal() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.HORIZONTAL);
        if (Build.VERSION.SDK_INT >= 17) {
            layout.setLayoutDirection(getResources().getConfiguration().getLayoutDirection());
        }
        return layout;
    }

    private LinearLayout vertical() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout.LayoutParams margins(int left, int top, int right, int bottom) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.setMargins(left, top, right, bottom);
        return params;
    }

    private LinearLayout.LayoutParams margins(int left, int top, int right, int bottom,
                                              float weight) {
        LinearLayout.LayoutParams params = margins(left, top, right, bottom);
        params.height = 0;
        params.weight = weight;
        return params;
    }

    private LinearLayout.LayoutParams matchWrap(int bottom) {
        return margins(0, 0, 0, bottom);
    }

    private GradientDrawable roundBackground(int color, int radius, int strokeColor) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(radius);
        if (strokeColor != 0) {
            drawable.setStroke(dp(1), strokeColor);
        }
        return drawable;
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private String androidVersionName(int api) {
        switch (api) {
            case 1: return "1.0";
            case 2: return "1.1";
            case 3: return "1.5";
            case 4: return "1.6";
            case 5: return "2.0";
            case 6: return "2.0.1";
            case 7: return "2.1";
            case 8: return "2.2";
            case 9: return "2.3";
            case 10: return "2.3.3";
            case 11: return "3.0";
            case 12: return "3.1";
            case 13: return "3.2";
            case 14: return "4.0";
            case 15: return "4.0.3";
            case 16: return "4.1";
            case 17: return "4.2";
            case 18: return "4.3";
            case 19: return "4.4";
            case 20: return "4.4W";
            case 21: return "5.0";
            case 22: return "5.1";
            case 23: return "6.0";
            case 24: return "7.0";
            case 25: return "7.1";
            case 26: return "8.0";
            case 27: return "8.1";
            case 28: return "9";
            case 29: return "10";
            case 30: return "11";
            case 31: return "12";
            case 32: return "12L";
            case 33: return "13";
            case 34: return "14";
            case 35: return "15";
            case 36: return "16";
            case 37: return "17";
            default: return String.valueOf(api);
        }
    }

    private static final class InstalledApp {
        final String label;
        final String packageName;
        final String sourcePath;
        final Drawable icon;

        InstalledApp(String label, String packageName, String sourcePath, Drawable icon) {
            this.label = label;
            this.packageName = packageName;
            this.sourcePath = sourcePath;
            this.icon = icon;
        }
    }

    private final class InstalledAppAdapter extends BaseAdapter {
        private final List<InstalledApp> apps;

        InstalledAppAdapter(List<InstalledApp> apps) {
            this.apps = apps;
        }

        @Override
        public int getCount() {
            return apps.size();
        }

        @Override
        public InstalledApp getItem(int position) {
            return apps.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            AppRowHolder holder;
            LinearLayout row;
            if (convertView == null) {
                row = horizontal();
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setMinimumHeight(dp(72));
                row.setPadding(dp(8), dp(8), dp(8), dp(8));

                ImageView icon = new ImageView(MainActivity.this);
                icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
                row.addView(icon, new LinearLayout.LayoutParams(dp(48), dp(48)));

                LinearLayout text = vertical();
                text.setGravity(Gravity.CENTER_VERTICAL);
                LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                textParams.leftMargin = dp(12);
                row.addView(text, textParams);

                TextView name = heading("", 15, COLOR_DARK_TEXT);
                name.setSingleLine(true);
                text.addView(name, matchWrap(2));
                TextView packageName = messageText("", COLOR_MUTED);
                packageName.setTextSize(11);
                packageName.setSingleLine(true);
                packageName.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                text.addView(packageName);

                holder = new AppRowHolder(icon, name, packageName);
                row.setTag(holder);
            } else {
                row = (LinearLayout) convertView;
                holder = (AppRowHolder) row.getTag();
            }

            InstalledApp app = getItem(position);
            holder.icon.setImageDrawable(app.icon);
            holder.name.setText(app.label);
            holder.packageName.setText(app.packageName);
            return row;
        }
    }

    private static final class AppRowHolder {
        final ImageView icon;
        final TextView name;
        final TextView packageName;

        AppRowHolder(ImageView icon, TextView name, TextView packageName) {
            this.icon = icon;
            this.name = name;
            this.packageName = packageName;
        }
    }

    private static final int COLOR_BACKGROUND = 0xfff4faf6;
    private static final int COLOR_DARK_TEXT = 0xff17231e;
    private static final int COLOR_MUTED = 0xff687871;
    private static final int COLOR_EMERALD = 0xff16835d;
    private static final int COLOR_DARK_GREEN = 0xff075c43;
    private static final int COLOR_EMERALD_LIGHT = 0xffd8f3e3;
    private static final int COLOR_EMERALD_PALE = 0xffe9f8ee;
    private static final int COLOR_BORDER = 0x332d8a65;
    private static final int COLOR_SLATE_LIGHT = 0xffe9edf0;
    private static final int COLOR_ROSE_LIGHT = 0xffffe3e5;
    private static final int COLOR_ROSE = 0xffbd293b;
    private static final int COLOR_AMBER_LIGHT = 0xffffefbd;
    private static final int COLOR_AMBER_DARK = 0xff674d00;
}
