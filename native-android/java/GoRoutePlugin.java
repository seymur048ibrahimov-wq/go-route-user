package com.goroute.user;

import android.Manifest;
import android.os.Build;
import android.os.CancellationSignal;

import androidx.activity.result.ActivityResult;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;
import androidx.credentials.Credential;
import androidx.credentials.CredentialManager;
import androidx.credentials.CredentialManagerCallback;
import androidx.credentials.CustomCredential;
import androidx.credentials.GetCredentialRequest;
import androidx.credentials.GetCredentialResponse;
import androidx.credentials.CredentialOption;
import androidx.credentials.exceptions.GetCredentialCancellationException;
import androidx.credentials.exceptions.GetCredentialException;
import com.google.android.libraries.identity.googleid.GetGoogleIdOption;
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption;
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential;

import com.getcapacitor.JSObject;
import com.getcapacitor.PermissionState;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.ActivityCallback;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;
import com.google.android.gms.auth.api.signin.GoogleSignIn;
import com.google.android.gms.auth.api.signin.GoogleSignInAccount;
import com.google.android.gms.auth.api.signin.GoogleSignInClient;
import com.google.android.gms.auth.api.signin.GoogleSignInOptions;
import com.google.android.gms.common.api.ApiException;
import com.google.firebase.messaging.FirebaseMessaging;

/** JS: window.Capacitor.Plugins.GoRouteNative — Google giriş, push token, bildiriş icazəsi */
@CapacitorPlugin(
        name = "GoRouteNative",
        permissions = {
                @Permission(strings = {Manifest.permission.POST_NOTIFICATIONS}, alias = "notifications")
        }
)
public class GoRoutePlugin extends Plugin {

    @PluginMethod
    public void getToken(final PluginCall call) {
        try {
            FirebaseMessaging.getInstance().getToken().addOnCompleteListener(task -> {
                if (task.isSuccessful() && task.getResult() != null) {
                    JSObject r = new JSObject();
                    r.put("token", task.getResult());
                    call.resolve(r);
                } else {
                    String m = task.getException() != null ? task.getException().getMessage() : "naməlum";
                    call.reject("FCM token alınmadı: " + m);
                }
            });
        } catch (Exception e) {
            call.reject("Firebase qurulmayıb (google-services.json yoxdur?): " + e.getMessage());
        }
    }

    /** Bildiriş icazəsini soruşur (Android 13+). Nəticə: { enabled: true/false } */
    @PluginMethod
    public void askNotifications(PluginCall call) {
        Notifier.ensureChannels(getContext());
        if (Build.VERSION.SDK_INT >= 33 && getPermissionState("notifications") != PermissionState.GRANTED) {
            requestPermissionForAlias("notifications", call, "notifCallback");
        } else {
            resolveEnabled(call);
        }
    }

    @PermissionCallback
    private void notifCallback(PluginCall call) {
        resolveEnabled(call);
    }

    private void resolveEnabled(PluginCall call) {
        JSObject r = new JSObject();
        r.put("enabled", NotificationManagerCompat.from(getContext()).areNotificationsEnabled());
        call.resolve(r);
    }

    @PluginMethod
    public void getInfo(PluginCall call) {
        JSObject r = new JSObject();
        r.put("googleSignIn", true);
        r.put("enabled", NotificationManagerCompat.from(getContext()).areNotificationsEnabled());
        call.resolve(r);
    }

    // ===== Google ilə giriş =====
    // Kod 12502 ("sign-in currently in progress") səbəbləri: ikiqat toxunuş, Credential Manager pəncərəsi hələ bağlanmamış
    // klassik pəncərənin açılması, köhnə sessiyanın qalması. Bu blok: eyni anda yalnız 1 giriş, əvvəlki sorğunu ləğv edir,
    // klassik pəncərədən əvvəl gözləyir, 12502-də hesabı təmizləyib 1 dəfə təkrar cəhd edir, ilk xətanı da bildirir.
    private static volatile long googleBusySince = 0;
    private CancellationSignal googleCancel;
    private boolean legacyRetried = false;
    private String firstGoogleError = "";
    private String lastServerClientId = "";

    private static boolean googleBusy() {
        return googleBusySince != 0 && (System.currentTimeMillis() - googleBusySince) < 90000;
    }
    private static void googleDone() { googleBusySince = 0; }

