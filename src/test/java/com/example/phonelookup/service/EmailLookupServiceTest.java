package com.example.phonelookup.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import com.example.phonelookup.dto.EmailLookupRequest;
import com.example.phonelookup.dto.EmailLookupResponse;
import com.example.phonelookup.dto.EmailLookupResult;
import com.example.phonelookup.exception.InvalidEmailException;
import com.example.phonelookup.exception.UpstreamProviderException;
import com.example.phonelookup.model.EmailLookupDocument;
import com.example.phonelookup.repository.EmailLookupRepository;

@ExtendWith(MockitoExtension.class)
class EmailLookupServiceTest {

    private static final String EMAIL = "user@gmail.com";

    @Mock
    private EmailSanitizerService emailSanitizerService;

    @Mock
    private EmailLookupRepository emailLookupRepository;

    @Mock
    private EmailProxyService emailProxyService;

    @Mock
    private MongoTemplate mongoTemplate;

    @Mock
    private LookupClaimStore lookupClaimStore;

    private EmailLookupService emailLookupService;

    @BeforeEach
    void setUp() {
        emailLookupService = new EmailLookupService(
                emailSanitizerService,
                emailLookupRepository,
                emailProxyService,
                mongoTemplate,
                lookupClaimStore,
                60,
                2,
                5L);
    }

    @Test
    void invalidEmailThrowsWithoutDownstreamCalls() {
        EmailLookupRequest request = new EmailLookupRequest("not-an-email");
        when(emailSanitizerService.sanitize("not-an-email"))
                .thenThrow(new InvalidEmailException("Invalid email address: not-an-email"));

        assertThatThrownBy(() -> emailLookupService.lookup(request))
                .isInstanceOf(InvalidEmailException.class)
                .hasMessageContaining("Invalid email address");

        verifyNoInteractions(emailLookupRepository, mongoTemplate, emailProxyService, lookupClaimStore);
    }

    @Test
    void freshDatabaseHitReturnsDatabaseSourceWithoutProvider() {
        EmailLookupRequest request = new EmailLookupRequest("User@Gmail.com");
        when(emailSanitizerService.sanitize("User@Gmail.com")).thenReturn(EMAIL);

        Instant updatedAt = Instant.now().minus(10, ChronoUnit.DAYS);
        Instant createdAt = Instant.now().minus(20, ChronoUnit.DAYS);
        EmailLookupDocument document = EmailLookupDocument.builder()
                .email(EMAIL)
                .valid(true)
                .verdict("Valid")
                .localPart("user")
                .domain("gmail.com")
                .provider("Gmail")
                .freeProvider(true)
                .disposable(false)
                .roleAccount(false)
                .mxFound(true)
                .createdAt(createdAt)
                .updatedAt(updatedAt)
                .build();

        when(emailLookupRepository.findByEmail(EMAIL)).thenReturn(Optional.of(document));

        EmailLookupResponse response = emailLookupService.lookup(request);

        assertThat(response.getSource()).isEqualTo("DATABASE");
        assertThat(response.getEmail()).isEqualTo(EMAIL);
        assertThat(response.getProvider()).isEqualTo("Gmail");
        assertThat(response.getUpdatedAt()).isEqualTo(updatedAt);

        verifyNoInteractions(emailProxyService);
        verify(lookupClaimStore, never()).tryClaimEmail(anyString(), anyInt(), anyInt());
        verify(mongoTemplate, never()).upsert(any(Query.class), any(Update.class), eq(EmailLookupDocument.class));
    }

