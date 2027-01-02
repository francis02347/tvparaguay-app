package com.tvpy.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import org.json.JSONObject;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.EnumMap;
import java.util.Map;
import java.security.SecureRandom;

public class RemoteControlManager {
    private static final String TAG = "RemoteControlManager";
    private static RemoteControlManager instance;

    private String pin;
    private LocalRemoteServer localServer;
    private WebView cloudBridgeWebView;
    private java.lang.ref.WeakReference<Activity> cloudBridgeActivityRef;
    private volatile boolean cloudBridgeReady;
    private volatile String cloudBridgeStatus = "Conectando al servicio de emparejamiento por PIN...";
    private TextView cloudBridgeStatusView;
    private boolean isClientConnected = false;
    private RemoteCommandListener currentListener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private String lastChannelName = "";
    private int lastChannelNumber = 1;
    private Context appContext;
    private java.lang.ref.WeakReference<Activity> activeActivityRef;
    private Bitmap cachedQrBitmap = null;
    private String cachedQrUrl = null;
    private final java.util.concurrent.ConcurrentHashMap<String, Long> activeClients = new java.util.concurrent.ConcurrentHashMap<>();
    private static final long CLIENT_TIMEOUT_MS = 8500;

    private final Runnable heartbeatCleanerRunnable = new Runnable() {
        @Override
        public void run() {
            checkActiveClientsTimeout();
            mainHandler.postDelayed(this, 3000);
        }
    };

    public interface QrCallback {
        void onQrLoaded(Bitmap bitmap, String localUrl);
        void onError(Exception e);
    }

    public interface RemoteCommandListener {
        void onRemoteCommand(String action, JSONObject data);
        void onClientConnected();
        void onClientDisconnected();
    }

    public static synchronized RemoteControlManager getInstance() {
        if (instance == null) {
            instance = new RemoteControlManager();
        }
        return instance;
    }

    private RemoteControlManager() {
        int randomPin = 100000 + new SecureRandom().nextInt(900000);
        this.pin = String.valueOf(randomPin);
    }

    public String getPin() {
        return pin;
    }

    public String getLastChannelName() {
        return lastChannelName;
    }

    public int getLastChannelNumber() {
        return lastChannelNumber;
    }

    public void init(Context context) {
        this.appContext = context.getApplicationContext();

        // Iniciar servidor HTTP local para control por Wi-Fi
        if (localServer == null) {
            localServer = new LocalRemoteServer(appContext);
            localServer.start();
            Log.d(TAG, "Local Wi-Fi Remote Server started.");
        }
        if (context instanceof Activity) {
            startCloudBridge((Activity) context);
        }

        // Iniciar monitor de latidos / presencia de clientes remotos
        mainHandler.removeCallbacks(heartbeatCleanerRunnable);
        mainHandler.postDelayed(heartbeatCleanerRunnable, 3000);

        // Precargar codigo QR en segundo plano
        getOrGenerateQrBitmap(appContext, null);
    }

    public void ensureCloudBridge(Activity activity) {
        if (activity == null || activity.isFinishing()) return;
        this.appContext = activity.getApplicationContext();
        startCloudBridge(activity);
    }

