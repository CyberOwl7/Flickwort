export PYTHONUNBUFFERED=1
apk=app/build/outputs/apk/preview/app-preview.apk
python3 tools/app_test.py $apk screenshots; a=$?
bash tools/brave_once.sh 2>&1; b=$?
for f in screenshots/failed-*.png; do echo "--- $f"; python3 -c "
import sys,subprocess
subprocess.run(['convert',sys.argv[1],'-resize','25%','-quality','60','/tmp/s.jpg'])"  $f; base64 -w0 /tmp/s.jpg; echo; done
python3 tools/smoke_test.py $apk screenshots; c=$?
echo "apps $a brave $b smoke $c"; exit $((a+b+c))
