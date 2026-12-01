package com.example.phonelookup.service;

import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.example.phonelookup.config.ProviderRequestFactory;
import com.example.phonelookup.dto.EmailLookupResult;
import com.example.phonelookup.exception.UpstreamProviderException;

@Service
public class EmailProxyService {

    private static final ParameterizedTypeReference<Map<String, Object>> MAP_TYPE =
            new ParameterizedTypeReference<>() {};

    private final RestClient mailRestClient;

    public EmailProxyService(
            RestClient.Builder builder,
            @Value("${mail.base-url}") String baseUrl,
            @Value("${mail.connect-timeout-ms}") long connectTimeoutMs,
            @Value("${mail.read-timeout-ms}") long readTimeoutMs) {
        this.mailRestClient = builder
                .requestFactory(ProviderRequestFactory.create(connectTimeoutMs, readTimeoutMs))
                .baseUrl(baseUrl)
                .defaultHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                .build();
    }

    public EmailLookupResult fetchEmailDetails(String email) {
        try {
            Map<String, Object> payload = mailRestClient.get()
                    .uri(uriBuilder -> uriBuilder
                            .path("/v3/Emails/{email}")
                            .build(email))
                    .retrieve()
                    .body(MAP_TYPE);

            if (payload == null || payload.isEmpty()) {
                throw new UpstreamProviderException("Empty response from email lookup API");
            }

            return mapToResult(payload);
        } catch (UpstreamProviderException ex) {
            throw ex;
        } catch (RestClientException ex) {
            throw new UpstreamProviderException("Email lookup API call failed", ex);
        }
    }

    private EmailLookupResult mapToResult(Map<String, Object> payload) {
        return EmailLookupResult.builder()
                .email(asString(payload.get("email")))
                .valid(asBoolean(payload.get("valid")))
                .verdict(asString(payload.get("verdict")))
                .localPart(asString(payload.get("local_part")))
                .domain(asString(payload.get("domain")))
                .provider(asString(payload.get("provider")))
                .freeProvider(asBoolean(payload.get("free_provider")))
                .disposable(asBoolean(payload.get("disposable")))
                .roleAccount(asBoolean(payload.get("role_account")))
                .mxFound(asBoolean(payload.get("mx_found")))
                .rawEmailPayload(payload)
                .build();
    }

    private Boolean asBoolean(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Boolean bool) {
            return bool;
        }
        return Boolean.valueOf(String.valueOf(value));
    }

    private String asString(Object value) {
        return value != null ? String.valueOf(value) : null;
    }
}
