package com.ishita.tripcoordinatorplatform.intelligence.explore;

import java.time.Instant;

// Never contains provider bodies, URLs, credentials, or personal location evidence.
public class ProviderUnavailableException extends RuntimeException {
    private final String code;
    private final Instant retryAt;
    public ProviderUnavailableException(String message) {this(message,"PROVIDER_UNAVAILABLE",null);}
    public ProviderUnavailableException(String message,String code,Instant retryAt) {super(message);this.code=code;this.retryAt=retryAt;}
    public String code() {return code;}
    public Instant nextEligibleAt() {return retryAt;}
}
