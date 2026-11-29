package com.abnamro.delivery.order.configuration;

import static org.assertj.core.api.Assertions.assertThat;

import com.abnamro.delivery.order.configuration.PricingClientProperties.CircuitBreakerSettings;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.net.URI;
import java.time.Duration;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The limits on delivery.pricing: an invalid value stops the application at start-up. */
class PricingClientPropertiesTest {

  private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

  @Test
  void acceptsTheApplicationValues() {
    assertThat(validator.validate(properties(2, 50, Duration.ofSeconds(2)))).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 4})
  void allowsOneToThreeAttempts(int maxAttempts) {
    assertThat(invalidFields(properties(maxAttempts, 50, Duration.ofSeconds(2))))
        .containsExactly("maxAttempts");
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 101})
  void allowsAFailureRateOf1To100Percent(int failureRate) {
    assertThat(invalidFields(properties(2, failureRate, Duration.ofSeconds(2))))
        .containsExactly("circuitBreaker.failureRateThreshold");
  }

  @Test
  void requiresATimeout() {
    assertThat(invalidFields(properties(2, 50, null))).containsExactly("readTimeout");
  }

  private Set<String> invalidFields(PricingClientProperties properties) {
    Set<ConstraintViolation<PricingClientProperties>> violations = validator.validate(properties);
    return violations.stream()
        .map(violation -> violation.getPropertyPath().toString())
        .collect(Collectors.toSet());
  }

  /** The values from application.yml, with the ones under test passed in. */
  private static PricingClientProperties properties(
      int maxAttempts, int failureRate, Duration readTimeout) {
    return new PricingClientProperties(
        URI.create("http://localhost:8081"),
        Duration.ofMillis(500),
        readTimeout,
        maxAttempts,
        new CircuitBreakerSettings(failureRate, 20, 10, Duration.ofSeconds(10)));
  }
}
