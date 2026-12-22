package com.redplus.app;

import android.app.Application;

import com.bumptech.glide.Glide;
import com.bumptech.glide.integration.okhttp3.OkHttpUrlLoader;
import com.bumptech.glide.load.model.GlideUrl;

import java.io.InputStream;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

import okhttp3.Dns;
import okhttp3.OkHttpClient;

public class App extends Application {

    /** Cliente HTTP de toda la app: resuelve los dominios con NextDNS (4e68f6). */
    static OkHttpClient http;

    @Override
    public void onCreate() {
        super.onCreate();
        NextDns.enabled = getSharedPreferences("redplus", MODE_PRIVATE).getBoolean("nextdns", true);
        http = new OkHttpClient.Builder()
                .dns(new Dns() {
                    @Override
                    public List<InetAddress> lookup(String host) throws UnknownHostException {
                        return Arrays.asList(NextDns.resolve(host));
                    }
                })
                .connectTimeout(12, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build();
        // Las miniaturas también pasan por el mismo cliente (y por NextDNS).
        Glide.get(this).getRegistry().replace(GlideUrl.class, InputStream.class,
                new OkHttpUrlLoader.Factory(http));
    }
}