    private static String sha1Hex(byte[] cert) throws Exception {
        java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-1");
        byte[] d = md.digest(cert);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < d.length; i++) { if (i > 0) sb.append(':'); sb.append(String.format("%02X", d[i])); }
        return sb.toString();
    }

    /** Quraşdırılmış tətbiqin BÜTÜN imza sertifikatlarının SHA-1-i (Firebase-dəki siyahı ilə tutuşdurmaq üçün) */
    private String appSha1() {
        try {
            android.content.pm.PackageManager pm = getContext().getPackageManager();
            String pkg = getContext().getPackageName();
            StringBuilder out = new StringBuilder();
            if (Build.VERSION.SDK_INT >= 28) {
                android.content.pm.PackageInfo pi = pm.getPackageInfo(pkg, android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES);
                android.content.pm.Signature[] cur = pi.signingInfo.getApkContentsSigners();
                for (int i = 0; i < cur.length; i++) out.append(i > 0 ? " ; " : "").append(sha1Hex(cur[i].toByteArray()));
                android.content.pm.Signature[] hist = pi.signingInfo.getSigningCertificateHistory();
                if (hist != null && hist.length > 0) {
                    out.append(" || tarix: ");
                    for (int i = 0; i < hist.length; i++) out.append(i > 0 ? " ; " : "").append(sha1Hex(hist[i].toByteArray()));
                }
                out.append(pi.signingInfo.hasMultipleSigners() ? " || cox-imza" : "");
            } else {
                @SuppressWarnings("deprecation")
                android.content.pm.PackageInfo pi = pm.getPackageInfo(pkg, android.content.pm.PackageManager.GET_SIGNATURES);
                for (int i = 0; i < pi.signatures.length; i++) out.append(i > 0 ? " ; " : "").append(sha1Hex(pi.signatures[i].toByteArray()));
            }
            return out.toString();
        } catch (Exception e) {
            return "?";
        }
    }

    private void googleReject(PluginCall call, String msg) {
        googleDone();
        String extra = (firstGoogleError == null || firstGoogleError.isEmpty()) ? "" : " | CM: " + firstGoogleError;
        call.reject(msg + extra + " | SHA1: " + appSha1());
    }

    /** Google ilə giriş (Android Credential Manager). Nəticə: { idToken, email, name }. JS bunu Firebase-ə verir.
     *  Əvvəl "Google ilə daxil ol" düyməsi üçün nəzərdə tutulmuş pəncərə (GetSignInWithGoogleOption) açılır;
     *  "hesab tapılmadı" xətası olsa, köhnə üsula (GetGoogleIdOption), o da olmasa klassik pəncərəyə keçir. */
    @PluginMethod
    public void googleSignIn(final PluginCall call) {
        final String serverClientId = call.getString("serverClientId");
        if (serverClientId == null || serverClientId.isEmpty()) { call.reject("serverClientId yoxdur"); return; }
        if (googleBusy()) { call.reject("Giriş artıq davam edir"); return; }
        googleBusySince = System.currentTimeMillis();
        legacyRetried = false;
        firstGoogleError = "";
        lastServerClientId = serverClientId;
        try { if (googleCancel != null) googleCancel.cancel(); } catch (Exception ignored) { }
        try {
            CredentialOption first = new GetSignInWithGoogleOption.Builder(serverClientId).build();
            requestGoogle(call, first, serverClientId, true);
        } catch (Exception e) {
            googleReject(call, "Google giriş açılmadı: " + e.getMessage());
        }
    }

    private void requestGoogle(final PluginCall call, CredentialOption option, final String serverClientId, final boolean canFallback) {
        try {
            GetCredentialRequest req = new GetCredentialRequest.Builder().addCredentialOption(option).build();
            CredentialManager cm = CredentialManager.create(getActivity());
            googleCancel = new CancellationSignal();
            cm.getCredentialAsync(getActivity(), req, googleCancel,
                    ContextCompat.getMainExecutor(getContext()),
                    new CredentialManagerCallback<GetCredentialResponse, GetCredentialException>() {
                        @Override
                        public void onResult(GetCredentialResponse res) {
                            try {
                                Credential c = res.getCredential();
                                if (c instanceof CustomCredential
                                        && GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL.equals(c.getType())) {
                                    GoogleIdTokenCredential g = GoogleIdTokenCredential.createFrom(((CustomCredential) c).getData());
                                    JSObject r = new JSObject();
                                    r.put("idToken", g.getIdToken());
                                    r.put("email", g.getId());
                                    r.put("name", g.getDisplayName() == null ? "" : g.getDisplayName());
                                    googleDone();
                                    call.resolve(r);
                                } else {
                                    googleReject(call, "Google məlumatı alınmadı");
                                }
                            } catch (Exception e) {
                                googleReject(call, "Google giriş xətası: " + e.getMessage());
                            }
                        }

                        @Override
                        public void onError(GetCredentialException e) {
                            String em = e.getMessage() == null ? e.getType() : e.getMessage();
                            if (firstGoogleError.isEmpty() && em != null) firstGoogleError = em.replaceAll("\\s+", " ");
                            if (canFallback && !isUserCancel(e)) {
                                try {
                                    CredentialOption second = new GetGoogleIdOption.Builder()
                                            .setFilterByAuthorizedAccounts(false)
                                            .setServerClientId(serverClientId)
                                            .setAutoSelectEnabled(false)
                                            .build();
                                    requestGoogle(call, second, serverClientId, false);
                                    return;
                                } catch (Exception ignored) { }
                            }
                            // Credential Manager iki cəhdlə də alınmadı: köhnə (klassik) Google giriş pəncərəsi son çarədir
                            if (!canFallback && !isUserCancel(e)) {
                                // Credential Manager pəncərəsi tam bağlansın deyə bir az gözlə (12502 qarşısı)
                                new android.os.Handler(android.os.Looper.getMainLooper())
                                        .postDelayed(() -> legacyGoogle(call, serverClientId), 700);
                                return;
                            }
                            googleDone();
                            call.reject(e.getMessage() == null ? "Giriş ləğv edildi" : e.getMessage(), e.getType());
                        }
                    });
        } catch (Exception e) {
            googleReject(call, "Google giriş açılmadı: " + e.getMessage());
        }
    }

    /** Android "[16] Account reauth failed" xətasını da "ləğv" kimi bildirir — bu real ləğv deyil, ehtiyat yola keçmək lazımdır */
    private static boolean isUserCancel(GetCredentialException e) {
        if (!(e instanceof GetCredentialCancellationException)) return false;
        String m = e.getMessage() == null ? "" : e.getMessage().toLowerCase();
        return !(m.contains("reauth") || m.contains("[16]"));
    }

    private void legacyGoogle(final PluginCall call, final String serverClientId) {
        try {
            GoogleSignInOptions gso = new GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
                    .requestIdToken(serverClientId).requestEmail().build();
            final GoogleSignInClient client = GoogleSignIn.getClient(getActivity(), gso);
            // signOut + revokeAccess: köhnə/ilişmiş sessiya qalmasın (12502 / 16 səbəbi)
            client.signOut().addOnCompleteListener(t1 ->
                    client.revokeAccess().addOnCompleteListener(t2 ->
                            startActivityForResult(call, client.getSignInIntent(), "legacyGoogleResult")));
        } catch (Exception e) {
            googleReject(call, "Google giriş açılmadı: " + e.getMessage());
        }
    }

    @ActivityCallback
    private void legacyGoogleResult(PluginCall call, ActivityResult result) {
        if (call == null) { googleDone(); return; }
        try {
            GoogleSignInAccount a = GoogleSignIn.getSignedInAccountFromIntent(result.getData()).getResult(ApiException.class);
            if (a == null || a.getIdToken() == null) { googleReject(call, "Google məlumatı alınmadı"); return; }
            JSObject r = new JSObject();
            r.put("idToken", a.getIdToken());
            r.put("email", a.getEmail() == null ? "" : a.getEmail());
            r.put("name", a.getDisplayName() == null ? "" : a.getDisplayName());
            googleDone();
            call.resolve(r);
        } catch (ApiException e) {
            int code = e.getStatusCode();
            if (code == 12502 && !legacyRetried) {
                // "Giriş artıq gedir": sessiyanı təmizləyib 1 dəfə təkrar cəhd et
                legacyRetried = true;
                new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                    try {
                        GoogleSignInOptions gso = new GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
                                .requestIdToken(lastServerClientId)
                                .requestEmail().build();
                        final GoogleSignInClient client = GoogleSignIn.getClient(getActivity(), gso);
                        client.signOut().addOnCompleteListener(t ->
                                startActivityForResult(call, client.getSignInIntent(), "legacyGoogleResult"));
                    } catch (Exception ex) {
                        googleReject(call, "Google giriş xətası (kod 12502)");
                    }
                }, 900);
                return;
            }
            if (code == 12501) { googleDone(); call.reject("Giriş ləğv edildi"); return; }
            googleReject(call, "Google giriş xətası (kod " + code + ")");
        } catch (Exception e) {
            googleReject(call, "Google giriş xətası: " + e.getMessage());
        }
    }
}
