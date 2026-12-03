package com.twilio.lookup.phone.domain;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.annotation.Version;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * Current lookup result for one phone number. One document per E.164 number, stored in {@code phone_lookups}.
 * Only provider-backed results are stored.
 */
@Document(collection = "phone_lookups")
public class PhoneLookup {

	@Id
	private String id;
	private String channel;
	/** When Basic formatting and validation were last fetched from the provider. */
	private Instant checkedAt;
	/** Per-package freshness timestamps keyed by Twilio's snake_case package name. */
	private Map<String, Instant> packageCheckedAt = new LinkedHashMap<>();
	private String source;
	private List<String> packages = new ArrayList<>();
	/** Null when the provider did not say whether the number is valid. */
	private Boolean valid;
	private boolean mobile;
	private PhoneResult result = new PhoneResult();

	@CreatedDate
	private Instant createdAt;
	@LastModifiedDate
	private Instant updatedAt;
	@Version
	private Long version;

	public PhoneLookup() {
	}

	public String getId() {
		return id;
	}

	public void setId(String id) {
		this.id = id;
	}

	public String getChannel() {
		return channel;
	}

	public void setChannel(String channel) {
		this.channel = channel;
	}

	public Instant getCheckedAt() {
		return checkedAt;
	}

	public void setCheckedAt(Instant checkedAt) {
		this.checkedAt = checkedAt;
	}

	public Map<String, Instant> getPackageCheckedAt() {
		return packageCheckedAt;
	}

	public void setPackageCheckedAt(Map<String, Instant> packageCheckedAt) {
		this.packageCheckedAt = packageCheckedAt != null ? packageCheckedAt : new LinkedHashMap<>();
	}

	/**
	 * When {@code packageName} was last fetched, falling back to the document's Basic {@code checkedAt} for legacy
	 * documents written before per-package timestamps existed.
	 */
	public Instant checkedAtFor(String packageName) {
		if (packageCheckedAt != null) {
			Instant pkgTime = packageCheckedAt.get(packageName);
			if (pkgTime != null) {
				return pkgTime;
			}
		}
		return checkedAt;
	}

	public String getSource() {
		return source;
	}

	public void setSource(String source) {
		this.source = source;
	}

	public List<String> getPackages() {
		return packages;
	}

	public void setPackages(List<String> packages) {
		this.packages = packages;
	}

	public Boolean isValid() {
		return valid;
	}

	public void setValid(Boolean valid) {
		this.valid = valid;
	}

	public boolean isMobile() {
		return mobile;
	}

	public void setMobile(boolean mobile) {
		this.mobile = mobile;
	}

	public PhoneResult getResult() {
		return result;
	}

	public void setResult(PhoneResult result) {
		this.result = result;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

	public void setCreatedAt(Instant createdAt) {
		this.createdAt = createdAt;
	}

	public Instant getUpdatedAt() {
		return updatedAt;
	}

	public void setUpdatedAt(Instant updatedAt) {
		this.updatedAt = updatedAt;
	}

	public Long getVersion() {
		return version;
	}

	public void setVersion(Long version) {
		this.version = version;
	}
}
