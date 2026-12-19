package org.jeelunbound.photofriends;

import android.app.Activity;
import android.content.ClipData;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.ResultReceiver;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.ArrayList;

/** Runs in the test APK's separate UID, which does not load the target app's Kotlin runtime. */
public final class FictionalShareReceiver extends Activity {
    @Override
    @SuppressWarnings("deprecation")
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ResultReceiver callback = getIntent().getParcelableExtra("fictional-result");
        Bundle result = new Bundle();
        result.putInt("uid", Process.myUid());
        int outcome = RESULT_CANCELED;
        try {
            result.putStringArrayList("hashes", readFixture(getIntent().getClipData()));
            outcome = RESULT_OK;
        } catch (Exception error) {
            result.putString("failure", error.getClass().getSimpleName());
        }
        if (callback != null) callback.send(outcome, result);
        finish();
    }

    private ArrayList<String> readFixture(ClipData clip) throws Exception {
        if (clip == null || clip.getItemCount() < 1 || clip.getItemCount() > 2) throw new IOException();
        String authority = getPackageName().replaceFirst("\\.test$", "") + ".share-snapshots";
        ArrayList<String> hashes = new ArrayList<>();
        for (int index = 0; index < clip.getItemCount(); index++) {
            Uri uri = clip.getItemAt(index).getUri();
            if (uri == null || !authority.equals(uri.getAuthority())) throw new IOException();
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream input = getContentResolver().openInputStream(uri)) {
                if (input == null) throw new IOException();
                byte[] buffer = new byte[8192];
                int total = 0;
                int count;
                while ((count = input.read(buffer)) != -1) {
                    total += count;
                    if (total > 64 * 1024) throw new IOException();
                    digest.update(buffer, 0, count);
                }
            }
            assertDenied(uri, "w");
            Uri neighbor = uri.buildUpon().path("/snapshot/" + uri.getPathSegments().get(1) + "/99").build();
            assertDenied(neighbor, "r");
            StringBuilder hex = new StringBuilder(64);
            for (byte value : digest.digest()) {
                hex.append(Character.forDigit((value >> 4) & 15, 16));
                hex.append(Character.forDigit(value & 15, 16));
            }
            hashes.add(hex.toString());
        }
        return hashes;
    }

    private void assertDenied(Uri uri, String mode) throws IOException {
        try (ParcelFileDescriptor opened = getContentResolver().openFileDescriptor(uri, mode)) {
            if (opened != null) throw new IOException("Unexpected fixture access");
        } catch (SecurityException | FileNotFoundException expected) {
            return;
        }
        throw new IOException("Expected an explicit access denial");
    }
}
