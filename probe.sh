#!/bin/bash
set +e
ROOT=$PWD
OUT=$ROOT/probe.txt
W=$ROOT/work
mkdir -p "$W"
{
  for r in 2dust/AndroidLibXrayLite XTLS/libXray SagerNet/sing-box; do
    echo "### releases $r"
    gh release list --repo "$r" --limit 4 2>&1
  done
  echo "### download aar"
  gh release download --repo 2dust/AndroidLibXrayLite --pattern '*.aar' --dir "$W/aar" 2>&1
  ls -la "$W/aar" 2>&1
  (
    cd "$W/aar" || exit 0
    mkdir x && unzip -q -o ./*.aar -d x
    echo "### aar contents"
    (cd x && find . -maxdepth 3 -type f | head -40)
    mkdir cls && unzip -q -o x/classes.jar -d cls
    echo "### classes"
    for f in $(cd cls && find . -name '*.class' | grep -v '\$' | sed 's#^\./##;s#\.class$##;s#/#.#g'); do
      echo "--- $f"
      javap -cp cls -public "$f" 2>&1
    done
  )
} > "$OUT" 2>&1
python3 - "$OUT" <<'PY'
import sys
t = open(sys.argv[1], errors='replace').read()[:60000]
t = t.replace('%', '%25').replace('\r', '%0D').replace('\n', '%0A')
print('::notice title=probe::' + t)
PY
