package com.example.backport;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** The deliberately small, dependency-free Backport screen. */
public final class MainActivity extends Activity {
    private static final int PICK_APK = 42;
    private static final String APK_MIME = "application/vnd.android.package-archive";

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private Button chooseButton;
    private Button patchButton;
    private Button installButton;
    private Button shareButton;
    private Spinner sdkSpinner;
    private TextView selectedText;
    private TextView statusText;
    private File selectedApk;
    private File patchedApk;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildScreen();
        handleIncomingIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingIntent(intent);
    }

    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }

    private void buildScreen() {
        final int teal = 0xff2e7d6b;
        final int darkText = 0xff18332d;
        final int padding = dp(20);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(padding, dp(24), padding, dp(24));
        content.setBackgroundColor(0xfff7fbf9);
        if (Build.VERSION.SDK_INT >= 17) {
            content.setLayoutDirection(getResources().getConfiguration().getLayoutDirection());
        }
        scroll.addView(content, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = text(getString(com.example.backport.R.string.app_name), 30, darkText);
        title.setGravity(Gravity.CENTER_HORIZONTAL);
        content.addView(title, matchWrap(dp(4)));

        TextView welcome = text(getString(com.example.backport.R.string.welcome), 17, 0xff42635a);
        welcome.setGravity(Gravity.CENTER_HORIZONTAL);
        content.addView(welcome, matchWrap(dp(22)));

        chooseButton = new Button(this);
        chooseButton.setText(com.example.backport.R.string.choose_apk);
        chooseButton.setTextColor(teal);
        chooseButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                chooseApk();
            }
        });
        content.addView(chooseButton, matchWrap(dp(12)));

        selectedText = text(getString(com.example.backport.R.string.selected_none), 15, 0xff536b64);
        selectedText.setGravity(Gravity.CENTER_HORIZONTAL);
        content.addView(selectedText, matchWrap(dp(24)));

        TextView minimumLabel = text(getString(com.example.backport.R.string.minimum_sdk), 17, darkText);
        content.addView(minimumLabel, matchWrap(dp(8)));

        sdkSpinner = new Spinner(this);
        populateSdkSpinner();
        content.addView(sdkSpinner, matchWrap(dp(16)));

        patchButton = new Button(this);
        patchButton.setText(com.example.backport.R.string.patch_apk);
        patchButton.setTextColor(teal);
        patchButton.setEnabled(false);
        patchButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                patchSelectedApk();
            }
        });
        content.addView(patchButton, matchWrap(dp(12)));

        statusText = text(getString(com.example.backport.R.string.ready), 15, 0xff42635a);
        statusText.setGravity(Gravity.CENTER_HORIZONTAL);
        content.addView(statusText, matchWrap(dp(24)));

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER);
        installButton = new Button(this);
        installButton.setText(com.example.backport.R.string.install_apk);
        installButton.setTextColor(teal);
        installButton.setEnabled(false);
        installButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                installPatchedApk();
            }
        });
        shareButton = new Button(this);
        shareButton.setText(com.example.backport.R.string.share_apk);
        shareButton.setTextColor(teal);
        shareButton.setEnabled(false);
        shareButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                sharePatchedApk();
            }
        });
        actions.addView(installButton, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        actions.addView(shareButton, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        content.addView(actions, matchWrap(0));

        setContentView(scroll);
    }

    private void populateSdkSpinner() {
        int deviceSdk = Build.VERSION.SDK_INT;
        final List<Integer> versions = new ArrayList<Integer>();
        final List<String> labels = new ArrayList<String>();
        for (int api = 1; api <= deviceSdk; api++) {
            versions.add(api);
            labels.add(getString(com.example.backport.R.string.api_version, api));
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(this,
                android.R.layout.simple_spinner_item, labels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        sdkSpinner.setAdapter(adapter);
        // The list is ordered by API level, so this is the device API by default.
        sdkSpinner.setSelection(Math.max(0, deviceSdk - 1));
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
                statusText.setText(com.example.backport.R.string.file_picker_unavailable);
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
            acceptInputUri(uri, data.getFlags());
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
            acceptInputUri(uri, intent.getFlags());
        }
    }

    private void acceptInputUri(final Uri uri, int intentFlags) {
        selectedApk = null;
        patchedApk = null;
        updateActionButtons(false, false);
        chooseButton.setEnabled(false);
        patchButton.setEnabled(false);
        selectedText.setText(fileName(uri));
        statusText.setText(com.example.backport.R.string.opening_file);
        // Copy immediately while the temporary grant from the picker/file manager
        // is still valid. The app does not need to retain that grant afterward.
        worker.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final File copied = copyInputToCache(uri);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            selectedApk = copied;
                            chooseButton.setEnabled(true);
                            patchButton.setEnabled(true);
                            statusText.setText(com.example.backport.R.string.ready);
                        }
                    });
                } catch (final Exception error) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            chooseButton.setEnabled(true);
                            statusText.setText(getString(com.example.backport.R.string.error_prefix,
                                    safeMessage(error)));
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

    private void patchSelectedApk() {
        if (selectedApk == null) {
            statusText.setText(com.example.backport.R.string.choose_file_first);
            return;
        }
        final int targetSdk = selectedSdk();
        setBusy(true);
        statusText.setText(com.example.backport.R.string.patching);
        worker.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final File result = ApkArchivePatcher.patchAndSign(
                            MainActivity.this, selectedApk, targetSdk);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            patchedApk = result;
                            setBusy(false);
                            updateActionButtons(true, true);
                            statusText.setText(com.example.backport.R.string.done);
                        }
                    });
                } catch (final Exception error) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            setBusy(false);
                            updateActionButtons(false, false);
                            statusText.setText(getString(
                                    com.example.backport.R.string.error_prefix,
                                    safeMessage(error)));
                        }
                    });
                }
            }
        });
    }

    private void setBusy(boolean busy) {
        chooseButton.setEnabled(!busy);
        patchButton.setEnabled(!busy && selectedApk != null);
        sdkSpinner.setEnabled(!busy);
        if (busy) {
            updateActionButtons(false, false);
        }
    }

    private void updateActionButtons(boolean canInstall, boolean canShare) {
        installButton.setEnabled(canInstall && patchedApk != null);
        shareButton.setEnabled(canShare && patchedApk != null);
    }

    private void installPatchedApk() {
        if (patchedApk == null) {
            return;
        }
        Uri uri = PatchedApkProvider.uriForFile(this, patchedApk);
        Intent install = new Intent(Intent.ACTION_VIEW);
        install.setDataAndType(uri, APK_MIME);
        install.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(install);
        } catch (ActivityNotFoundException error) {
            statusText.setText(com.example.backport.R.string.install_unavailable);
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
        try {
            startActivity(Intent.createChooser(share,
                    getString(com.example.backport.R.string.share_title)));
        } catch (ActivityNotFoundException error) {
            statusText.setText(com.example.backport.R.string.share_unavailable);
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
        return last == null ? getString(com.example.backport.R.string.selected_none) : last;
    }

    private String safeMessage(Throwable error) {
        String message = error.getMessage();
        if (message == null || message.trim().length() == 0) {
            return getString(com.example.backport.R.string.unsupported_manifest);
        }
        return message;
    }

    private TextView text(String value, int sizeSp, int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(sizeSp);
        view.setTextColor(color);
        return view;
    }

    private LinearLayout.LayoutParams matchWrap(int bottomMargin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = bottomMargin;
        return params;
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }
}
