#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../backend"
./mvnw spring-boot:run -Dspring-boot.run.jvmArguments="-Xmx512m"
