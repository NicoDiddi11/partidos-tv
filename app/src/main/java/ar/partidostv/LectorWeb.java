package ar.partidostv;

import android.annotation.SuppressLint;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.util.Log;
import android.view.View;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.io.ByteArrayInputStream;
import java.util.Locale;

/**
 * El navegador oculto que carga los sitios (FCTV33, EsporteVIP…) para leer sus listas: sin imágenes, sin
 * video, solo navega entre los sitios conocidos. Lo usa {@link LectorService} en su proceso aparte (así el
 * JavaScript del sitio no traba la interfaz) o, si Android no permite WebViews en dos procesos (< 9), la app.
 */
final class LectorWeb {

    /** Lo que el lector le cuenta a quien lo usa. */
    interface Aviso {
        /** El sitio redirigió por servidor a otro dominio (posible mudanza): se prueba ahí. */
        void redirigio(String host);
        /** Su motor de páginas se cerró: este lector ya no sirve y hay que crear otro. */
        void caido();
    }

    final WebView web;
    private final Aviso aviso;
    /** Dominios base de los sitios configurados (ver MainActivity.dominioBase): solo se navega entre ellos. */
    private String[] dominios = new String[0];
    /** Dominio al que redirigió el servidor en esta carga (uno por carga). */
    private String hostCandidato;
    /** Diagnóstico: se muestra el sitio tal cual (con imágenes), solo desde la app. */
    boolean mostrarTodo;

    @SuppressLint("SetJavaScriptEnabled")
    LectorWeb(Context contexto, Aviso aviso) {
        this.aviso = aviso;
        web = new WebView(contexto);
        WebSettings ls = web.getSettings();
        ls.setJavaScriptEnabled(true);
        ls.setDomStorageEnabled(true);
        ls.setBlockNetworkImage(true);                // las URLs de escudos se leen igual del HTML
        ls.setMediaPlaybackRequiresUserGesture(true);
        ls.setSupportMultipleWindows(false);          // nada de ventanas emergentes
        ls.setJavaScriptCanOpenWindowsAutomatically(false);
        ls.setCacheMode(WebSettings.LOAD_DEFAULT);
        if (Build.VERSION.SDK_INT >= 26) web.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_BOUND, true);
        web.setFocusable(false);
        web.setVisibility(View.INVISIBLE);
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                // Solo se permite navegar entre los sitios conocidos: corta redirecciones de propaganda.
                Uri u = request.getUrl();
                if (permitido(u)) return false;
                // Excepción: el sitio se mudó y el servidor redirige (301/302) a su dominio nuevo.
                // Se deja pasar a prueba; la app lo recuerda solo si ahí aparecen partidos.
                // Las redirecciones de propaganda son por JavaScript, no de servidor: esas siguen bloqueadas.
                if (Build.VERSION.SDK_INT >= 24 && request.isRedirect() && request.isForMainFrame()
                        && "https".equals(u.getScheme()) && !MainActivity.innecesario(u) && hostCandidato == null) {
                    hostCandidato = u.getHost();
                    Log.i("PartidosTV", "redirección de servidor a " + hostCandidato + ", se prueba");
                    LectorWeb.this.aviso.redirigio(hostCandidato);
                    return false;
                }
                return true;
            }

            @SuppressWarnings("deprecation")
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return !permitido(Uri.parse(url));
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                if (mostrarTodo) return null;
                if (MainActivity.innecesario(request.getUrl())) {
                    return new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(new byte[0]));
                }
                return null;
            }

            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                LectorWeb.this.aviso.caido();
                return true;
            }
        });
    }

    /** Sin ventana (proceso aparte) el WebView mide 0×0: se le da el tamaño de la pantalla de la tele. */
    void darTamano(int ancho, int alto) {
        web.measure(View.MeasureSpec.makeMeasureSpec(ancho, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(alto, View.MeasureSpec.EXACTLY));
        web.layout(0, 0, ancho, alto);
    }

    boolean permitido(Uri destino) {
        if (destino == null || destino.getHost() == null) return false;
        String h = destino.getHost().toLowerCase(Locale.ROOT);
        if (hostCandidato != null && MainActivity.dominioBase(h)
                .equals(MainActivity.dominioBase(hostCandidato.toLowerCase(Locale.ROOT)))) return true;
        for (String base : dominios) {
            if (h.equals(base) || h.endsWith("." + base)) return true;
        }
        return false;
    }

    void cargar(String url, String[] dominiosPermitidos) {
        dominios = dominiosPermitidos == null ? new String[0] : dominiosPermitidos;
        hostCandidato = null;
        web.onResume();
        web.loadUrl(url);
    }

    void evaluar(String js, ValueCallback<String> cb) {
        web.evaluateJavascript(js, cb);
    }

    /** Descarga el sitio para que deje de consumir CPU y memoria hasta la próxima lectura. */
    void liberar() {
        web.stopLoading();
        web.loadUrl("about:blank");
        web.onPause();
    }

    void destruir() {
        try { web.stopLoading(); web.destroy(); } catch (Exception ignored) { }
    }
}
