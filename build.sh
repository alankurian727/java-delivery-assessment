#!/usr/bin/env bash
# Builds and tests both services, one after the other, each with its own Maven wrapper.
# Without arguments it runs "clean verify"; other Maven goals can be passed, for example: ./build.sh spotless:apply
set -euo pipefail
cd "$(dirname "$0")"

if [ "$#" -eq 0 ]; then
  set -- clean verify
fi

for service in delivery-order-api pricing-eligibility-api; do
  echo "==> $service: ./mvnw $*"
  (cd "$service" && ./mvnw "$@")
done
