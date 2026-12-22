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

/** v10.1.4 - Il trasporto vero di {@link LlmHealth}: stesso indirizzo, proxy e API key delle chiamate di misura. */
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
        return send(request(url, 15).GET());
    }

    /** La sola POST e' il caricamento del modello: puo' durare minuti. */
    @Override
    public LlmHealth.Reply post(String url, String body) throws IOException, InterruptedException {
        return send(request(url, 600).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)));
    }

    private HttpRequest.Builder request(String url, int seconds) throws IOException {
        HttpRequest.Builder b;
        try {
            b = HttpRequest.newBuilder().uri(URI.create(url)).timeout(Duration.ofSeconds(seconds));
        } catch (IllegalArgumentException e) {
            throw new IOException("URL: " + url, e);
        }
        if (cfg.hasApiKey()) b.header("Authorization", "Bearer " + cfg.apiKey.trim());     // mai scritta nei log
        return b;
    }

    private LlmHealth.Reply send(HttpRequest.Builder b) throws IOException, InterruptedException {
        HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return new LlmHealth.Reply(r.statusCode(), r.body());
    }
}
