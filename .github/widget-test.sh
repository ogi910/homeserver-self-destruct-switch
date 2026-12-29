# Runs the widget tests and prints the screenshots to the log as text.
if [ "$BOOKLET" = true ]; then
    sh ./gradlew --no-daemon connectedDebugAndroidTest \
        -Pandroid.testInstrumentationRunnerArguments.class=kittoku.osc.remote.BookletPictures \
        -Pandroid.testInstrumentationRunnerArguments.booklet=true
    result=$?
    mkdir -p shots
    adb pull /data/local/tmp/ shots >/dev/null 2>&1
    find shots -name 'booklet_*.png' | sort | while read -r file; do
        sha256sum "$file"
        base64 -w 4000 "$file" | awk -v name="$(basename "$file")" '{ print "BOOKLET", name, NR, $0 }'
    done
    exit $result
fi

bash .github/e2e-servers.sh || exit 1
sh ./gradlew --no-daemon connectedDebugAndroidTest
result=$?

echo '=== around the VPN'
adb logcat -d | grep -E ' Vpn |ConnectivityService|SstpVpn|RemoteStop|RECORD|osc\.|remotestop' | grep -v 'AppWidget' | tail -260 | cut -c1-260
echo '=== end'
adb logcat -d | grep -E 'AppWidgetHostView|FATAL|ForegroundService|RECORD|RemoteStop' | tail -60

sudo journalctl -u ssh --no-pager | tail -15

mkdir -p shots
adb pull /data/local/tmp/ shots >/dev/null 2>&1
pip install --quiet --break-system-packages pillow 2>/dev/null
python3 - <<'PY'
import base64, glob, io, os
from PIL import Image
for path in sorted(glob.glob('shots/**/widget_*.png', recursive=True)):
    image = Image.open(path).convert('RGB')
    w, h = image.size
    image = image.crop((0, h // 2 - w * 3 // 5, w, h // 2 + w * 3 // 5))
    image.thumbnail((400, 540))
    data = io.BytesIO()
    image.save(data, 'JPEG', quality=80)
    print('SHOT', os.path.basename(path), base64.b64encode(data.getvalue()).decode())
PY
python3 - <<'PY'
import base64, glob, io, os
from PIL import Image
for path in sorted(glob.glob('shots/**/screen_*.png', recursive=True)):
    image = Image.open(path).convert('RGB')
    image.thumbnail((400, 900))
    data = io.BytesIO()
    image.save(data, 'JPEG', quality=60)
    text = base64.b64encode(data.getvalue()).decode()
    for i in range(0, len(text), 4000): # long lines can be lost from the log
        print('SCREEN', os.path.basename(path), i // 4000, text[i:i + 4000], flush=True)
PY
python3 - <<'PY'
import glob, xml.etree.ElementTree as E
for path in glob.glob('app/build/outputs/androidTest-results/**/*.xml', recursive=True):
    for case in E.parse(path).iter('testcase'):
        bad = case.find('failure')
        print('CASE', case.get('name'), 'ok' if bad is None else 'FAILED ' + (bad.text or '')[:600])
PY
exit $result
