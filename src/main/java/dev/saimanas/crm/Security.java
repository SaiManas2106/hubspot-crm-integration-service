package dev.saimanas.crm;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.*;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
class Security {
  @Bean
  UserDetailsService users(
      @Value("${app.tenant-a-password}") String a, @Value("${app.tenant-b-password}") String b) {
    if (a.length() < 16 || b.length() < 16 || a.equals(b))
      throw new IllegalArgumentException("Set distinct tenant passwords of at least 16 characters");
    var e = new BCryptPasswordEncoder();
    return new InMemoryUserDetailsManager(
        User.withUsername("tenant-a").password("{bcrypt}" + e.encode(a)).roles("OPERATOR").build(),
        User.withUsername("tenant-b").password("{bcrypt}" + e.encode(b)).roles("OPERATOR").build());
  }

  @Bean
  SecurityFilterChain chain(HttpSecurity h) throws Exception {
    return h.authorizeHttpRequests(
            a ->
                a.requestMatchers(
                        "/", "/index.html", "/app.js", "/style.css", "/health", "/webhooks/hubspot")
                    .permitAll()
                    .anyRequest()
                    .authenticated())
        .csrf(c -> c.ignoringRequestMatchers("/webhooks/hubspot"))
        .httpBasic(b -> {})
        .headers(
            x ->
                x.contentSecurityPolicy(
                    c ->
                        c.policyDirectives(
                            "default-src 'self'; script-src 'self'; style-src 'self'; object-src 'none'; frame-ancestors 'none'")))
        .build();
  }
}
