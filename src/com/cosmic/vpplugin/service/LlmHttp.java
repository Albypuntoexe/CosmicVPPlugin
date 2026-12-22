package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.settings.CosmicSettings;

import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/** Il trasporto vero di {@link LlmHealth}: sole letture, con lo stesso proxy e la stessa API key delle altre richieste. */
public final class LlmHttp implements LlmHealth.Http {

    private final CosmicSettings.Snapshot cfg;
    private final HttpClient http;

    public LlmHttp(CosmicSettings.Snapshot cfg) {
        this.cfg = cfg;
        HttpClient.Builder b = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(10));
        ProxySelector proxy = cfg.proxySelector();
        if (proxy != null) b.proxy(proxy);
        this.http = b.build();
    }

    @Override
    public LlmHealth.Reply get(String url) throws IOException, InterruptedException {
        HttpRequest.Builder b;
        try {
            b = HttpRequest.newBuilder().uri(URI.create(url)).timeout(Duration.ofSeconds(15));
        } catch (IllegalArgumentException e) {
            throw new IOException("URL: " + url, e);
        }
        if (cfg.hasApiKey()) b.header("Authorization", "Bearer " + cfg.apiKey.trim());     // mai scritta nei log
        HttpResponse<String> r = http.send(b.GET().build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return new LlmHealth.Reply(r.statusCode(), r.body());
    }
}
