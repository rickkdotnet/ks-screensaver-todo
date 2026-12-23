#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
root=$PWD
sdk_ref=0c60d5fd3828d70b85b074fb0848c23528b01f57
: "${JAVA_HOME:?Set JAVA_HOME to JDK 17 or newer}"
: "${ANDROID_HOME:?Set ANDROID_HOME to an Android SDK with platform 35 and build-tools}"
version=$(python3 -c 'import json; print(json.load(open("kiosk-satellite-plugin.json"))["version"])')
if [[ $# -gt 1 || ( $# -eq 1 && "$1" != "v$version" ) ]]; then
  printf 'The release tag must match the manifest: v%s\n' "$version" >&2
  exit 1
fi
work=$(mktemp -d "${TMPDIR:-/tmp}/ks-todo-release.XXXXXX")
trap 'rm -rf -- "$work"' EXIT
curl --fail --silent --show-error --location --retry 2 --max-time 120 \
  "https://codeload.github.com/jxlarrea/kiosk-satellite-plugins/tar.gz/$sdk_ref" -o "$work/sdk.tar.gz"
mkdir "$work/sdk" "$work/classes"
tar -xzf "$work/sdk.tar.gz" -C "$work/sdk" --strip-components=1
python3 "$work/sdk/tools/build.py" "$root" --android-platform 35
classpath="dist/kiosk-plugin-sdk-1.jar:$ANDROID_HOME/platforms/android-35/android.jar"
"$JAVA_HOME/bin/javac" -cp "$classpath" -d "$work/classes" src/screensavertodo/ks/*.java tests/screensavertodo/ks/*.java
for test in TodoPluginTest RuntimeRegressionTest TimeAndFilterTest; do
  "$JAVA_HOME/bin/java" -Duser.language=nl -Duser.country=NL -cp "$work/classes:$classpath" "screensavertodo.ks.$test"
done
PYTHONPATH="$work/sdk/tools" python3 - "$version" <<'PY'
import json
from pathlib import Path
import sys
from community_plugins import validate_package

manifest = json.loads(Path('dist/kiosk-satellite-plugin.json').read_text())
package = Path('dist') / f"{manifest['id']}-{sys.argv[1]}.zip"
validate_package(package.read_bytes(), manifest)
print(f'Validated package: {package}')
PY
(cd dist && shasum -a 256 -c "screensaver-todo-$version.zip.sha256")