# ADR-0005: Stateless pricing with pluggable rules

**Date:** 2026-11-28

## Context

- Pricing decides whether a delivery is eligible (maximum 20 kg; same-day only within one four-digit postal-code area)
  and calculates the price (base price per delivery type, weight surcharge per band, urban-area surcharge for
  1000AA–1099ZZ).
- New pricing strategies must be possible without rewriting the controller, without business logic in controllers,
  and without unnecessary abstraction.
- The assignment requires a relational database for the Delivery Order API, and says the services must not share or
  access each other's database. For Pricing it lists only responsibilities (check eligibility, calculate the price,
  apply business rules, explain rejections) and does not say whether it keeps state; that is decided here.

## Decision

- **Two strategy interfaces, one small class per rule:**
  - `EligibilityRule.check(Shipment)` returns an optional rejection: `WeightLimitRule`, `SameDayRouteRule`.
  - `PriceComponentRule.calculate(Shipment)` returns an optional price component: `BasePriceRule`,
    `WeightSurchargeRule`, `UrbanAreaSurchargeRule`.
- **Spring wires them:** each rule is a `@Component` with an `@Order`; `PricingEvaluationService` receives the lists.
  The controller only maps between API models and the domain.
- **Evaluation:** eligibility rules run first, and the first rejection wins (weight, then same-day). Price rules run
  only for eligible deliveries; the total is the sum of the components in `BigDecimal`. A zero surcharge adds no
  component.
- **Rules use domain types only** (`Shipment`, `PostalCode`, `Money`), never generated API models.
- **Tariff values in configuration, logic in code:** prices, weight bands, the weight limit and the urban range come
  from validated `TariffProperties` (`pricing.tariff`). Invalid values (for example bands out of order, or a limit not
  covered by the bands) stop the application at start-up.
- **Adding a strategy** = one new class and its tests, plus the new component or rejection value in the contract. The
  controller and service do not change.
- The urban surcharge applies once when the origin or the destination is urban. The country check (NL only) lives in
  Delivery Order.
- **Pricing is stateless:** it has no database and stores nothing per evaluation. The same input with the same tariff
  always gives the same answer, and a call has no side effects. `requestId` is used for correlation and to check the
  response, not for de-duplication; idempotency is Delivery Order's job.

## Alternatives considered

| Option | How it would work | Why not chosen |
| --- | --- | --- |
| **One pricing class** | A single `PricingService` with `if`/`switch` blocks: check the weight, check same-day, add the base price, add the surcharges. | Every new rule edits the same class and can break the others. Rules cannot be tested on their own, and the class grows with every strategy. |
| **One strategy per delivery type** | `StandardPricing`, `NextDayPricing`, `SameDayPricing`, each calculating the whole price. | The weight and urban surcharges apply to every type, so they would be copied into each class. A new surcharge means editing all of them. |
| **A rules engine** | Drools or Easy Rules: rules written in the engine's own language or configuration, evaluated by the engine. | A heavy dependency and a new language to learn and debug for five simple rules. Plain Java classes are easier to read and test. |
| **Tariff values as constants in code** | `BigDecimal BASE_NEXT_DAY = new BigDecimal("6.95")` and so on, inside each rule class. | Every price change needs a code change and a release, and the values are spread over several classes. Configuration keeps them in one validated place. |
| **Store each evaluation** | Pricing gets its own database and saves every request and result. | Gives an audit trail and `requestId` de-duplication, but adds a database to run, plus retention and GDPR handling for postal codes. Delivery Order already stores the confirmed price and its `pricingRequestId`. |
| **Tariffs in a database** | Prices and weight bands in tables, changed at runtime through an admin API, without a restart. | Needs tariff versioning (which price applied when), validation of every change and an admin path with access control. |

## Consequences

- Rule order drives behaviour, so it is tested.
- Historical order prices are unaffected by tariff changes, because Delivery Order stores the confirmed price.
- A tariff change needs new configuration and a restart (no code release). Pricing keeps no price history: Delivery
  Order holds the only record of a confirmed price and the `pricingRequestId` that produced it.
- Pricing scales horizontally with no shared state, and calling it twice is harmless. ADR-0001 (concurrent duplicates may
  both call Pricing) and ADR-0002 (retrying a Pricing call is safe) rely on this.