    @Test
    void missingDatabaseEntryCallsProviderAndUpserts() {
        EmailLookupRequest request = new EmailLookupRequest("user@gmail.com");
        when(emailSanitizerService.sanitize("user@gmail.com")).thenReturn(EMAIL);
        when(emailLookupRepository.findByEmail(EMAIL)).thenReturn(Optional.empty());
        when(lookupClaimStore.tryClaimEmail(EMAIL, 60, 2)).thenReturn(Optional.of(Instant.parse("2026-11-27T00:00:00Z")));
        when(emailProxyService.fetchEmailDetails(EMAIL)).thenReturn(sampleResult());

        EmailLookupResponse response = emailLookupService.lookup(request);

        assertThat(response.getSource()).isEqualTo("EMAIL_API");
        assertThat(response.getEmail()).isEqualTo(EMAIL);
        assertThat(response.getProvider()).isEqualTo("Gmail");
        assertThat(response.getFreeProvider()).isTrue();

        verify(emailProxyService).fetchEmailDetails(EMAIL);
        ArgumentCaptor<Query> queryCaptor = ArgumentCaptor.forClass(Query.class);
        ArgumentCaptor<Update> updateCaptor = ArgumentCaptor.forClass(Update.class);
        verify(mongoTemplate).upsert(queryCaptor.capture(), updateCaptor.capture(), eq(EmailLookupDocument.class));
        assertThat(queryCaptor.getValue().getQueryObject().get("email")).isEqualTo(EMAIL);
        assertThat(updateCaptor.getValue().getUpdateObject()).isNotEmpty();
    }

    @Test
    void staleDatabaseEntryCallsProviderAndUpsertsInPlace() {
        EmailLookupRequest request = new EmailLookupRequest("user@gmail.com");
        when(emailSanitizerService.sanitize("user@gmail.com")).thenReturn(EMAIL);

        EmailLookupDocument staleDocument = EmailLookupDocument.builder()
                .email(EMAIL)
                .valid(true)
                .verdict("Valid")
                .provider("Old")
                .createdAt(Instant.now().minus(200, ChronoUnit.DAYS))
                .updatedAt(Instant.now().minus(61, ChronoUnit.DAYS))
                .build();

        when(emailLookupRepository.findByEmail(EMAIL)).thenReturn(Optional.of(staleDocument));
        when(lookupClaimStore.tryClaimEmail(EMAIL, 60, 2)).thenReturn(Optional.of(Instant.parse("2026-11-27T00:00:00Z")));
        when(emailProxyService.fetchEmailDetails(EMAIL)).thenReturn(sampleResult());

        EmailLookupResponse response = emailLookupService.lookup(request);

        assertThat(response.getSource()).isEqualTo("EMAIL_API");
        assertThat(response.getProvider()).isEqualTo("Gmail");

        verify(emailProxyService).fetchEmailDetails(EMAIL);
        verify(mongoTemplate).upsert(any(Query.class), any(Update.class), eq(EmailLookupDocument.class));
    }

    @Test
    void lostClaimWaitsAndReturnsTheSavedRow() {
        EmailLookupRequest request = new EmailLookupRequest("user@gmail.com");
        when(emailSanitizerService.sanitize("user@gmail.com")).thenReturn(EMAIL);
        when(lookupClaimStore.tryClaimEmail(EMAIL, 60, 2)).thenReturn(Optional.empty());

        EmailLookupDocument inProgress = EmailLookupDocument.builder()
                .email(EMAIL)
                .status(LookupStatus.IN_PROGRESS)
                .valid(true)
                .updatedAt(Instant.now())
                .build();
        EmailLookupDocument completed = EmailLookupDocument.builder()
                .email(EMAIL)
                .status(LookupStatus.COMPLETED)
                .valid(true)
                .provider("Gmail")
                .createdAt(Instant.now().minus(1, ChronoUnit.MINUTES))
                .updatedAt(Instant.now())
                .build();
        when(emailLookupRepository.findByEmail(EMAIL))
                .thenReturn(Optional.of(inProgress), Optional.of(completed));

        EmailLookupResponse response = emailLookupService.lookup(request);

        assertThat(response.getSource()).isEqualTo("DATABASE");
        assertThat(response.getProvider()).isEqualTo("Gmail");
        verifyNoInteractions(emailProxyService);
    }

