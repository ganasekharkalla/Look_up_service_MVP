package com.twilio.lookup.provider.phone.veriphone;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Veriphone settings, bound from the {@code veriphone.*} properties. Secrets and deployment values come from the
 * environment through placeholders in {@code application.properties}.
 *
 * @param baseUrl          API base URL, for example {@code https://api.veriphone.io} or a local mock
 * @param apiKey           bearer token; empty means no Authorization header is sent
 * @param connectTimeoutMs connect timeout, in milliseconds
 * @param readTimeoutMs    read timeout, in milliseconds
 */
@ConfigurationProperties(prefix = "veriphone")
public record VeriphoneProperties(String baseUrl, String apiKey, long connectTimeoutMs, long readTimeoutMs) {
}
