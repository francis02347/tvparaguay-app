package com.tvpy.app;

import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import android.os.Handler;
import android.os.Looper;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.Executors;
import com.google.android.gms.ads.MobileAds;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.widget.Button;
import androidx.recyclerview.widget.LinearLayoutManager;

public class MainActivity extends AppCompatActivity {

    private RecyclerView recyclerView;
    private ChannelAdapter adapter;
    private EventAdapter eventAdapter;
    private List<LiveEvent> liveEventsList = new ArrayList<>();
    private boolean showingLiveEvents = false;
    private List<Channel> allChannels;
    private List<Channel> filteredChannels = new ArrayList<>();
    private EditText searchBar;
    private TextView tvNoResults;
    private View layoutTutorial;
    private TextView tvM3uBadge;
    private LinearLayout filterChipsContainer; // Fila única de chips de filtro
    private LinearLayout alphaBar;
    private TextView       tvAlphaPopup;
    private View           deleteBar;
    private TextView       tvDeleteCount;

    private final List<Character> alphaLetters = new ArrayList<>();

    private String activeCountry = "Todos";
    private boolean showingFavorites = false;
    private String activeGenre = "";
    private android.animation.AnimatorSet tutorialAnimatorSet;

    private static final String ALL    = "Todos";
    private static final String EVENTS = "⚽ Deportes del Día";
    private static final String FAVS   = "❤️";
    private String activeSport = "Todos";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        EpgManager.fetchEpgAsync(this);
        SignalPreferenceManager.clearSignalPreference(this, "ESPN (Argentina)");

        recyclerView  = findViewById(R.id.recyclerView);
        searchBar     = findViewById(R.id.searchBar);
        // Inicializar servicio de Control Remoto Móvil
        RemoteControlManager.getInstance().init(this);
        Button btnRemoteControl = findViewById(R.id.btnRemoteControl);
        if (btnRemoteControl != null) {
            btnRemoteControl.setOnClickListener(v -> RemoteControlManager.getInstance().showPairingDialog(this));
        }

        tvNoResults   = findViewById(R.id.tvNoResults);
        layoutTutorial = findViewById(R.id.layoutTutorial);
        tvM3uBadge    = findViewById(R.id.tvM3uBadge);
        filterChipsContainer = findViewById(R.id.filterChipsContainer);
        alphaBar      = findViewById(R.id.alphaBar);
        tvAlphaPopup  = findViewById(R.id.tvAlphaPopup);
        deleteBar     = findViewById(R.id.deleteBar);
        tvDeleteCount = findViewById(R.id.tvDeleteCount);

        int spanCount = isAndroidTV() ? 3 : 1;
        recyclerView.setLayoutManager(new GridLayoutManager(this, spanCount));

        adapter = new ChannelAdapter(new ArrayList<>(), channel -> {
            int index = filteredChannels.indexOf(channel);
            if (index < 0) index = 0;
            ChannelSession.set(filteredChannels, index);
            startActivity(new Intent(this, PlayerActivity.class));
        });
        eventAdapter = new EventAdapter(new ArrayList<>(), this::showEventLinksDialog);
        recyclerView.setAdapter(adapter);

        View btnImportM3u = findViewById(R.id.btnImportM3u);
        if (btnImportM3u != null) {
            btnImportM3u.setOnClickListener(v ->
                startActivity(new Intent(this, ImportM3uActivity.class)));
            btnImportM3u.setOnFocusChangeListener((v, hasFocus) -> {
                if (hasFocus) {
                    v.animate().scaleX(1.05f).scaleY(1.05f).setDuration(150).start();
                } else {
                    v.animate().scaleX(1.0f).scaleY(1.0f).setDuration(150).start();
                }
            });
        }

        View btnCheckUpdate = findViewById(R.id.btnCheckUpdate);
        if (BuildConfig.IS_PLAY_STORE) {
            if (btnCheckUpdate != null) btnCheckUpdate.setVisibility(View.GONE);
        } else {
            if (btnCheckUpdate != null) {
                btnCheckUpdate.setOnClickListener(v -> new UpdateManager(this).checkForUpdates(true));
                btnCheckUpdate.setOnFocusChangeListener((v, hasFocus) -> {
                    if (hasFocus) {
                        v.animate().scaleX(1.05f).scaleY(1.05f).setDuration(150).start();
                    } else {
                        v.animate().scaleX(1.0f).scaleY(1.0f).setDuration(150).start();
                    }
                });
            }
        }