    private synchronized void startCloudBridge(Activity activity) {
        if (activity == null || activity.isFinishing()) return;
        Activity currentBridgeActivity = cloudBridgeActivityRef != null
                ? cloudBridgeActivityRef.get() : null;
        if (cloudBridgeWebView != null && currentBridgeActivity == activity) return;

        if (cloudBridgeWebView != null) {
            try {
                ViewGroup parent = (ViewGroup) cloudBridgeWebView.getParent();
                if (parent != null) parent.removeView(cloudBridgeWebView);
                cloudBridgeWebView.stopLoading();
                cloudBridgeWebView.destroy();
            } catch (Exception ignored) {}
            cloudBridgeWebView = null;
        }

        try {
            updateCloudBridgeStatus("Conectando TV al servicio de PIN...", false);
            WebView webView = new WebView(activity);
            WebSettings settings = webView.getSettings();
            settings.setJavaScriptEnabled(true);
            settings.setDomStorageEnabled(true);
            settings.setAllowFileAccess(true);
            settings.setMediaPlaybackRequiresUserGesture(false);
            webView.setWebViewClient(new WebViewClient() {
                @Override
                public void onReceivedError(WebView view, WebResourceRequest request,
                                            WebResourceError error) {
                    Log.e(TAG, "Cloud bridge WebView error " + error.getErrorCode() + ": "
                            + error.getDescription() + " (" + request.getUrl() + ")");
                }
            });
            webView.setWebChromeClient(new WebChromeClient() {
                @Override
                public boolean onConsoleMessage(android.webkit.ConsoleMessage message) {
                    Log.d(TAG, "Cloud bridge JS: " + message.message()
                            + " at " + message.sourceId() + ":" + message.lineNumber());
                    return true;
                }
            });
            webView.addJavascriptInterface(new CloudBridge(), "AndroidBridge");
            webView.setAlpha(0.01f);
            webView.setFocusable(false);
            webView.setFocusableInTouchMode(false);
            webView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            activity.addContentView(webView, new FrameLayout.LayoutParams(
                    1, 1, Gravity.TOP | Gravity.START));
            cloudBridgeWebView = webView;
            cloudBridgeActivityRef = new java.lang.ref.WeakReference<>(activity);
            webView.loadUrl("file:///android_asset/remote_bridge.html?pin=" + pin);
            Log.d(TAG, "Cloud pairing bridge starting for PIN " + pin);
        } catch (Exception e) {
            Log.e(TAG, "Could not start cloud pairing bridge", e);
        }
    }

    private final class CloudBridge {
        @JavascriptInterface
        public void onBridgeReady(String bridgePin) {
            if (pin.equals(bridgePin)) {
                Log.d(TAG, "Cloud pairing bridge ready for PIN " + bridgePin);
                updateCloudBridgeStatus("● PIN listo para conectar: " + bridgePin, true);
                sendNowPlayingToCloud();
            } else {
                Log.w(TAG, "Cloud bridge PIN did not match the active PIN.");
                updateCloudBridgeStatus("⚠ El puente remoto informó un PIN distinto; reintentando...", false);
            }
        }

        @JavascriptInterface
        public void onClientConnected() {
            recordClientHeartbeat("cloud_peer");
            sendNowPlayingToCloud();
        }

        @JavascriptInterface
        public void onClientHeartbeat() {
            recordClientHeartbeat("cloud_peer");
        }

        @JavascriptInterface
        public void onClientDisconnected() {
            removeClient("cloud_peer");
        }

        @JavascriptInterface
        public void onBridgeError(String error) {
            Log.w(TAG, "Cloud pairing bridge error for PIN " + pin + ": " + error);
            updateCloudBridgeStatus("⚠ Servicio PIN reconectando (" + error + ")", false);
        }

        @JavascriptInterface
        public void onCommand(String commandJson) {
            try {
                JSONObject data = new JSONObject(commandJson);
                String action = data.optString("action", "");
                if (!action.isEmpty()) dispatchDirectCommand(action, data);
            } catch (Exception e) {
                Log.w(TAG, "Ignoring invalid cloud remote command", e);
            }
        }
    }

    public void setListener(RemoteCommandListener listener) {
        this.currentListener = listener;
    }

    private void updateCloudBridgeStatus(String status, boolean ready) {
        cloudBridgeReady = ready;
        cloudBridgeStatus = status;
        mainHandler.post(() -> {
            TextView statusView = cloudBridgeStatusView;
            if (statusView != null && statusView.isAttachedToWindow()) {
                statusView.setText(cloudBridgeStatus);
                statusView.setTextColor(Color.parseColor(cloudBridgeReady ? "#10b981" : "#f59e0b"));
            }
        });
    }

    public void setActiveActivity(Activity activity) {
        this.activeActivityRef = new java.lang.ref.WeakReference<>(activity);
    }

    public Activity getActiveActivity() {
        return activeActivityRef != null ? activeActivityRef.get() : null;
    }

    public void removeListener(RemoteCommandListener listener) {
        if (this.currentListener == listener) {
            this.currentListener = null;
        }
    }

    public synchronized void recordClientHeartbeat(String clientId) {
        if (clientId == null || clientId.trim().isEmpty()) {
            clientId = "default_client";
        }
        boolean wasEmpty = activeClients.isEmpty();
        activeClients.put(clientId, System.currentTimeMillis());
        if (wasEmpty) {
            isClientConnected = true;
            mainHandler.post(() -> {
                if (currentListener != null) {
                    currentListener.onClientConnected();
                }
            });
        }
    }

