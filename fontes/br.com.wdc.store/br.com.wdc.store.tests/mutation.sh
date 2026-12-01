#!/usr/bin/env bash
#
# Mutation testing (PIT): changes to the code that the tests would not notice. The tests of this module cover the
# framework and the store's modules, beside each module's own tests, so every one of them is mutated — which the Maven plugin cannot do across
# groupIds — through PIT's command line, on the classes each module compiled.
#
# Usage (from anywhere; needs a `mvn install` of fontes/ first):
#   ./mutation.sh                                  # every framework and store class
#   ./mutation.sh 'br.com.wdc.framework.jooq.*'    # the classes matching the globs (comma separated)
#
# Report: target/pit-reports/index.html (and mutations.csv). The generated properties (*Properties) stay out: their
# random samples would kill a mutant one run and not the next. PIT_THREADS sets the threads (default 6).
set -euo pipefail

TESTS_DIR="$(cd "$(dirname "$0")" && pwd)"
FONTES_DIR="$(cd "$TESTS_DIR/../.." && pwd)"
TARGETS="${1:-br.com.wdc.*}"
PIT_VERSION=1.20.4
M2="${MAVEN_REPO:-$HOME/.m2/repository}"
export JAVA_HOME="${JAVA25_HOME:-${JAVA_HOME:-}}"

cd "$TESTS_DIR"
mvn -q -o test-compile dependency:build-classpath -Dmdep.outputFile=target/test-classpath.txt -Dmdep.includeScope=test \
  >/dev/null

# The project's own jars, on the classpath, are swapped for the classes their modules compiled: those are what PIT
# mutates, with the sources beside them for the report.
MODULES="$TESTS_DIR/target/modules.txt"
: > "$MODULES"
while IFS= read -r pom; do
  artifact="$(sed '/<parent>/,/<\/parent>/d' "$pom" | sed -n 's:.*<artifactId>\(.*\)</artifactId>.*:\1:p' | head -1)"
  [ -n "$artifact" ] && echo "$artifact $(dirname "$pom")" >> "$MODULES"
done < <(find "$FONTES_DIR" -name pom.xml -not -path '*/target/*' -not -path '*/node_modules/*')
module_of() { awk -v a="$1" '$1 == a { print $2; exit }' "$MODULES"; }

CLASSPATH="$TESTS_DIR/target/test-classes:$TESTS_DIR/target/classes"
MUTABLE=()
SOURCES=()
IFS=':' read -ra ENTRIES < target/test-classpath.txt || true # no newline at its end
for entry in "${ENTRIES[@]}"; do
  artifact="$(basename "$(dirname "$(dirname "$entry")")")"
  module="$(module_of "$artifact")"
  if [ -n "$module" ] && [ -d "$module/target/classes" ]; then
    CLASSPATH="$CLASSPATH:$module/target/classes"
    # the module's own tests count too
    [ -d "$module/target/test-classes" ] && CLASSPATH="$CLASSPATH:$module/target/test-classes"
    MUTABLE+=("$module/target/classes")
    SOURCES+=("$module/src/main/java")
  else
    CLASSPATH="$CLASSPATH:$entry"
  fi
done
for jar in "org/pitest/pitest/$PIT_VERSION/pitest-$PIT_VERSION.jar" \
  "org/pitest/pitest-entry/$PIT_VERSION/pitest-entry-$PIT_VERSION.jar" \
  "org/pitest/pitest-command-line/$PIT_VERSION/pitest-command-line-$PIT_VERSION.jar" \
  "org/pitest/pitest-junit5-plugin/1.2.3/pitest-junit5-plugin-1.2.3.jar" \
  "org/junit/platform/junit-platform-launcher/1.14.4/junit-platform-launcher-1.14.4.jar"; do
  CLASSPATH="$CLASSPATH:$M2/$jar"
done

join() { local IFS=,; echo "$*"; }

# Generated code (the jOOQ schema, the UI text catalog, the design tokens) is not mutated: its generators are tested
GENERATED='br.com.wdc.store.persistence.impl.scheme.*,br.com.wdc.store.i18n.*,br.com.wdc.store.design.*'


"$JAVA_HOME/bin/java" -cp "$CLASSPATH" org.pitest.mutationtest.commandline.MutationCoverageReport \
  --classPath "$CLASSPATH" \
  --mutableCodePaths "$(join "${MUTABLE[@]}")" \
  --sourceDirs "$(join "${SOURCES[@]}")" \
  --targetClasses "$TARGETS" \
  --targetTests 'br.com.wdc.*' \
  --excludedTestClasses '*Properties' \
  --excludedClasses "$GENERATED" \
  --threads "${PIT_THREADS:-6}" \
  --outputFormats HTML,CSV \
  --reportDir "$TESTS_DIR/target/pit-reports" \
  --timestampedReports=false \
  --jvmArgs '-ea,-Djava.awt.headless=true' \
  --failWhenNoMutations=false
