
#!/usr/bin/env bash
# Linux build helper for the Agentic Document Extraction project.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$ROOT"

TASK="${1:-help}"
if [[ $# -gt 0 ]]; then shift; fi
REST=("$@")

JAVA="${JAVA:-java}"
JAVAC="${JAVAC:-javac}"

LIB="$ROOT/lib"
ANTLR="$LIB/antlr4-4.13.2-complete.jar"

RUNTIME_JARS=(
  "$LIB/antlr4-4.13.2-complete.jar"
  "$LIB/pdfbox-3.0.3.jar"
  "$LIB/pdfbox-io-3.0.3.jar"
  "$LIB/fontbox-3.0.3.jar"
  "$LIB/commons-logging-1.3.4.jar"
  "$LIB/postgresql-42.7.5.jar"
)

TEST_JARS=(
  "$LIB/junit-4.13.2.jar"
  "$LIB/hamcrest-core-1.3.jar"
)

BUILD="$ROOT/build"
CLASSES="$BUILD/classes"
TEST_CLASSES="$BUILD/test-classes"
GEN_DIR="$BUILD/gen/docagent/dsl/gen"

CP="$(IFS=:; echo "${RUNTIME_JARS[*]}")"

check_dependencies() {
  for file in "$ANTLR" "${RUNTIME_JARS[@]}" "${TEST_JARS[@]}"; do
    if [[ ! -f "$file" ]]; then
      echo "Missing dependency: $file" >&2
      exit 1
    fi
  done
}

generate() {
  check_dependencies
  mkdir -p "$GEN_DIR"

  "$JAVA" -jar "$ANTLR" \
    -Dlanguage=Java \
    -visitor \
    -no-listener \
    -package docagent.dsl.gen \
    -Xexact-output-dir \
    -o "$GEN_DIR" \
    "$ROOT/grammar/DocPolicy.g4"

  echo "Generated parser in $GEN_DIR"
}

compile() {
  local out_dir="$1"
  local classpath="$2"
  shift 2

  rm -rf "$out_dir"
  mkdir -p "$out_dir"

  local files=()
  for dir in "$@"; do
    if [[ -d "$dir" ]]; then
      while IFS= read -r -d '' file; do
        files+=("$file")
      done < <(find "$dir" -type f -name '*.java' -print0)
    fi
  done

  if [[ ${#files[@]} -eq 0 ]]; then
    echo "No Java source files found." >&2
    exit 1
  fi

  "$JAVAC" -encoding UTF-8 \
    -d "$out_dir" \
    -cp "$classpath" \
    "${files[@]}"
}

build() {
  generate
  compile "$CLASSES" "$CP" \
    "$ROOT/src/main/java" \
    "$BUILD/gen"

  echo "Compiled into $CLASSES"
}

test_project() {
  build

  local tcp
  tcp="$CLASSES:$(IFS=:; echo "${RUNTIME_JARS[*]}"):$(IFS=:; echo "${TEST_JARS[*]}")"

  compile "$TEST_CLASSES" "$tcp" "$ROOT/src/test/java"

  local test_names=()
  local test_root="$ROOT/src/test/java"

  while IFS= read -r -d '' file; do
    rel="${file#"$test_root"/}"
    name="${rel%.java}"
    name="${name//\//.}"
    test_names+=("$name")
  done < <(find "$test_root" -type f -name '*Test.java' -print0 | sort -z)

  if [[ ${#test_names[@]} -eq 0 ]]; then
    echo "No JUnit test classes found." >&2
    exit 1
  fi

  "$JAVA" -ea \
    -cp "$TEST_CLASSES:$tcp" \
    org.junit.runner.JUnitCore \
    "${test_names[@]}"
}

run_app() {
  if [[ ! -f "$CLASSES/docagent/Main.class" ]]; then
    build
  fi

  local run_cp="$CLASSES:$CP"
  "$JAVA" -ea -cp "$run_cp" docagent.Main "$@"
}

case "$TASK" in
  gen)
    generate
    ;;
  build)
    build
    ;;
  test)
    test_project
    ;;
  samples)
    run_app samples "${REST[@]}"
    ;;
  run)
    run_app run "${REST[@]}"
    ;;
  serve)
    run_app serve "${REST[@]}"
    ;;
  google-auth)
    run_app google-auth "${REST[@]}"
    ;;
  google-check)
    run_app google-check "${REST[@]}"
    ;;
  db-migrate)
    run_app db-migrate "${REST[@]}"
    ;;
  contracts)
    run_app contracts "${REST[@]}"
    ;;
  check)
    if [[ ${#REST[@]} -eq 0 ]]; then
      REST=("policies/invoice.policy" "policies/contract.policy")
    fi
    run_app check "${REST[@]}"
    ;;
  clean)
    rm -rf "$BUILD"
    echo "Cleaned build directory."
    ;;
  help|*)
    cat <<'EOF'
Usage: ./dev.sh TASK [OPTIONS]

Tasks:
  gen           Generate ANTLR parser
  build         Generate parser and compile Java code
  test          Build and run all JUnit tests
  samples       Rebuild demo PDFs
  run           Run document extraction agents
  serve         Start REST server and background services
  check         Check policy files
  google-auth   Sign in to Google
  google-check  Check Gmail / Drive connection
  db-migrate    Create or upgrade PostgreSQL tables
  contracts     Check contract expiry
  clean         Remove build directory
EOF
    ;;
esac
