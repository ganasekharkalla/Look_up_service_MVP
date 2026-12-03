package com.twilio.lookup.email.application;

import com.twilio.lookup.email.api.EmailLookupRequest;
import com.twilio.lookup.email.api.EmailLookupResponse;
import com.twilio.lookup.email.domain.EmailLookup;
import com.twilio.lookup.email.domain.EmailNormalizer;
import com.twilio.lookup.email.domain.EmailResult;
import com.twilio.lookup.email.persistence.EmailLookupRepository;
import com.twilio.lookup.email.provider.EmailLookupProvider;
import com.twilio.lookup.email.provider.EmailProviderMapper;
import com.twilio.lookup.email.provider.ProviderEmailResponse;
import com.twilio.lookup.shared.api.LookupSource;
import com.twilio.lookup.shared.api.LookupStatus;
import com.twilio.lookup.shared.concurrency.KeyLock;
import com.twilio.lookup.shared.freshness.StalenessPolicy;
import com.twilio.lookup.shared.provider.InvalidLookupException;
import com.twilio.lookup.shared.provider.ProviderException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Email lookup flow, identical in shape to {@link com.twilio.lookup.phone.application.PhoneLookupService}.
 * {@code Valid} and {@code Risky} verdicts give status VALID, {@code Invalid} gives INVALID.
 */
@Service
public class EmailLookupService {

	private static final Logger log = LoggerFactory.getLogger(EmailLookupService.class);

	private final EmailNormalizer normalizer;
	private final EmailLookupRepository repository;
	private final StalenessPolicy stalenessPolicy;
	private final EmailLookupProvider provider;
	private final EmailProviderMapper mapper;
	private final KeyLock keyLock = new KeyLock();

	public EmailLookupService(EmailNormalizer normalizer, EmailLookupRepository repository,
			StalenessPolicy stalenessPolicy, EmailLookupProvider provider, EmailProviderMapper mapper) {
		this.normalizer = normalizer;
		this.repository = repository;
		this.stalenessPolicy = stalenessPolicy;
		this.provider = provider;
		this.mapper = mapper;
	}

	public EmailLookupResponse lookup(EmailLookupRequest request) {
		String email = normalizer.normalize(request.email())
				.orElseThrow(() -> new InvalidLookupException("Invalid email address"));

		return keyLock.withLock(email, () -> lookupNormalized(email));
	}

	private EmailLookupResponse lookupNormalized(String email) {
		EmailLookup existing = repository.findById(email).orElse(null);
		if (existing != null && !stalenessPolicy.isStale(existing.getCheckedAt())) {
			return toResponse(existing, LookupSource.DATABASE, false);
		}
		try {
			ProviderEmailResponse response = provider.lookup(email);
			EmailLookup entity = mapper.toEntity(email, response, existing);
			entity.setSource(provider.name());
			EmailLookup saved = repository.save(entity);
			return toResponse(saved, LookupSource.PROVIDER, false);
		}
		catch (ProviderException ex) {
			if (existing == null) {
				throw ex;
			}
			log.warn("Provider failed for {}, returning stale record: {}", email, ex.getMessage());
			return toResponse(existing, LookupSource.DATABASE, true);
		}
	}

	private EmailLookupResponse toResponse(EmailLookup entity, LookupSource source, boolean stale) {
		EmailResult result = entity.getResult() != null ? entity.getResult() : new EmailResult();
		EmailResult.Checks checks = result.getChecks() != null ? result.getChecks() : new EmailResult.Checks();
		LookupStatus status = "Invalid".equalsIgnoreCase(entity.getVerdict()) ? LookupStatus.INVALID : LookupStatus.VALID;
		return new EmailLookupResponse(
				entity.getId(),
				status,
				source,
				entity.getVerdict(),
				entity.getScore(),
				result.getLocal(),
				result.getHost(),
				result.getSuggestion(),
				new EmailLookupResponse.Checks(
						checks.getDomain().isHasValidAddressSyntax(),
						checks.getDomain().isHasMxOrARecord(),
						checks.getDomain().isSuspectedDisposableAddress(),
						checks.getLocalPart().isSuspectedRoleAddress(),
						checks.getAdditional().isHasKnownBounces(),
						checks.getAdditional().isHasSuspectedBounces()),
				stale,
				entity.getCheckedAt());
	}
}
