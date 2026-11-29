#!/bin/bash
# Скачивает ядро Xray (libv2ray.aar) в app/libs. Нужен для сборки в Android Studio.
set -e
mkdir -p app/libs
URL="https://github.com/2dust/AndroidLibXrayLite/releases/latest/download/libv2ray.aar"
curl -L --fail -o app/libs/libv2ray.aar "$URL"
echo "Готово: app/libs/libv2ray.aar"
