package com.twilio.lookup.phone.provider;

import com.twilio.lookup.shared.provider.ProviderQualifiers;
import com.twilio.lookup.shared.resilience.ResilientCall;
import java.util.List;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

/** The {@code @Primary} phone provider: adds timeout and retry around the raw provider. */
@Component
@Primary
public class ResilientPhoneLookupProvider implements PhoneLookupProvider {

	private final PhoneLookupProvider delegate;
	private final ResilientCall resilientCall;

	public ResilientPhoneLookupProvider(@Qualifier(ProviderQualifiers.DELEGATE) PhoneLookupProvider delegate,
			ResilientCall resilientCall) {
		this.delegate = delegate;
		this.resilientCall = resilientCall;
	}

	@Override
	public ProviderPhoneResponse lookup(String normalizedNumber, List<String> fields) {
		return resilientCall.execute(() -> delegate.lookup(normalizedNumber, fields));
	}

	@Override
	public String name() {
		return delegate.name();
	}
}