    public synchronized void removeClient(String clientId) {
        if (clientId == null) return;
        activeClients.remove(clientId);
        if (activeClients.isEmpty() && isClientConnected) {
            isClientConnected = false;
            mainHandler.post(() -> {
                if (currentListener != null) {
                    currentListener.onClientDisconnected();
                }
            });
        }
    }

    public synchronized void checkActiveClientsTimeout() {
        if (activeClients.isEmpty()) return;
        long now = System.currentTimeMillis();
        boolean removed = false;
        java.util.Iterator<java.util.Map.Entry<String, Long>> it = activeClients.entrySet().iterator();
        while (it.hasNext()) {
            java.util.Map.Entry<String, Long> entry = it.next();
            if (now - entry.getValue() > CLIENT_TIMEOUT_MS) {
                it.remove();
                removed = true;
            }
        }

        if (removed && activeClients.isEmpty() && isClientConnected) {
            isClientConnected = false;
            Log.d(TAG, "All remote clients disconnected (heartbeat timeout).");
            mainHandler.post(() -> {
                if (currentListener != null) {
                    currentListener.onClientDisconnected();
                }
            });
        }
    }

    public int getConnectedClientsCount() {
        return activeClients.size();
    }

    public boolean isClientConnected() {
        return !activeClients.isEmpty() || isClientConnected;
    }

    public void setClientConnected(boolean connected) {
        this.isClientConnected = connected;
    }

    public void notifyClientConnected() {
        recordClientHeartbeat("default_client");
    }

    public static Bitmap generateLocalQrBitmap(String content, int size) throws Exception {
        QRCodeWriter writer = new QRCodeWriter();
        Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
        hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
        hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M);
        hints.put(EncodeHintType.MARGIN, 1);

