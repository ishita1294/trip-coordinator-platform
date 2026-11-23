package com.ishita.tripcoordinatorplatform.auth;
import org.springframework.security.oauth2.jwt.Jwt;
public interface IdentityProfiles {
 record Profile(String name,String email) {}
 Profile verifiedProfile(Jwt jwt);
}
