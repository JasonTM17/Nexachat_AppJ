package com.nexachat.admin.service;

import org.springframework.stereotype.Component;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import com.nexachat.admin.config.AdminOpsProperties;
/**
 * Default JDK-only probe client. Timeouts are short and bounded by
 * {@link AdminOpsProperties}; redirects are never followed and response bodies
 * are read as UTF-8 strings for tiny public metadata payloads only.
 */
@Component
public class HttpOpsProbeClient implements OpsProbeClient {

    private final AdminOpsProperties properties;
    private final HttpClient httpClient;

    public HttpOpsProbeClient(AdminOpsProperties properties) {
        this.properties = properties;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(properties.connectTimeoutMs()))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @Override
    public HttpResult get(String url) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofMillis(properties.readTimeoutMs()))
                    .header("Accept", "application/json, text/javascript, */*;q=0.8")
                    .header("User-Agent", "nexachat-ops-probe/1.0")
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            String body = response.body();
            if (body != null && body.length() > 256_000) {
                body = body.substring(0, 256_000);
            }
            return new HttpResult(response.statusCode(), body);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new HttpResult(UNREACHABLE, null);
        } catch (IOException | RuntimeException e) {
            return new HttpResult(UNREACHABLE, null);
        }
    }

    @Override
    public CertificateInfo certificate(String url) {
        URI uri;
        try {
            uri = URI.create(url);
        } catch (RuntimeException e) {
            return new CertificateInfo("INVALID_URL", null);
        }
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null) {
            return new CertificateInfo("NOT_HTTPS", null);
        }
        String host = uri.getHost();
        int port = uri.getPort() > 0 ? uri.getPort() : 443;
        try (SSLSocket socket = (SSLSocket) SSLSocketFactory.getDefault().createSocket()) {
            socket.connect(new InetSocketAddress(host, port), properties.connectTimeoutMs());
            socket.setSoTimeout(properties.readTimeoutMs());
            if (!host.matches("[0-9.]+") && !host.contains(":")) {
                SSLParameters params = socket.getSSLParameters();
                params.setServerNames(List.of(new SNIHostName(host)));
                socket.setSSLParameters(params);
            }
            socket.startHandshake();
            Certificate[] chain = socket.getSession().getPeerCertificates();
            if (chain.length == 0 || !(chain[0] instanceof X509Certificate leaf)) {
                return new CertificateInfo("NO_CERTIFICATE", null);
            }
            return new CertificateInfo("OK", leaf.getNotAfter().toInstant());
        } catch (IOException | RuntimeException e) {
            return new CertificateInfo("TLS_ERROR", null);
        }
    }
}
