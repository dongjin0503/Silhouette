#!/usr/bin/env bash
# 이상형 매칭 개선 전·후 측정 실행
#  준비: PostgreSQL 16 (bench/bench@localhost:5432/bench), 백엔드 컴파일(./mvnw -q compile)
#  사용: ./run.sh            → 전체 측정 (약 10분)
#        ./run.sh time|equiv|quality|load → 한 가지만
set -euo pipefail
cd "$(dirname "$0")"
ROOT=../../../..
PG_JAR=$(find ~/.m2 -name 'postgresql-42*.jar' | head -1)
CP="$ROOT/backend/target/classes:$PG_JAR"
export PGPASSWORD=bench
psql -h localhost -U bench -d bench -q -f 01_schema_pg.sql 2>/dev/null
psql -h localhost -U bench -d bench -q -f 02_data_pg.sql
mkdir -p build
javac -d build -cp "$CP" IdealMatchingBenchmark.java
java -Xmx4g -Donly="${1:-all}" -cp "build:$CP" IdealMatchingBenchmark .