        BitMatrix bitMatrix = writer.encode(content, BarcodeFormat.QR_CODE, size, size, hints);
        int width = bitMatrix.getWidth();
        int height = bitMatrix.getHeight();
        int[] pixels = new int[width * height];
        for (int y = 0; y < height; y++) {
            int offset = y * width;
            for (int x = 0; x < width; x++) {
                pixels[offset + x] = bitMatrix.get(x, y) ? Color.BLACK : Color.WHITE;
            }
        }

        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height);
        return bitmap;
    }

    public void getOrGenerateQrBitmap(Context context, QrCallback callback) {
        String wifiIp = LocalRemoteServer.getWifiIpAddress(context);
        boolean isRealLanIp = LocalRemoteServer.isValidLanIp(wifiIp);
        String localRemoteUrl = "http://" + wifiIp + ":" + LocalRemoteServer.PORT + "/";

        if (cachedQrBitmap != null && localRemoteUrl.equals(cachedQrUrl) && isRealLanIp) {
            if (callback != null) callback.onQrLoaded(cachedQrBitmap, localRemoteUrl);
            return;
        }

        new Thread(() -> {
            // 1. Generación nativa offline ultra-rápida (ZXing - sin consumo de red ni demoras)
            try {
                Bitmap bmp = generateLocalQrBitmap(localRemoteUrl, 512);
                if (bmp != null) {
                    if (isRealLanIp) {
                        cachedQrBitmap = bmp;
                        cachedQrUrl = localRemoteUrl;
                    }
                    if (callback != null) {
                        mainHandler.post(() -> callback.onQrLoaded(bmp, localRemoteUrl));
                    }
                    return;
                }
            } catch (Exception e) {
                Log.w(TAG, "ZXing offline QR generation failed, falling back to HTTP: " + e.getMessage());
            }

            // 2. Fallback por red solo si ZXing fallara (como salvaguarda)
            try {
                String qrApiUrl = "https://api.qrserver.com/v1/create-qr-code/?size=260x260&margin=8&data=" + URLEncoder.encode(localRemoteUrl, "UTF-8");
                HttpURLConnection conn = (HttpURLConnection) new URL(qrApiUrl).openConnection();
                conn.setConnectTimeout(4000);
                conn.setReadTimeout(4000);
                conn.connect();
                InputStream is = conn.getInputStream();
                Bitmap bmp = BitmapFactory.decodeStream(is);
                if (bmp != null) {
                    if (isRealLanIp) {
                        cachedQrBitmap = bmp;
                        cachedQrUrl = localRemoteUrl;
                    }
                    if (callback != null) {
                        mainHandler.post(() -> callback.onQrLoaded(bmp, localRemoteUrl));
                    }
                } else {
                    if (callback != null) {
                        mainHandler.post(() -> callback.onError(new Exception("Decoded QR bitmap is null")));
                    }
                }
            } catch (Exception e) {
                Log.e(TAG, "Error generating QR: " + e.getMessage());
                if (callback != null) {
                    mainHandler.post(() -> callback.onError(e));
                }
            }
        }).start();
    }

    public void notifyNowPlaying(String channelName, int channelNumber) {
        this.lastChannelName = channelName != null ? channelName : "";
        this.lastChannelNumber = channelNumber;
        sendNowPlayingToCloud();
    }

    private void sendNowPlayingToCloud() {
        JSONObject payload = new JSONObject();
        try {
            payload.put("type", "NOW_PLAYING");
            payload.put("channelName", this.lastChannelName);
            payload.put("channelNumber", this.lastChannelNumber);
            sendCloudMessage(payload);
        } catch (Exception e) {
            Log.w(TAG, "Could not send now-playing state to remote", e);
        }
    }

    private void sendCloudMessage(JSONObject payload) {
        WebView webView = cloudBridgeWebView;
        if (webView == null || payload == null) return;
        String jsonString = JSONObject.quote(payload.toString());
        webView.post(() -> webView.evaluateJavascript(
                "if (window.sendToRemote) window.sendToRemote(JSON.parse(" + jsonString + "));",
                null));
    }

    public void dispatchDirectCommand(String action, JSONObject data) {
        notifyClientConnected();
        mainHandler.post(() -> {
            try {
                if (appContext != null) {
                    if ("VOL_UP".equals(action)) {
                        AudioManager am = (AudioManager) appContext.getSystemService(Context.AUDIO_SERVICE);
                        if (am != null) {
                            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI);
                        }
                    } else if ("VOL_DOWN".equals(action)) {
                        AudioManager am = (AudioManager) appContext.getSystemService(Context.AUDIO_SERVICE);
                        if (am != null) {
                            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI);
                        }
                    } else if ("MUTE".equals(action)) {
                        AudioManager am = (AudioManager) appContext.getSystemService(Context.AUDIO_SERVICE);
                        if (am != null) {
                            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI);
                        }
                    }
                }

                if ("CHECK_UPDATE".equals(action) || "UPDATE_APP".equals(action)) {
                    Activity act = getActiveActivity();
                    if (act != null && !act.isFinishing()) {
                        new UpdateManager(act).checkForUpdates(true);
                        return;
                    }
                }

                if (currentListener != null) {
                    currentListener.onRemoteCommand(action, data);
                }
            } catch (Exception e) {
                Log.e(TAG, "Error executing direct remote command: " + action, e);
            }
        });
    }

    public void showPairingDialog(Activity activity) {
        if (activity == null || activity.isFinishing()) return;

        String wifiIp = LocalRemoteServer.getWifiIpAddress(activity);
        String localRemoteUrl = "http://" + wifiIp + ":" + LocalRemoteServer.PORT + "/";
        AlertDialog.Builder builder = new AlertDialog.Builder(activity);
        LinearLayout layout = new LinearLayout(activity);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setGravity(Gravity.CENTER_HORIZONTAL);
        int pad = (int) (22 * activity.getResources().getDisplayMetrics().density);
        layout.setPadding(pad, pad, pad, pad);
        layout.setBackgroundColor(Color.parseColor("#0e131f"));

        // Título
        TextView tvTitle = new TextView(activity);
        tvTitle.setText("📱 Control Remoto Móvil");
        tvTitle.setTextSize(20);
        tvTitle.setTextColor(Color.WHITE);
        tvTitle.setGravity(Gravity.CENTER);
        tvTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        layout.addView(tvTitle);

        // Subtítulo
        TextView tvSub = new TextView(activity);
        tvSub.setText("Escanea el QR local o vincula con el código desde el celular");
        tvSub.setTextSize(13);
        tvSub.setTextColor(Color.parseColor("#94a3b8"));
        tvSub.setGravity(Gravity.CENTER);
        int subMargin = (int) (6 * activity.getResources().getDisplayMetrics().density);
        tvSub.setPadding(0, subMargin, 0, (int) (14 * activity.getResources().getDisplayMetrics().density));
        layout.addView(tvSub);

        // Contenedor QR
        int qrSize = (int) (210 * activity.getResources().getDisplayMetrics().density);
        LinearLayout qrBox = new LinearLayout(activity);
        qrBox.setGravity(Gravity.CENTER);
        qrBox.setBackgroundColor(Color.WHITE);
        LinearLayout.LayoutParams qrParams = new LinearLayout.LayoutParams(qrSize, qrSize);
        qrParams.bottomMargin = (int) (14 * activity.getResources().getDisplayMetrics().density);
        qrBox.setLayoutParams(qrParams);
        qrBox.setPadding(12, 12, 12, 12);

        ImageView imgQr = new ImageView(activity);
        imgQr.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT));
        ProgressBar pb = new ProgressBar(activity);
        qrBox.addView(pb);
        layout.addView(qrBox);

        // Dirección Web Local directa (Recomendada)
        TextView tvLocalUrlLabel = new TextView(activity);
        tvLocalUrlLabel.setText("Wi-Fi local (misma red, sin Internet): escanea el QR o abre:");
        tvLocalUrlLabel.setTextSize(12);
        tvLocalUrlLabel.setTextColor(Color.parseColor("#94a3b8"));
        tvLocalUrlLabel.setGravity(Gravity.CENTER);
        layout.addView(tvLocalUrlLabel);

        TextView tvLocalUrl = new TextView(activity);
        tvLocalUrl.setText(localRemoteUrl);
        tvLocalUrl.setTextSize(15);
        tvLocalUrl.setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD);
        tvLocalUrl.setTextColor(Color.parseColor("#00f0ff"));
        tvLocalUrl.setGravity(Gravity.CENTER);
        int urlMargin = (int) (4 * activity.getResources().getDisplayMetrics().density);
        tvLocalUrl.setPadding(0, urlMargin, 0, (int) (8 * activity.getResources().getDisplayMetrics().density));
        layout.addView(tvLocalUrl);

        // Enlace corto y PIN para emparejamiento por Internet
        TextView tvCloudLabel = new TextView(activity);
        tvCloudLabel.setText("Desde cualquier red (requiere Internet): tvv.lat/remote");
        tvCloudLabel.setTextSize(13);
        tvCloudLabel.setTextColor(Color.parseColor("#cbd5e1"));
        tvCloudLabel.setGravity(Gravity.CENTER);
        tvCloudLabel.setPadding(0, 0, 0, (int) (4 * activity.getResources().getDisplayMetrics().density));
        layout.addView(tvCloudLabel);

        TextView tvPin = new TextView(activity);
        tvPin.setText("Código de vinculación: " + pin);
        tvPin.setTextSize(22);
        tvPin.setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD);
        tvPin.setTextColor(Color.parseColor("#00f0ff"));
        tvPin.setGravity(Gravity.CENTER);
        tvPin.setPadding(0, 0, 0, (int) (10 * activity.getResources().getDisplayMetrics().density));
        layout.addView(tvPin);

        // Estado
        TextView tvStatus = new TextView(activity);
        tvStatus.setText(cloudBridgeStatus);
        tvStatus.setTextColor(Color.parseColor(cloudBridgeReady ? "#10b981" : "#f59e0b"));
        tvStatus.setTextSize(12);
        tvStatus.setGravity(Gravity.CENTER);
        tvStatus.setPadding(0, 0, 0, (int) (16 * activity.getResources().getDisplayMetrics().density));
        layout.addView(tvStatus);
        cloudBridgeStatusView = tvStatus;

        // Botón Cerrar
        Button btnClose = new Button(activity);
        btnClose.setText("Cerrar");
        btnClose.setBackgroundColor(Color.parseColor("#1e293b"));
        btnClose.setTextColor(Color.WHITE);
        layout.addView(btnClose);

        builder.setView(layout);
        AlertDialog dialog = builder.create();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        }

        btnClose.setOnClickListener(v -> dialog.dismiss());
        dialog.setOnDismissListener(ignored -> {
            if (cloudBridgeStatusView == tvStatus) cloudBridgeStatusView = null;
        });
        dialog.show();

        // Generar o usar QR en cache apuntando al servidor local Wi-Fi
        getOrGenerateQrBitmap(activity, new QrCallback() {
            @Override
            public void onQrLoaded(Bitmap bmp, String localUrl) {
                activity.runOnUiThread(() -> {
                    qrBox.removeView(pb);
                    imgQr.setImageBitmap(bmp);
                    qrBox.addView(imgQr);
                });
            }

            @Override
            public void onError(Exception e) {
                Log.e(TAG, "Error loading QR", e);
            }
        });
    }
}
