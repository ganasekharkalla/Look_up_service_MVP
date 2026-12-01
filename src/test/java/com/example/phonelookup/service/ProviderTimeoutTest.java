package com.example.phonelookup.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import com.example.phonelookup.config.ProviderRequestFactory;
import com.example.phonelookup.config.TwilioClientConfig;
import com.example.phonelookup.dto.EmailLookupResult;
import com.example.phonelookup.dto.TwilioLookupResult;
import com.example.phonelookup.exception.UpstreamProviderException;
import com.sun.net.httpserver.HttpServer;

class ProviderTimeoutTest {

    private static final long CONNECT_MS = 500;
    private static final long READ_MS = 300;

    private HttpServer server;
    private CountDownLatch releaseHungRequests;
    private String baseUrl;

    @BeforeEach
    void startServer() throws IOException {
        releaseHungRequests = new CountDownLatch(1);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);

        // Accepts the request and never answers, like a provider that has hung.
        server.createContext("/hang", exchange -> {
            try {
                releaseHungRequests.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            exchange.close();
        });

        // Sends the headers and a few bytes of the body, then stalls.
        server.createContext("/stall", exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, 1000);
            OutputStream out = exchange.getResponseBody();
            out.write("{\"valid\":".getBytes(StandardCharsets.UTF_8));
            out.flush();
            try {
                releaseHungRequests.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            exchange.close();
        });

        // Answers straight away, like a healthy provider.
        server.createContext("/ok", exchange -> {
            byte[] body = ("{\"phone_number\":\"+919876543210\",\"valid\":true,"
                    + "\"country_code\":\"IN\",\"calling_country_code\":\"91\","
                    + "\"national_format\":\"+919876543210\","
                    + "\"line_type_intelligence\":{\"type\":\"mobile\",\"carrier_name\":\"Airtel\"},"
                    + "\"email\":\"user@gmail.com\",\"verdict\":\"Valid\",\"provider\":\"Gmail\"}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });

        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopServer() {
        releaseHungRequests.countDown();
        server.stop(0);
    }

    @Test
    void twilioCallThatNeverAnswersFailsAfterTheReadTimeout() {
        TwilioProxyService service = twilioService(baseUrl + "/hang");

        long startedAt = System.nanoTime();
        assertThatThrownBy(() -> service.fetchPhoneDetails("+919876543210"))
                .isInstanceOf(UpstreamProviderException.class)
                .hasMessageContaining("Twilio Lookup API call failed");

        assertThat(elapsedMillis(startedAt)).isLessThan(3_000);
    }

    @Test
    void emailCallThatNeverAnswersFailsAfterTheReadTimeout() {
        EmailProxyService service = new EmailProxyService(
                RestClient.builder(), baseUrl + "/hang", CONNECT_MS, READ_MS);

        long startedAt = System.nanoTime();
        assertThatThrownBy(() -> service.fetchEmailDetails("user@gmail.com"))
                .isInstanceOf(UpstreamProviderException.class)
                .hasMessageContaining("Email lookup API call failed");

        assertThat(elapsedMillis(startedAt)).isLessThan(3_000);
    }

    @Test
    void twilioResponseThatStallsHalfwayThroughTheBodyFailsAfterTheReadTimeout() {
        TwilioProxyService service = twilioService(baseUrl + "/stall");

        long startedAt = System.nanoTime();
        assertThatThrownBy(() -> service.fetchPhoneDetails("+919876543210"))
                .isInstanceOf(UpstreamProviderException.class);

        assertThat(elapsedMillis(startedAt)).isLessThan(3_000);
    }

    @Test
    void emailResponseThatStallsHalfwayThroughTheBodyFailsAfterTheReadTimeout() {
        EmailProxyService service = new EmailProxyService(
                RestClient.builder(), baseUrl + "/stall", CONNECT_MS, READ_MS);

        long startedAt = System.nanoTime();
        assertThatThrownBy(() -> service.fetchEmailDetails("user@gmail.com"))
                .isInstanceOf(UpstreamProviderException.class);

        assertThat(elapsedMillis(startedAt)).isLessThan(3_000);
    }

    @Test
    void unreachableProviderFailsFastWithAnUpstreamError() {
        TwilioProxyService service = twilioService("http://127.0.0.1:1");

        long startedAt = System.nanoTime();
        assertThatThrownBy(() -> service.fetchPhoneDetails("+919876543210"))
                .isInstanceOf(UpstreamProviderException.class);

        assertThat(elapsedMillis(startedAt)).isLessThan(3_000);
    }

    @Test
    void healthyProviderIsNotAffectedByTheTimeouts() {
        TwilioProxyService phone = twilioService(baseUrl + "/ok");
        EmailProxyService email = new EmailProxyService(
                RestClient.builder(), baseUrl + "/ok", CONNECT_MS, READ_MS);

        TwilioLookupResult phoneResult = phone.fetchPhoneDetails("+919876543210");
        // /ok serves the same path regardless of the URI, so the email mapping can be checked too.
        EmailLookupResult emailResult = email.fetchEmailDetails("user@gmail.com");

        assertThat(phoneResult.getCarrierName()).isEqualTo("Airtel");
        assertThat(emailResult.getProvider()).isEqualTo("Gmail");
    }

    @Test
    void timeoutsMustBePositive() {
        assertThatThrownBy(() -> ProviderRequestFactory.create(0, 5_000))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("greater than 0");
        assertThatThrownBy(() -> ProviderRequestFactory.create(2_000, -1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private TwilioProxyService twilioService(String url) {
        RestClient client = new TwilioClientConfig().twilioRestClient(
                RestClient.builder(), url, "sid", "token", CONNECT_MS, READ_MS);
        return new TwilioProxyService(client);
    }

    private long elapsedMillis(long startedAtNanos) {
        return Duration.ofNanos(System.nanoTime() - startedAtNanos).toMillis();
    }
}