        // ─── Verificar actualizaciones OTA ──
        new UpdateManager(this).checkForUpdates();

        // ── Modo selección / eliminación ──────────────────────────────
        adapter.setSelectionListener(count -> {
            if (count == 0) {
                deleteBar.setVisibility(View.GONE);
            } else {
                deleteBar.setVisibility(View.VISIBLE);
                tvDeleteCount.setText(count + (count == 1 ? " seleccionado" : " seleccionados"));
            }
        });

        findViewById(R.id.btnCancelDelete).setOnClickListener(v -> {
            adapter.clearSelection();
            deleteBar.setVisibility(View.GONE);
        });

        findViewById(R.id.btnConfirmDelete).setOnClickListener(v -> confirmDelete());

        searchBar.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) { 
                if (showingLiveEvents) {
                    applyEventsFilter();
                } else {
                    applyFilter(); 
                }
            }
        });

        if (BuildConfig.IS_PLAY_STORE) {
            MobileAds.initialize(this, status -> {});
        }

        checkNotificationPermission();
    }

    private void checkNotificationPermission() {
        if (BuildConfig.IS_PLAY_STORE) return; // No se requiere permiso de notificación en Play Store ya que no hay segundo plano
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            if (androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                
                final android.content.SharedPreferences prefs = getSharedPreferences("app_prefs", MODE_PRIVATE);
                boolean shown = prefs.getBoolean("has_shown_notification_explanation", false);
                
                if (!shown) {
                    new android.app.AlertDialog.Builder(this)
                        .setTitle("Reproducción en Segundo Plano")
                        .setMessage("Para poder escuchar el audio de los canales con la pantalla apagada o en segundo plano, la aplicación necesita permiso para mostrar una notificación persistente con los controles de reproducción.\n\n¿Deseas activar las notificaciones?")
                        .setPositiveButton("Continuar", (d, w) -> {
                            prefs.edit().putBoolean("has_shown_notification_explanation", true).apply();
                            androidx.core.app.ActivityCompat.requestPermissions(
                                    MainActivity.this,
                                    new String[]{android.Manifest.permission.POST_NOTIFICATIONS},
                                    101
                            );
                        })
                        .setNegativeButton("Ahora no", (d, w) -> {
                            prefs.edit().putBoolean("has_shown_notification_explanation", true).apply();
                        })
                        .setCancelable(false)
                        .show();
                }
            }
        }
    }

    // ─── Eliminar canales seleccionados ──────────────────────────────────────

    private void confirmDelete() {
        int count = adapter.getSelectedCount();
        if (count == 0) return;

        new AlertDialog.Builder(this)
            .setTitle("Eliminar canales")
            .setMessage("¿Eliminás " + count + (count == 1 ? " canal?" : " canales?")
                + "\nEsta acción no se puede deshacer.")
            .setPositiveButton("Eliminar", (d, w) -> {
                java.util.Set<String> toDelete = adapter.getSelectedUrls();

                // Solo se pueden eliminar canales M3U (los hardcodeados no están en el store)
                List<Channel> m3u = ChannelStore.loadM3uChannels(this);
                m3u.removeIf(ch -> toDelete.contains(ch.getUrl()));
                ChannelStore.saveM3uChannels(this, m3u);

                adapter.clearSelection();
                deleteBar.setVisibility(View.GONE);
                loadAllChannels();
                buildFilterChips();
                applyFilter();
            })
            .setNegativeButton("Cancelar", null)
            .show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        RemoteControlManager.getInstance().ensureCloudBridge(this);
        RemoteControlManager.getInstance().setActiveActivity(this);
        RemoteControlManager.getInstance().setListener(new RemoteControlManager.RemoteCommandListener() {
            @Override
            public void onRemoteCommand(String action, org.json.JSONObject data) {
                handleRemoteCommand(action, data);
            }
            @Override public void onClientConnected() {}
            @Override public void onClientDisconnected() {}
        });

        if (adapter != null) { adapter.clearSelection(); deleteBar.setVisibility(View.GONE); }
        loadAllChannels();
        buildFilterChips();
        if (showingLiveEvents) {
            loadLiveEvents();
        } else {
            applyFilter();
        }
        checkRemoteChannels();
    }

    private void checkRemoteChannels() {
        if (BuildConfig.IS_PLAY_STORE) return;
        if (PlayerActivity.isPlayerActive) return;

        Executors.newSingleThreadExecutor().execute(() -> {
            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_LOWEST);
                if (PlayerActivity.isPlayerActive) return;
                URL url = new URL("https://raw.githubusercontent.com/francis02347/tvparaguay-app/refs/heads/main/app/src/website/assets/default_channels.m3u?t=" + System.currentTimeMillis());
                HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(15000);
                conn.setRequestProperty("User-Agent", "Mozilla/5.0");
                conn.setRequestProperty("Cache-Control", "no-cache");
                conn.setRequestProperty("Pragma", "no-cache");
                
                if (conn.getResponseCode() == HttpURLConnection.HTTP_OK) {
                    BufferedReader reader = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = reader.readLine()) != null) {
                        sb.append(line).append("\n");
                    }
                    reader.close();

                    String newM3u = sb.toString();
                    if (!newM3u.isEmpty() && newM3u.startsWith("#EXTM3U")) {
                        java.io.File cacheFile = new java.io.File(getFilesDir(), "default_channels_cached.m3u");
                        boolean isDifferent = true;
                        if (cacheFile.exists()) {
                            StringBuilder cacheSb = new StringBuilder();
                            BufferedReader cacheReader = new BufferedReader(new java.io.FileReader(cacheFile));
                            while ((line = cacheReader.readLine()) != null) {
                                cacheSb.append(line).append("\n");
                            }
                            cacheReader.close();
                            if (cacheSb.toString().equals(newM3u)) {
                                isDifferent = false;
                            }
                        }

                        if (isDifferent) {
                            java.io.File tempFile = new java.io.File(getFilesDir(), "default_channels_cached.m3u.tmp");
                            java.io.FileWriter writer = new java.io.FileWriter(tempFile);
                            writer.write(newM3u);
                            writer.close();

                            if (tempFile.exists() && tempFile.length() > 0) {
                                if (cacheFile.exists()) {
                                    cacheFile.delete();
                                }
                                tempFile.renameTo(cacheFile);
                            }

                            new Handler(Looper.getMainLooper()).post(() -> {
                                loadAllChannels();
                                buildFilterChips();
                                applyFilter();
                            });
                        }
                    }
                }
            } catch (Exception e) {
                e.printStackTrace();
            }
        });
    }

    private void loadAllChannels() {
        allChannels = new ArrayList<>();
        allChannels.addAll(ChannelData.getChannels(this));
        List<Channel> m3u = ChannelStore.loadM3uChannels(this);
        allChannels.addAll(m3u);

        // Eliminar duplicados de calidad (ej: "GO TV" y "GO TV (1080p)" → queda el mejor)
        allChannels = ChannelDeduplicator.deduplicate(allChannels);

        // Ordenar con prioridad al orden de la versión web (1 a 150), y custom M3U al final
        allChannels.sort((a, b) -> {
            int orderA = RecommendedChannels.getOrderIndex(a.getName());
            int orderB = RecommendedChannels.getOrderIndex(b.getName());
            if (orderA != orderB) {
                return Integer.compare(orderA, orderB);
            }
            return a.getName().compareToIgnoreCase(b.getName());
        });

        if (!m3u.isEmpty()) {
            tvM3uBadge.setVisibility(View.VISIBLE);
            tvM3uBadge.setText(m3u.size() + " M3U");
        } else {
            tvM3uBadge.setVisibility(View.GONE);
        }
    }

    // ─── Chips fila 1: Todos | ❤️ | géneros | países ──────────────────────────

    private void buildFilterChips() {
        filterChipsContainer.removeAllViews();

        if (showingLiveEvents) {
            // Chip: Volver a Canales de TV
            addFilterChip("📺 Canales de TV", false, v -> {
                showingLiveEvents = false;
                buildFilterChips();
                applyFilter();
            });

            // Chip: Todos los deportes
            String allLabel = liveEventsList.isEmpty() ? "🏆 Todos" : "🏆 Todos (" + liveEventsList.size() + ")";
            addFilterChip(allLabel, "Todos".equals(activeSport), v -> {
                activeSport = "Todos";
                buildFilterChips();
                applyEventsFilter();
            });

            // Extraer lista única de deportes disponibles
            Set<String> sportsSet = new LinkedHashSet<>();
            for (LiveEvent ev : liveEventsList) {
                if (ev.getSport() != null && !ev.getSport().isEmpty()) {
                    sportsSet.add(ev.getSport());
                }
            }

            for (String sport : sportsSet) {
                int count = 0;
                for (LiveEvent ev : liveEventsList) {
                    if (sport.equalsIgnoreCase(ev.getSport())) count++;
                }
                String emoji = getSportEmoji(sport);
                String label = emoji + " " + sport + " (" + count + ")";
                boolean isSelected = sport.equalsIgnoreCase(activeSport);
                addFilterChip(label, isSelected, v -> {
                    activeSport = sport;
                    buildFilterChips();
                    applyEventsFilter();
                });
            }

            // Chip: Actualizar deportes
            addFilterChip("🔄 Actualizar", false, v -> loadLiveEvents());
            return;
        }

        // 1. Chip "Todos"
        boolean isTodosSelected = !showingLiveEvents && !showingFavorites && ALL.equals(activeCountry) && activeGenre.isEmpty();
        addFilterChip(ALL, isTodosSelected, v -> {
            showingLiveEvents = false;
            showingFavorites = false;
            activeCountry = ALL;
            activeGenre = "";
            buildFilterChips();
            applyFilter();
        });

        // 2. Chip "⚽ Deportes del Día"
        String eventsChipLabel = liveEventsList.isEmpty() ? EVENTS : "⚽ Deportes (" + liveEventsList.size() + ")";
        addFilterChip(eventsChipLabel, false, v -> {
            showingLiveEvents = true;
            activeSport = "Todos";
            buildFilterChips();
            loadLiveEvents();
        });

        // 3. Chip "❤️" (Favoritos)
        addFilterChip(FAVS, !showingLiveEvents && showingFavorites, v -> {
            showingLiveEvents = false;
            showingFavorites = true;
            activeCountry = ALL;
            activeGenre = "";
            buildFilterChips();
            applyFilter();
        });

        // 4. Chips de Géneros
        Set<String> genres = new LinkedHashSet<>();
        for (Channel ch : allChannels) {
            if (ch.getCategory() != null && !ch.getCategory().isEmpty()) {
                genres.add(ch.getCategory());
            }
        }
        for (String genre : genres) {
            boolean isGenreSelected = !showingLiveEvents && !showingFavorites && ALL.equals(activeCountry) && genre.equals(activeGenre);
            addFilterChip(genre, isGenreSelected, v -> {
                showingLiveEvents = false;
                showingFavorites = false;
                activeCountry = ALL;
                activeGenre = genre;
                buildFilterChips();
                applyFilter();
            });
        }

        // 5. Chips de Países
        Set<String> countries = new LinkedHashSet<>();
        for (Channel ch : allChannels) {
            if (ch.getCountry() != null && !ch.getCountry().isEmpty()) {
                countries.add(ch.getCountry());
            }
        }
        for (String co : countries) {
            boolean isCountrySelected = !showingLiveEvents && !showingFavorites && co.equals(activeCountry) && activeGenre.isEmpty();
            addFilterChip(co, isCountrySelected, v -> {
                showingLiveEvents = false;
                showingFavorites = false;
                activeCountry = co;
                activeGenre = "";
                buildFilterChips();
                applyFilter();
            });
        }
    }

    private void addFilterChip(String label, boolean selected, View.OnClickListener clickListener) {
        TextView chip = new TextView(this);
        chip.setText(label);
        chip.setTextColor(0xFFFFFFFF);
        chip.setTextSize(12f);
        chip.setTypeface(null, selected ? Typeface.BOLD : Typeface.NORMAL);
        chip.setBackground(getDrawable(R.drawable.chip_filter));
        chip.setSelected(selected);
        chip.setGravity(Gravity.CENTER);
        chip.setAlpha(selected ? 1f : 0.55f);

        int ph = dp(12), pv = dp(7);
        chip.setPadding(ph, pv, ph, pv);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(dp(5));
        chip.setLayoutParams(lp);

        chip.setFocusable(true);
        chip.setClickable(true);
        chip.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) {
                v.animate().scaleX(1.1f).scaleY(1.1f).setDuration(150).start();
                v.setAlpha(1.0f);
            } else {
                v.animate().scaleX(1.0f).scaleY(1.0f).setDuration(150).start();
                v.setAlpha(selected ? 1.0f : 0.55f);
            }
        });

        chip.setOnClickListener(clickListener);

        filterChipsContainer.addView(chip);
    }

    private int dp(int dp) {
        return Math.round(dp * getResources().getDisplayMetrics().density);
    }

    // ─── Filtrado ─────────────────────────────────────────────────────────────

    private void applyFilter() {
        if (showingLiveEvents) {
            applyEventsFilter();
            return;
        }

        if (recyclerView.getAdapter() != adapter) {
            recyclerView.setAdapter(adapter);
        }
        if (alphaBar != null) alphaBar.setVisibility(View.VISIBLE);

        if (allChannels == null) return;
        String q = searchBar.getText().toString().toLowerCase().trim();
        Set<String> favUrls = FavoriteStore.loadFavorites(this);

        filteredChannels = new ArrayList<>();
        for (Channel ch : allChannels) {
            boolean matchSearch  = ch.getName().toLowerCase().contains(q)
                                 || ch.getCategory().toLowerCase().contains(q);
            boolean matchFav     = !showingFavorites || favUrls.contains(ch.getUrl());
            boolean matchCountry = showingFavorites
                                 || ALL.equals(activeCountry)
                                 || activeCountry.equals(ch.getCountry());
            boolean matchGenre   = activeGenre.isEmpty()
                                 || activeGenre.equals(ch.getCategory());

            if (matchSearch && matchFav && matchCountry && matchGenre) filteredChannels.add(ch);
        }

        adapter.updateChannels(filteredChannels, favUrls);
        
        if (allChannels.isEmpty()) {
            if (layoutTutorial != null) {
                layoutTutorial.setVisibility(View.VISIBLE);
                startTutorialArrowBouncing();
            }
            recyclerView.setVisibility(View.GONE);
            tvNoResults.setVisibility(View.GONE);
        } else {
            if (layoutTutorial != null) {
                layoutTutorial.setVisibility(View.GONE);
            }
            if (tutorialAnimatorSet != null) {
                tutorialAnimatorSet.cancel();
                tutorialAnimatorSet = null;
            }
            boolean empty = filteredChannels.isEmpty();
            tvNoResults.setVisibility(empty ? View.VISIBLE : View.GONE);
            recyclerView.setVisibility(empty ? View.GONE : View.VISIBLE);
            if (empty) tvNoResults.setText(showingFavorites
                ? "❤️ Todavía no tenés canales favoritos"
                : "😕 No se encontraron canales");
        }

        buildAlphaBar();
    }

    private void startTutorialArrowBouncing() {
        final View arrowView = findViewById(R.id.ivTutorialArrow);
        if (arrowView == null) return;
        
        arrowView.clearAnimation();
        if (tutorialAnimatorSet != null) {
            tutorialAnimatorSet.cancel();
            tutorialAnimatorSet = null;
        }
        
        // Restaurar estado inicial por seguridad antes de animar
        arrowView.setScaleY(1.0f);
        arrowView.setAlpha(1.0f);
        arrowView.setTranslationY(0f);
        
        arrowView.post(new Runnable() {
            @Override
            public void run() {
                if (arrowView.getWidth() == 0 || arrowView.getHeight() == 0) return;
                
                arrowView.setPivotX(arrowView.getWidth() / 2f);
                arrowView.setPivotY(arrowView.getHeight()); // Pivote en la base de la flecha
                
                // 1. Fase de crecimiento hacia arriba (escala Y de 0 a 1) y aparición (alpha de 0 a 1)
                android.animation.ObjectAnimator scaleY = android.animation.ObjectAnimator.ofFloat(
                    arrowView, "scaleY", 0f, 1f
                );
                android.animation.ObjectAnimator fadeIn = android.animation.ObjectAnimator.ofFloat(
                    arrowView, "alpha", 0f, 1f
                );
                
                android.animation.AnimatorSet showSet = new android.animation.AnimatorSet();
                showSet.playTogether(scaleY, fadeIn);
                showSet.setDuration(900);
                showSet.setInterpolator(new android.view.animation.DecelerateInterpolator());
                
                // 2. Fase de ocultación rápida (alpha de 1 a 0)
                android.animation.ObjectAnimator fadeOut = android.animation.ObjectAnimator.ofFloat(
                    arrowView, "alpha", 1f, 0f
                );
                fadeOut.setDuration(350);
                fadeOut.setStartDelay(450); // Mantener visible por 450ms antes de reiniciar
                
                tutorialAnimatorSet = new android.animation.AnimatorSet();
                tutorialAnimatorSet.playSequentially(showSet, fadeOut);
                
                tutorialAnimatorSet.addListener(new android.animation.AnimatorListenerAdapter() {
                    private boolean isCancelled = false;
                    
                    @Override
                    public void onAnimationCancel(android.animation.Animator animation) {
                        isCancelled = true;
                    }
                    
                    @Override
                    public void onAnimationEnd(android.animation.Animator animation) {
                        if (!isCancelled && arrowView.getVisibility() == View.VISIBLE) {
                            tutorialAnimatorSet.start();
                        }
                    }
                });
                
                tutorialAnimatorSet.start();
            }
        });
    }

    // ─── Barra alfabética (puntitos + popup flotante) ────────────────────────

    private void buildAlphaBar() {
        alphaBar.removeAllViews();
        alphaLetters.clear();

        if (isAndroidTV() || !searchBar.getText().toString().isEmpty() || filteredChannels.isEmpty()) {
            alphaBar.setVisibility(View.GONE);
            tvAlphaPopup.setVisibility(View.GONE);
            return;
        }

        TreeSet<Character> lettersSet = new TreeSet<>();
        for (Channel ch : filteredChannels) {
            String name = ch.getName().trim();
            if (!name.isEmpty()) {
                char first = Character.toUpperCase(name.charAt(0));
                if (Character.isLetter(first)) lettersSet.add(first);
            }
        }

        if (lettersSet.isEmpty()) { alphaBar.setVisibility(View.GONE); return; }

        alphaBar.setVisibility(View.VISIBLE);
        alphaLetters.addAll(lettersSet);

        // Dibujar un puntito por cada letra — pequeños, equiespaciados
        for (int i = 0; i < alphaLetters.size(); i++) {
            TextView dot = new TextView(this);
            dot.setText("•");
            dot.setTextColor(0x66FFFFFF);   // blanco semitransparente
            dot.setTextSize(TypedValue.COMPLEX_UNIT_SP, 7f);
            dot.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
            dot.setLayoutParams(lp);
            alphaBar.addView(dot);
        }

        alphaBar.setOnTouchListener((v, event) -> {
            int action = event.getAction();
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
                int barH = alphaBar.getHeight();
                if (barH <= 0 || alphaLetters.isEmpty()) return true;
                float ratio = Math.max(0f, Math.min(0.9999f, event.getY() / barH));
                int idx = (int) (ratio * alphaLetters.size());
                char letter = alphaLetters.get(idx);

                // Resaltar el puntito activo
                for (int i = 0; i < alphaBar.getChildCount(); i++) {
                    View child = alphaBar.getChildAt(i);
                    if (child instanceof TextView) {
                        ((TextView) child).setTextColor(i == idx ? 0xFFFFFFFF : 0x66FFFFFF);
                        ((TextView) child).setTextSize(TypedValue.COMPLEX_UNIT_SP, i == idx ? 10f : 7f);
                    }
                }

                // Mostrar letra flotante centrada
                tvAlphaPopup.setText(String.valueOf(letter));
                tvAlphaPopup.setVisibility(View.VISIBLE);

                scrollToLetter(letter);
                return true;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                // Restablecer puntitos y ocultar popup
                for (int i = 0; i < alphaBar.getChildCount(); i++) {
                    View child = alphaBar.getChildAt(i);
                    if (child instanceof TextView) {
                        ((TextView) child).setTextColor(0x66FFFFFF);
                        ((TextView) child).setTextSize(TypedValue.COMPLEX_UNIT_SP, 7f);
                    }
                }
                tvAlphaPopup.setVisibility(View.GONE);
            }
            return true;
        });
    }

    private void scrollToLetter(char letter) {
        for (int i = 0; i < filteredChannels.size(); i++) {
            String name = filteredChannels.get(i).getName().trim();
            if (!name.isEmpty() && Character.toUpperCase(name.charAt(0)) == letter) {
                ((GridLayoutManager) recyclerView.getLayoutManager())
                    .scrollToPositionWithOffset(i, 0);
                return;
            }
        }
    }

    private boolean isAndroidTV() {
        android.app.UiModeManager uiModeManager = (android.app.UiModeManager) getSystemService(UI_MODE_SERVICE);
        return uiModeManager != null && uiModeManager.getCurrentModeType() == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION;
    }

    // ─── Deportes y Partidos del Día (Multi-Deportes) ────────────────────────

    private void loadLiveEvents() {
        if (!showingLiveEvents) return;
        if (recyclerView.getAdapter() != eventAdapter) {
            recyclerView.setAdapter(eventAdapter);
        }
        if (alphaBar != null) alphaBar.setVisibility(View.GONE);
        if (layoutTutorial != null) layoutTutorial.setVisibility(View.GONE);

        if (liveEventsList.isEmpty()) {
            tvNoResults.setVisibility(View.VISIBLE);
            tvNoResults.setText("Cargando eventos deportivos del día...");
            recyclerView.setVisibility(View.GONE);
        }

        LiveTvService.getAllUpcoming(new LiveTvService.Callback<List<LiveEvent>>() {
            @Override
            public void onSuccess(List<LiveEvent> result) {
                if (!showingLiveEvents) return;
                tvNoResults.setOnClickListener(null);
                liveEventsList = result;
                buildFilterChips();
                applyEventsFilter();
            }

            @Override
            public void onError(Exception e) {
                if (!showingLiveEvents) return;
                if (liveEventsList.isEmpty()) {
                    tvNoResults.setVisibility(View.VISIBLE);
                    tvNoResults.setText("No se pudieron cargar los eventos del día.\nToca aquí para reintentar.");
                    tvNoResults.setOnClickListener(v -> {
                        tvNoResults.setText("Reintentando conectar...");
                        loadLiveEvents();
                    });
                    recyclerView.setVisibility(View.GONE);
                }
            }
        });
    }

    private void applyEventsFilter() {
        if (!showingLiveEvents) return;
        if (recyclerView.getAdapter() != eventAdapter) {
            recyclerView.setAdapter(eventAdapter);
        }
        if (alphaBar != null) alphaBar.setVisibility(View.GONE);
        if (layoutTutorial != null) layoutTutorial.setVisibility(View.GONE);

        String q = searchBar.getText().toString().toLowerCase().trim();
        List<LiveEvent> filtered = new ArrayList<>();
        for (LiveEvent ev : liveEventsList) {
            boolean matchSport = "Todos".equals(activeSport) || ev.getSport().equalsIgnoreCase(activeSport);
            boolean matchQuery = q.isEmpty()
                    || ev.getTitle().toLowerCase().contains(q)
                    || ev.getTournament().toLowerCase().contains(q)
                    || ev.getSport().toLowerCase().contains(q);
            if (matchSport && matchQuery) {
                filtered.add(ev);
            }
        }

        eventAdapter.updateEvents(filtered);
        if (filtered.isEmpty()) {
            tvNoResults.setVisibility(View.VISIBLE);
            tvNoResults.setText("No hay eventos disponibles para este deporte en este momento.");
            recyclerView.setVisibility(View.GONE);
        } else {
            tvNoResults.setVisibility(View.GONE);
            recyclerView.setVisibility(View.VISIBLE);
        }
    }

    private String getSportEmoji(String sport) {
        if (sport == null) return "🏆";
        String s = sport.toLowerCase();
        if (s.contains("fútbol") || s.contains("futbol")) return "⚽";
        if (s.contains("baloncesto") || s.contains("basket")) return "🏀";
        if (s.contains("tenis") || s.contains("tennis")) return "🎾";
        if (s.contains("hockey")) return "🏒";
        if (s.contains("combate") || s.contains("box") || s.contains("mma") || s.contains("judo")) return "🥊";
        if (s.contains("motor") || s.contains("f1")) return "🏎️";
        if (s.contains("voleibol")) return "🏐";
        if (s.contains("balonmano")) return "🤾";
        if (s.contains("béisbol") || s.contains("beisbol")) return "⚾";
        if (s.contains("críquet") || s.contains("cricket")) return "🏏";
        return "🏆";
    }

    private void showEventLinksDialog(LiveEvent event) {
        View dialogView = getLayoutInflater().inflate(R.layout.dialog_event_links, null);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setView(dialogView)
                .create();

        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        }

        TextView tvTitle = dialogView.findViewById(R.id.tvDialogTitle);
        TextView tvSubtitle = dialogView.findViewById(R.id.tvDialogSubtitle);
        View loadingView = dialogView.findViewById(R.id.layoutDialogLoading);
        TextView tvNoLinks = dialogView.findViewById(R.id.tvDialogNoLinks);
        RecyclerView rvLinks = dialogView.findViewById(R.id.rvDialogLinks);
        Button btnClose = dialogView.findViewById(R.id.btnDialogClose);

        tvTitle.setText(event.getTitle());
        String sub = (event.getTournament().isEmpty() ? "Fútbol" : event.getTournament())
                + (!event.getTime().isEmpty() ? " • " + event.getTime() : "");
        tvSubtitle.setText(sub);

        btnClose.setOnClickListener(v -> dialog.dismiss());
        rvLinks.setLayoutManager(new LinearLayoutManager(this));

        LiveTvService.getEventLinks(event.getEventUrl(), new LiveTvService.Callback<List<LiveEventLink>>() {
            @Override
            public void onSuccess(List<LiveEventLink> links) {
                if (isFinishing() || isDestroyed()) return;
                loadingView.setVisibility(View.GONE);
                if (links.isEmpty()) {
                    tvNoLinks.setVisibility(View.VISIBLE);
                } else {
                    rvLinks.setVisibility(View.VISIBLE);
                    rvLinks.setAdapter(new EventLinkAdapter(links, link -> {
                        dialog.dismiss();
                        playEventLink(event, link);
                    }));
                }
            }

            @Override
            public void onError(Exception e) {
                if (isFinishing() || isDestroyed()) return;
                loadingView.setVisibility(View.GONE);
                tvNoLinks.setVisibility(View.VISIBLE);
                tvNoLinks.setText("No se pudieron obtener las señales de transmisión.\nIntenta nuevamente más tarde.");
            }
        });

        dialog.show();
    }

    private void playEventLink(LiveEvent event, LiveEventLink link) {
        if ("AceStream".equals(link.getPlayerType())) {
            String rawUrl = link.getUrl();
            String hash = "";
            int cIdx = rawUrl.indexOf("c=");
            if (cIdx != -1) {
                int end = rawUrl.indexOf("&", cIdx);
                hash = end != -1 ? rawUrl.substring(cIdx + 2, end) : rawUrl.substring(cIdx + 2);
            }
            if (!hash.isEmpty()) {
                String acestreamUri = "acestream://" + hash;
                Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(acestreamUri));
                try {
                    startActivity(intent);
                    return;
                } catch (Exception ignored) {
                    // Si no tiene AceStream instalado en el dispositivo, abrir en WebPlayer
                }
            }
        }

        Intent intent = new Intent(this, WebPlayerActivity.class);
        intent.putExtra(WebPlayerActivity.EXTRA_URL, link.getUrl());
        intent.putExtra(WebPlayerActivity.EXTRA_TITLE, event.getTitle());
        intent.putExtra(WebPlayerActivity.EXTRA_SUBTITLE, link.getDisplayLanguage() + (!link.getBitrate().isEmpty() ? " • " + link.getBitrate() : ""));
        startActivity(intent);
    }

    private void handleRemoteCommand(String action, org.json.JSONObject data) {
        if (action == null) return;
        switch (action) {
            case "CHECK_UPDATE":
            case "UPDATE_APP":
                new UpdateManager(this).checkForUpdates(true);
                break;

            case "STANDBY":
                moveTaskToBack(true);
                break;

            case "SELECT_CHANNEL":
                String chName = data.optString("name", "");
                int chNum = data.optInt("number", -1);
                for (int i = 0; i < filteredChannels.size(); i++) {
                    Channel c = filteredChannels.get(i);
                    if ((i + 1) == chNum || c.getName().equalsIgnoreCase(chName)) {
                        ChannelSession.set(filteredChannels, i);
                        startActivity(new Intent(this, PlayerActivity.class));
                        return;
                    }
                }
                for (int i = 0; i < allChannels.size(); i++) {
                    Channel c = allChannels.get(i);
                    if ((i + 1) == chNum || c.getName().equalsIgnoreCase(chName)) {
                        ChannelSession.set(allChannels, i);
                        startActivity(new Intent(this, PlayerActivity.class));
                        return;
                    }
                }
                break;

            case "NUMPAD_SELECT":
                int num = data.optInt("number", -1);
                for (int i = 0; i < allChannels.size(); i++) {
                    if ((i + 1) == num) {
                        ChannelSession.set(allChannels, i);
                        startActivity(new Intent(this, PlayerActivity.class));
                        return;
                    }
                }
                break;

            case "SEARCH":
                String q = data.optString("query", "");
                if (searchBar != null) {
                    searchBar.setText(q);
                }
                break;

            case "DPAD_UP":
                if (recyclerView != null) recyclerView.smoothScrollBy(0, -350);
                break;

            case "DPAD_DOWN":
                if (recyclerView != null) recyclerView.smoothScrollBy(0, 350);
                break;

            case "DPAD_OK":
                if (!filteredChannels.isEmpty()) {
                    ChannelSession.set(filteredChannels, 0);
                    startActivity(new Intent(this, PlayerActivity.class));
                }
                break;
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, android.view.KeyEvent event) {
        if (keyCode == android.view.KeyEvent.KEYCODE_PROG_YELLOW) {
            RemoteControlManager.getInstance().showPairingDialog(this);
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

}
