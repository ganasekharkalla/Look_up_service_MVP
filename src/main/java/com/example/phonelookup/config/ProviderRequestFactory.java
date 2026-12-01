package com.example.phonelookup.config;

import java.net.http.HttpClient;
import java.time.Duration;

import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;

/**
 * Builds the HTTP request factory used for provider calls (Twilio and the email API).
 *
 * <ul>
 *   <li>connect timeout: longest wait to open a connection to the provider</li>
 *   <li>read timeout: longest wait for the provider's response after the request is sent</li>
 * </ul>
 *
 * When either limit is passed, the call fails with an IOException. Spring wraps it in a
 * RestClientException, and the proxy services turn that into UpstreamProviderException (HTTP 502).
 */
public final class ProviderRequestFactory {

    private ProviderRequestFactory() {
    }

    public static ClientHttpRequestFactory create(long connectTimeoutMillis, long readTimeoutMillis) {
        if (connectTimeoutMillis <= 0 || readTimeoutMillis <= 0) {
            throw new IllegalArgumentException(
                    "Provider timeouts must be greater than 0 ms (connect="
                            + connectTimeoutMillis + ", read=" + readTimeoutMillis + ")");
        }

        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(connectTimeoutMillis))
                .build();

        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(Duration.ofMillis(readTimeoutMillis));
        return factory;
    }
}