    @Test
    void providerFailureReleasesTheClaim() {
        EmailLookupRequest request = new EmailLookupRequest("user@gmail.com");
        Instant claimedAt = Instant.parse("2026-11-27T00:00:00Z");
        when(emailSanitizerService.sanitize("user@gmail.com")).thenReturn(EMAIL);
        when(emailLookupRepository.findByEmail(EMAIL)).thenReturn(Optional.empty());
        when(lookupClaimStore.tryClaimEmail(EMAIL, 60, 2)).thenReturn(Optional.of(claimedAt));
        when(emailProxyService.fetchEmailDetails(EMAIL))
                .thenThrow(new UpstreamProviderException("Email lookup API call failed"));

        assertThatThrownBy(() -> emailLookupService.lookup(request))
                .isInstanceOf(UpstreamProviderException.class);

        verify(lookupClaimStore).releaseEmail(EMAIL, claimedAt);
        verify(mongoTemplate, never()).upsert(any(Query.class), any(Update.class), eq(EmailLookupDocument.class));
    }

    @Test
    void sameServerBurstSharesInFlightFutureWithZeroExtraMongoReads() throws Exception {
        CountDownLatch insideProvider = new CountDownLatch(1);
        CountDownLatch finishProvider = new CountDownLatch(1);

        when(emailSanitizerService.sanitize("user@gmail.com")).thenReturn(EMAIL);
        when(emailLookupRepository.findByEmail(EMAIL)).thenReturn(Optional.empty());
        when(lookupClaimStore.tryClaimEmail(EMAIL, 60, 2))
                .thenReturn(Optional.of(Instant.parse("2026-11-27T00:00:00Z")));
        when(emailProxyService.fetchEmailDetails(EMAIL)).thenAnswer(invocation -> {
            insideProvider.countDown();
            finishProvider.await(5, TimeUnit.SECONDS);
            return sampleResult();
        });

        int callers = 25;
        ExecutorService pool = Executors.newFixedThreadPool(callers);
        try {
            List<Future<EmailLookupResponse>> futures = new ArrayList<>();
            futures.add(pool.submit(() -> emailLookupService.lookup(new EmailLookupRequest("user@gmail.com"))));
            assertThat(insideProvider.await(5, TimeUnit.SECONDS)).isTrue();

            for (int i = 1; i < callers; i++) {
                futures.add(pool.submit(() -> emailLookupService.lookup(new EmailLookupRequest("user@gmail.com"))));
            }
            Thread.sleep(40);
            finishProvider.countDown();

            List<EmailLookupResponse> responses = new ArrayList<>();
            for (Future<EmailLookupResponse> future : futures) {
                responses.add(future.get(5, TimeUnit.SECONDS));
            }

            assertThat(responses).hasSize(callers);
            assertThat(responses).extracting(EmailLookupResponse::getProvider).containsOnly("Gmail");
            assertThat(responses.stream().filter(r -> "EMAIL_API".equals(r.getSource())).count()).isEqualTo(1);
            assertThat(responses.stream().filter(r -> "DATABASE".equals(r.getSource())).count()).isEqualTo(callers - 1);

            verify(emailLookupRepository, times(1)).findByEmail(EMAIL);
            verify(lookupClaimStore, times(1)).tryClaimEmail(EMAIL, 60, 2);
            verify(emailProxyService, times(1)).fetchEmailDetails(EMAIL);
        } finally {
            pool.shutdownNow();
        }
    }

    private EmailLookupResult sampleResult() {
        return EmailLookupResult.builder()
                .email(EMAIL)
                .valid(true)
                .verdict("Valid")
                .localPart("user")
                .domain("gmail.com")
                .provider("Gmail")
                .freeProvider(true)
                .disposable(false)
                .roleAccount(false)
                .mxFound(true)
                .rawEmailPayload(Map.of("email", EMAIL, "provider", "Gmail"))
                .build();
    }
}
