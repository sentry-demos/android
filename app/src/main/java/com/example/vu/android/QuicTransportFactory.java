package com.example.vu.android;

import android.content.Context;
import android.net.http.HttpEngine;
import android.os.Build;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.RequiresApi;

import java.io.IOException;
import java.lang.reflect.Field;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;

import io.sentry.ITransportFactory;
import io.sentry.RequestDetails;
import io.sentry.SentryOptions;
import io.sentry.transport.AsyncHttpTransport;
import io.sentry.transport.ITransport;
import io.sentry.transport.RateLimiter;

/**
 * Sends Sentry envelopes over HTTP/3 (QUIC) on Android 14+, using the platform's HttpEngine.
 *
 * On Sauce Labs emulators, TCP uploads of more than ~16-48 KB to Sentry stall until ingest
 * answers 408 "stream timeout", so error envelopes with a screenshot (~300 KB) never arrive while
 * small transactions and replay segments do. The same uploads over QUIC finish in under a second.
 *
 * This keeps Sentry's own AsyncHttpTransport (offline cache, retries, rate limits, client
 * reports) and only changes how its HttpURLConnection is opened: the request URL gets a stream
 * handler that returns an HttpEngine connection. Below Android 14, or if anything here fails,
 * the default transport is used unchanged.
 */
final class QuicTransportFactory implements ITransportFactory {

    private static final String TAG = "QuicTransportFactory";

    private final Context context;

    QuicTransportFactory(Context context) {
        this.context = context.getApplicationContext();
    }

    @Override
    public @NonNull ITransport create(@NonNull SentryOptions options, @NonNull RequestDetails requestDetails) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            try {
                useHttpEngine(requestDetails);
            } catch (Throwable t) {
                Log.w(TAG, "Could not switch Sentry uploads to HTTP/3, using the default transport", t);
            }
        }
        return new AsyncHttpTransport(options, new RateLimiter(options), options.getTransportGate(), requestDetails);
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private void useHttpEngine(RequestDetails requestDetails) throws Exception {
        URL original = requestDetails.getUrl();
        HttpEngine engine = new HttpEngine.Builder(context)
                .setEnableQuic(true)
                .setEnableHttp2(true)
                // Use QUIC from the first request instead of waiting for an Alt-Svc header over TCP.
                .addQuicHint(original.getHost(), 443, 443)
                .build();

        URLStreamHandler handler = new URLStreamHandler() {
            @Override
            protected URLConnection openConnection(URL u) throws IOException {
                return new DeferredConnect((HttpURLConnection) engine.openConnection(u));
            }

            @Override
            protected URLConnection openConnection(URL u, Proxy p) throws IOException {
                // HttpEngine has no per-request proxy; Sentry only passes one if options.proxy is set.
                return openConnection(u);
            }
        };
        URL quicUrl = new URL(null, original.toString(), handler);

        // RequestDetails is final and builds its URL in the constructor. Sentry's classes are
        // obfuscated in release builds, so find the field by type rather than by name.
        for (Field field : RequestDetails.class.getDeclaredFields()) {
            if (field.getType() == URL.class) {
                field.setAccessible(true);
                field.set(requestDetails, quicUrl);
                Log.i(TAG, "Sentry uploads to " + original.getHost() + " use HTTP/3");
                return;
            }
        }
        throw new IllegalStateException("RequestDetails has no URL field");
    }

    /**
     * Sentry's HttpConnection calls connect() before writing the body. HttpEngine's connection
     * starts the request on connect(), so the body would be sent empty ("empty request body").
     * This wrapper ignores connect(); HttpEngine then starts the request on getResponseCode(),
     * after the body has been written.
     */
    private static final class DeferredConnect extends HttpURLConnection {
        private final HttpURLConnection d;

        DeferredConnect(HttpURLConnection delegate) {
            super(delegate.getURL());
            this.d = delegate;
        }

        @Override public void connect() { }
        @Override public void disconnect() { d.disconnect(); }
        @Override public boolean usingProxy() { return false; }

        @Override public void setRequestMethod(String method) throws java.net.ProtocolException { d.setRequestMethod(method); }
        @Override public String getRequestMethod() { return d.getRequestMethod(); }
        @Override public void setRequestProperty(String key, String value) { d.setRequestProperty(key, value); }
        @Override public void addRequestProperty(String key, String value) { d.addRequestProperty(key, value); }
        @Override public String getRequestProperty(String key) { return d.getRequestProperty(key); }
        @Override public void setDoOutput(boolean doOutput) { d.setDoOutput(doOutput); }
        @Override public boolean getDoOutput() { return d.getDoOutput(); }
        @Override public void setDoInput(boolean doInput) { d.setDoInput(doInput); }
        @Override public void setConnectTimeout(int timeout) { d.setConnectTimeout(timeout); }
        @Override public int getConnectTimeout() { return d.getConnectTimeout(); }
        @Override public void setReadTimeout(int timeout) { d.setReadTimeout(timeout); }
        @Override public int getReadTimeout() { return d.getReadTimeout(); }
        @Override public void setFixedLengthStreamingMode(int contentLength) { d.setFixedLengthStreamingMode(contentLength); }
        @Override public void setFixedLengthStreamingMode(long contentLength) { d.setFixedLengthStreamingMode(contentLength); }
        @Override public void setChunkedStreamingMode(int chunkLength) { d.setChunkedStreamingMode(chunkLength); }
        @Override public void setInstanceFollowRedirects(boolean follow) { d.setInstanceFollowRedirects(follow); }

        @Override public java.io.OutputStream getOutputStream() throws IOException { return d.getOutputStream(); }
        @Override public java.io.InputStream getInputStream() throws IOException { return d.getInputStream(); }
        @Override public java.io.InputStream getErrorStream() { return d.getErrorStream(); }
        @Override public int getResponseCode() throws IOException { return d.getResponseCode(); }
        @Override public String getResponseMessage() throws IOException { return d.getResponseMessage(); }
        @Override public String getHeaderField(String name) { return d.getHeaderField(name); }
        @Override public String getHeaderField(int n) { return d.getHeaderField(n); }
        @Override public String getHeaderFieldKey(int n) { return d.getHeaderFieldKey(n); }
        @Override public java.util.Map<String, java.util.List<String>> getHeaderFields() { return d.getHeaderFields(); }
    }
}
