package com.twilio.lookup.email.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.twilio.lookup.email.api.EmailLookupRequest;
import com.twilio.lookup.email.api.EmailLookupResponse;
import com.twilio.lookup.email.domain.EmailLookup;
import com.twilio.lookup.email.domain.EmailNormalizer;
import com.twilio.lookup.email.persistence.EmailLookupRepository;
import com.twilio.lookup.email.provider.EmailLookupProvider;
import com.twilio.lookup.email.provider.EmailProviderMapper;
import com.twilio.lookup.email.provider.ProviderEmailResponse;
import com.twilio.lookup.shared.api.LookupSource;
import com.twilio.lookup.shared.api.LookupStatus;
import com.twilio.lookup.shared.freshness.StalenessPolicy;
import com.twilio.lookup.shared.provider.InvalidLookupException;
import com.twilio.lookup.shared.provider.PermanentProviderException;
import com.twilio.lookup.shared.provider.TransientProviderException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class EmailLookupServiceTests {

	private static final String EMAIL = "jane@example.com";
	private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
	private static final EmailLookupRequest REQUEST = new EmailLookupRequest("  Jane@Example.com ");

	@Mock EmailLookupRepository repository;
	@Mock StalenessPolicy stalenessPolicy;
	@Mock EmailLookupProvider provider;

	private EmailLookupService service;

	@BeforeEach
	void setUp() {
		service = new EmailLookupService(new EmailNormalizer(), repository, stalenessPolicy, provider,
				new EmailProviderMapper(Clock.fixed(NOW, ZoneOffset.UTC)));
	}

	private static ProviderEmailResponse providerResponse(String verdict) {
		return new ProviderEmailResponse(EMAIL, verdict, 0.5, "jane", "example.com", null,
				new ProviderEmailResponse.Checks(
						new ProviderEmailResponse.Domain(true, true, false),
						new ProviderEmailResponse.LocalPart(false),
						new ProviderEmailResponse.Additional(false, false)),
				"127.0.0.1", "MOCK");
	}

	private EmailLookup stored() {
		EmailLookup entity = new EmailLookup();
		entity.setId(EMAIL);
		entity.setVerdict("Valid");
		entity.setCheckedAt(Instant.parse("2025-01-01T00:00:00Z"));
		return entity;
	}

	@Test
	void invalidInputNeverTouchesRepositoryOrProvider() {
		assertThatThrownBy(() -> service.lookup(new EmailLookupRequest("a@b@c")))
				.isInstanceOf(InvalidLookupException.class);
		verifyNoInteractions(repository, provider, stalenessPolicy);
	}

	@Test
	void freshRecordIsServedFromDatabase() {
		EmailLookup entity = stored();
		when(repository.findById(EMAIL)).thenReturn(Optional.of(entity));
		when(stalenessPolicy.isStale(entity.getCheckedAt())).thenReturn(false);

		EmailLookupResponse response = service.lookup(REQUEST);

		assertThat(response.source()).isEqualTo(LookupSource.DATABASE);
		assertThat(response.stale()).isFalse();
		verifyNoInteractions(provider);
	}

	@Test
	void missCallsProviderAndSaves() {
		when(repository.findById(EMAIL)).thenReturn(Optional.empty());
		when(provider.lookup(EMAIL)).thenReturn(providerResponse("Valid"));
		when(repository.save(any(EmailLookup.class))).thenAnswer(inv -> inv.getArgument(0));

		EmailLookupResponse response = service.lookup(REQUEST);

		assertThat(response.source()).isEqualTo(LookupSource.PROVIDER);
		assertThat(response.normalizedEmail()).isEqualTo(EMAIL);
		assertThat(response.status()).isEqualTo(LookupStatus.VALID);
		assertThat(response.verdict()).isEqualTo("Valid");
		assertThat(response.score()).isEqualTo(0.5);
		assertThat(response.checks().hasMxOrARecord()).isTrue();
		verify(repository).save(any(EmailLookup.class));
	}

	@Test
	void riskyVerdictIsValidStatusAndInvalidVerdictIsInvalidStatus() {
		when(repository.findById(EMAIL)).thenReturn(Optional.empty());
		when(repository.save(any(EmailLookup.class))).thenAnswer(inv -> inv.getArgument(0));

		when(provider.lookup(EMAIL)).thenReturn(providerResponse("Risky"));
		assertThat(service.lookup(REQUEST).status()).isEqualTo(LookupStatus.VALID);

		when(provider.lookup(EMAIL)).thenReturn(providerResponse("Invalid"));
		assertThat(service.lookup(REQUEST).status()).isEqualTo(LookupStatus.INVALID);
	}

	@Test
	void staleRecordIsRefreshed() {
		EmailLookup entity = stored();
		when(repository.findById(EMAIL)).thenReturn(Optional.of(entity));
		when(stalenessPolicy.isStale(any())).thenReturn(true);
		when(provider.lookup(EMAIL)).thenReturn(providerResponse("Valid"));
		when(repository.save(any(EmailLookup.class))).thenAnswer(inv -> inv.getArgument(0));

		EmailLookupResponse response = service.lookup(REQUEST);

		assertThat(response.source()).isEqualTo(LookupSource.PROVIDER);
		verify(repository).save(entity);
	}

	@Test
	void providerFailureWithStaleRecordReturnsStale() {
		when(repository.findById(EMAIL)).thenReturn(Optional.of(stored()));
		when(stalenessPolicy.isStale(any())).thenReturn(true);
		when(provider.lookup(EMAIL)).thenThrow(new TransientProviderException("down"));

		EmailLookupResponse response = service.lookup(REQUEST);

		assertThat(response.source()).isEqualTo(LookupSource.DATABASE);
		assertThat(response.stale()).isTrue();
		verify(repository, never()).save(any());
	}

	@Test
	void providerFailureWithoutRecordRethrowsAndSavesNothing() {
		when(repository.findById(EMAIL)).thenReturn(Optional.empty());
		when(provider.lookup(EMAIL)).thenThrow(new PermanentProviderException("rejected"));

		assertThatThrownBy(() -> service.lookup(REQUEST)).isInstanceOf(PermanentProviderException.class);
		verify(repository, never()).save(any());
	}

	@Test
	void concurrentRequestsForSameEmailCallProviderOnce() throws Exception {
		AtomicReference<EmailLookup> store = new AtomicReference<>();
		when(repository.findById(EMAIL)).thenAnswer(inv -> Optional.ofNullable(store.get()));
		when(stalenessPolicy.isStale(NOW)).thenReturn(false);
		when(provider.lookup(EMAIL)).thenAnswer(inv -> {
			Thread.sleep(25);
			return providerResponse("Valid");
		});
		when(repository.save(any(EmailLookup.class))).thenAnswer(inv -> {
			EmailLookup saved = inv.getArgument(0);
			store.set(saved);
			return saved;
		});

		int threads = 8;
		CountDownLatch ready = new CountDownLatch(threads);
		CountDownLatch start = new CountDownLatch(1);
		List<EmailLookupResponse> responses = new ArrayList<>();

		ExecutorService pool = Executors.newFixedThreadPool(threads);
		try {
			List<Future<EmailLookupResponse>> futures = new ArrayList<>();
			for (int i = 0; i < threads; i++) {
				EmailLookupRequest req = (i % 2 == 0)
						? REQUEST
						: new EmailLookupRequest("JANE@EXAMPLE.COM");
				futures.add(pool.submit(() -> {
					ready.countDown();
					assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
					return service.lookup(req);
				}));
			}
			assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
			start.countDown();
			for (Future<EmailLookupResponse> future : futures) {
				responses.add(future.get(5, TimeUnit.SECONDS));
			}
		}
		finally {
			pool.shutdownNow();
		}

		verify(provider, times(1)).lookup(EMAIL);
		verify(repository, times(1)).save(any(EmailLookup.class));
		assertThat(responses).filteredOn(r -> r.source() == LookupSource.PROVIDER).hasSize(1);
		assertThat(responses).filteredOn(r -> r.source() == LookupSource.DATABASE).hasSize(threads - 1);
	}
}
