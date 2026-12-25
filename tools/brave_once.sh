#!/bin/bash
export PYTHONUNBUFFERED=1
set -x
repo=https://brave-browser-apk-release.s3.brave.com/fdroid/repo
curl -fsSL $repo/index-v1.json -o /tmp/index.json
name=$(python3 - <<'P'
import json
p=json.load(open('/tmp/index.json'))['packages']['com.brave.browser']
fit=[a for a in p if 'x86_64' in a.get('nativecode',[])]
print(max(fit,key=lambda a:a['versionCode'])['apkName'])
P
) || python3 -c "import json;[print(k,a['apkName'],a.get('nativecode')) for k,v in json.load(open('/tmp/index.json'))['packages'].items() for a in v[:4]]"
curl -fsSL "$repo/$name" -o /tmp/brave.apk
adb install /tmp/brave.apk
adb root; sleep 5; adb wait-for-device
adb shell "echo 'chrome --disable-fre --no-default-browser-check --no-first-run' > /data/local/tmp/chrome-command-line; chmod 644 /data/local/tmp/chrome-command-line"
adb shell am set-debug-app --persistent com.brave.browser
adb shell pm grant com.brave.browser android.permission.POST_NOTIFICATIONS
python3 tools/app_test.py app/build/outputs/apk/preview/app-preview.apk screenshots com.brave.browser
