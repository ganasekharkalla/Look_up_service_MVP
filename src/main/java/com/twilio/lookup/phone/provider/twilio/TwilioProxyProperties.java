package com.twilio.lookup.phone.provider.twilio;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings for the CRM Messaging phone lookup proxy, bound from {@code provider.twilio-proxy.*}. Deployment values come
 * from the environment through placeholders in {@code application.properties}. This service is a single tenant of the
 * proxy: every call sends {@code refNum} as the {@code x-ph-refNum} header.
 *
 * @param baseUrl          proxy host of the environment (no path)
 * @param refNum           tenant reference number
 * @param useCache         the proxy's {@code useCache} flag. {@code false} makes the proxy ask Twilio on every call,
 *                         which is right because this service already caches results in its own database. With
 *                         {@code true} the proxy may return a copy up to 30 days old, which this service would then
 *                         stamp as fresh
 * @param connectTimeoutMs connect timeout, in milliseconds
 * @param readTimeoutMs    read timeout, in milliseconds. Keep it below {@code provider.timeout-ms}
 */
@ConfigurationProperties(prefix = "provider.twilio-proxy")
public record TwilioProxyProperties(
		String baseUrl,
		String refNum,
		boolean useCache,
		long connectTimeoutMs,
		long readTimeoutMs) {
}
