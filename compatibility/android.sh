#!/usr/bin/env bash
# Run A3 and today's Android package stores against the same disposable DataStore files.
set -euo pipefail
cd "$(dirname "$0")/.."
baseline=$(python3 -c 'import json; print(json.load(open("compatibility/matrix.json"))["androidUpgrade"]["baseline"])')
export GIT_NO_LAZY_FETCH=1
if [[ ! "$baseline" =~ ^[0-9a-f]{40}$ ]] || ! git cat-file -e "$baseline^{commit}" 2>/dev/null; then
    echo "Missing Android compatibility baseline $baseline. Use a full clone (checkout fetch-depth: 0)." >&2
    exit 1
fi
work=$(mktemp -d)
trap 'rm -r -- "$work"' EXIT
export B5_TEST_SOURCES="$work/kotlin"
export B5_TEST_BUILD="$work/datastore"
mkdir -p "$B5_TEST_SOURCES"
# Relocate only the Kotlin package and import to avoid name collisions in the test JVM.
for file in datastore/{RvpArchive,HomePackage,HomePackageStore}.kt model/HomeLayoutConfig.kt; do
    module=${file%/*}
    git show "$baseline:core/$module/src/main/kotlin/com/github/gwx90/revenera/core/$file" |
        sed -E 's/^(package|import) com\.github\.gwx90\.revenera\.core\.(datastore$|model)/\1 legacy.\2/' \
        > "$B5_TEST_SOURCES/${file##*/}"
done
# A3's package store also calls this one-line extension from the preferences module.
echo 'package legacy.datastore' > "$B5_TEST_SOURCES/Utf8.kt"
git show "$baseline:core/datastore/src/main/kotlin/com/github/gwx90/revenera/core/datastore/ImplicitDataStore.kt" |
    sed -n '/^internal fun String\.fitsUtf8(/p' >> "$B5_TEST_SOURCES/Utf8.kt"
cp compatibility/HomeCompatibilityTest.kt "$B5_TEST_SOURCES/"
cat > "$work/test.init.gradle" <<'GRADLE'
gradle.beforeProject { p ->
    if (p.path == ':core:datastore') {
        // Never mix relocated classes with regular unit tests or another checkout's Kotlin cache.
        p.layout.buildDirectory.set(p.file(System.getenv('B5_TEST_BUILD')))
        p.plugins.withId('com.android.library') {
            p.android.sourceSets.getByName('test').kotlin.directories.add(System.getenv('B5_TEST_SOURCES'))
            p.tasks.withType(org.gradle.api.tasks.testing.Test).configureEach {
                def matrix = p.rootProject.file('compatibility/matrix.json')
                inputs.file(matrix)
                systemProperty 'compatibility.matrix', matrix.absolutePath
            }
        }
    }
}
GRADLE
status=0
./gradlew "$@" -I "$work/test.init.gradle" :core:datastore:testDebugUnitTest \
    --tests '*HomeCompatibilityTest' --tests '*HomePackageStoreTest' --tests '*HomeLayoutMigrationTest' || status=$?
for dir in test-results reports/tests; do
    src="$B5_TEST_BUILD/$dir/testDebugUnitTest"
    if [[ -d "$src" ]]; then
        dst="core/datastore/build/${dir%%/*}/compatibility"
        mkdir -p "$dst"
        cp -R "$src/." "$dst/"
    fi
done
if ((status != 0)); then exit "$status"; fi
# Gradle accepts a combined filter even when one of its three classes is missing.
python3 - "$B5_TEST_BUILD/test-results/testDebugUnitTest" <<'PY'
import sys
from pathlib import Path
from xml.etree import ElementTree

reports = Path(sys.argv[1])
for suite in ["HomeCompatibilityTest", "HomePackageStoreTest", "HomeLayoutMigrationTest"]:
    file = reports / f"TEST-com.github.gwx90.revenera.core.datastore.{suite}.xml"
    report = ElementTree.parse(file).getroot()
    if int(report.attrib["tests"]) < 1 or any(int(report.attrib[k]) for k in ("skipped", "errors", "failures")):
        raise SystemExit(f"{suite}: incomplete run, see {file}")
    print(suite, report.attrib["tests"], "passed")
PY
