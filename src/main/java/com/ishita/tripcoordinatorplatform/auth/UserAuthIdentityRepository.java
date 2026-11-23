package com.ishita.tripcoordinatorplatform.auth;
import org.springframework.data.jpa.repository.*;
import java.util.Optional;
public interface UserAuthIdentityRepository extends JpaRepository<UserAuthIdentity,Long> {
 @EntityGraph(attributePaths="user") Optional<UserAuthIdentity> findByIssuerAndSubject(String issuer,String subject);
}
