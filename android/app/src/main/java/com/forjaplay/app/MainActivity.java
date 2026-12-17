package com.forjaplay.app;

import android.os.Bundle;
import androidx.activity.EdgeToEdge;
import android.view.WindowManager;
import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AlertDialog;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    private boolean backPending = false;
    @Override protected void onCreate(Bundle state) {
        registerPlugin(ForjaNativePlugin.class);
        super.onCreate(state);
        EdgeToEdge.enable(this);
        immersive();
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                if (backPending || getBridge() == null) return;
                backPending = true;
                getBridge().getWebView().evaluateJavascript("window.forjaBack ? window.forjaBack() : 'busy'", result -> {
                    backPending = false;
                    if ("\"exit\"".equals(result)) confirmExit(false);
                    else if ("\"game\"".equals(result)) confirmExit(true);
                });
            }
        });
    }
    private void immersive() {
        WindowInsetsControllerCompat c = WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        c.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        c.hide(WindowInsetsCompat.Type.systemBars());
    }
    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus) immersive();
    }
    private void confirmExit(boolean game) {
        backPending = true;
        AlertDialog dialog = new AlertDialog.Builder(this)
            .setTitle(game ? "Sair da partida?" : "Fechar Forja Play?")
            .setMessage(game ? "O progresso da partida atual será perdido. Seu deck continuará salvo." : "Deseja fechar o aplicativo?")
            .setNegativeButton(game ? "Continuar jogando" : "Cancelar", null)
            .setPositiveButton(game ? "Sair da partida" : "Fechar", (d,w) -> {
                if (game) {
                    getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                    getBridge().getWebView().evaluateJavascript("window.forjaLeaveGame()", null);
                } else finish();
            }).create();
        dialog.setOnDismissListener(d -> { backPending = false; immersive(); });
        dialog.show();
    }
}
