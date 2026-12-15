package com.ishita.tripcoordinatorplatform.auth;
import com.ishita.tripcoordinatorplatform.model.User;
import com.ishita.tripcoordinatorplatform.repository.UserRepository;
import org.springframework.web.bind.annotation.*;
@RestController
@org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication(
        type=org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication.Type.SERVLET)
public class MeController {
 private final CurrentUser current;
 private final UserRepository users;
 public MeController(CurrentUser current,UserRepository users){this.current=current;this.users=users;}
 public record Me(Long id,String name,String email,boolean needsSetup) {
  public static Me of(User user){return new Me(user.getId(),user.getName(),user.getEmail(),user.getSetupDoneAt()==null);}
 }
 @GetMapping("/me") public Me me(){return Me.of(current.require());}
 @PostMapping("/me/setup/complete") public Me completeSetup(){
  var user=current.require(); user.finishSetup(); users.save(user);
  return Me.of(user);
 }
}
