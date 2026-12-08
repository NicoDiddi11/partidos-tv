package ar.partidostv;

import android.app.Service;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.util.Log;
import android.webkit.WebView;

/**
 * Corre en su propio proceso (":lector", ver el manifiesto) con su propio motor de páginas. Antes el sitio
 * leído y la interfaz compartían el motor, y mientras el JavaScript del sitio trabajaba la pantalla quedaba
 * congelada (medido: 3 a 3,7 s por actualización). La app le manda órdenes por mensajes y recibe las respuestas.
 */
public class LectorService extends Service {

    // App -> lector
    static final int CARGAR = 1, EVALUAR = 2, LIBERAR = 3, SALIR = 4;
    // Lector -> app
    static final int RESULTADO = 10, REDIRIGIO = 11;

    private LectorWeb lector;
    private Messenger cliente;
    private final Messenger entrada = new Messenger(new Handler(Looper.getMainLooper(), this::recibir));

    private final LectorWeb.Aviso aviso = new LectorWeb.Aviso() {
        @Override
        public void redirigio(String host) {
            Bundle b = new Bundle();
            b.putString("host", host);
            enviar(REDIRIGIO, 0, b);
        }

        @Override
        public void caido() {
            // Solo se cayó el motor del lector: la interfaz sigue entera. Se crea otro; lo que estaba
            // esperando respuesta vence solo en la app (ver LectorRemoto).
            Log.w("PartidosTV", "lector: el motor de páginas se cerró, se crea otro");
            if (lector != null) lector.destruir();
            lector = null;
            if (urlActual != null) {                       // sigue con lo que estaba leyendo
                lector = crear();
                lector.cargar(urlActual, dominiosActuales);
            }
        }
    };

    /** Lo que se está leyendo (null después de LIBERAR). */
    private String urlActual;
    private String[] dominiosActuales;

    @Override
    public void onCreate() {
        super.onCreate();
        // Dos procesos no pueden usar la misma carpeta de datos de WebView (Android 9+): el lector usa la suya.
        if (Build.VERSION.SDK_INT >= 28) {
            try { WebView.setDataDirectorySuffix("lector"); } catch (IllegalStateException ignored) { }
        }
        // El navegador se crea recién con la primera orden de leer (CARGAR).
    }

    private LectorWeb crear() {
        LectorWeb l = new LectorWeb(this, aviso);
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        l.darTamano(Math.max(dm.widthPixels, 1280), Math.max(dm.heightPixels, 720));
        return l;
    }

    private boolean recibir(Message m) {
        if (m.replyTo != null) cliente = m.replyTo;
        Bundle d = m.getData();
        switch (m.what) {
            case CARGAR:
                urlActual = d.getString("url");
                dominiosActuales = d.getStringArray("dominios");
                if (lector == null) lector = crear();
                lector.cargar(urlActual, dominiosActuales);
                return true;
            case EVALUAR:
                final int id = m.arg1;
                if (lector == null) {                    // ya liberado: no hay página que leer
                    Bundle b = new Bundle();
                    b.putString("r", null);
                    enviar(RESULTADO, id, b);
                    return true;
                }
                final LectorWeb esteLector = lector;
                lector.evaluar(d.getString("js"), r -> {
                    if (esteLector != lector) return;        // respuesta de un lector que ya se reemplazó
                    Bundle b = new Bundle();
                    b.putString("r", r);
                    enviar(RESULTADO, id, b);
                });
                return true;
            case LIBERAR:
                urlActual = null;
                if (lector != null) lector.liberar();
                return true;
            case SALIR:
                // La app pasó a segundo plano (estás mirando un partido): se cierra el proceso entero. Cerrar solo
                // el navegador no alcanza: su motor de páginas (~150 MB medidos) vive mientras viva este proceso.
                urlActual = null;
                if (lector != null) { lector.destruir(); lector = null; }
                stopSelf();
                new Handler(Looper.getMainLooper()).post(() -> android.os.Process.killProcess(android.os.Process.myPid()));
                return true;
        }
        return false;
    }

    private void enviar(int que, int arg1, Bundle datos) {
        if (cliente == null) return;
        Message m = Message.obtain(null, que, arg1, 0);
        m.setData(datos);
        try {
            cliente.send(m);
        } catch (RemoteException e) {
            cliente = null;                                  // la app se cerró
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return entrada.getBinder();
    }

    @Override
    public void onDestroy() {
        if (lector != null) lector.destruir();
        super.onDestroy();
    }
}
