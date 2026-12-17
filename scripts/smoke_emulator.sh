#!/usr/bin/env bash
# Comprobación 8 de verify-apk (plan del SOW 2, 9.2): la prueba de humo de un APK en un emulador ya
# arrancado, con adb en el PATH. Lo instala, lo abre desde el lanzador como lo abriría una persona,
# espera a la pantalla de bienvenida y deja la app unos segundos más en primer plano. Guarda en la
# carpeta de salida lo que se miró (la captura, el volcado de la interfaz, la instalación y el
# registro), y el veredicto lo da `scripts/verify_release.py smoke` con eso.
#
# La pantalla de bienvenida se reconoce por su marca: el testTag "raiz-welcome" que WelcomeScreen
# expone como resource-id (testTagsAsResourceId). No depende del idioma ni de los textos.
#
#   bash scripts/smoke_emulator.sh <APK> <carpeta de salida> [carpeta de resultados de verify-apk]
#
# Sale con lo que dice verify_release.py: 0 pasa, 1 falla, 2 no se pudo hacer.
set -uo pipefail

if [ "$#" -lt 2 ]; then
  echo "Uso: bash scripts/smoke_emulator.sh <APK> <carpeta de salida> [carpeta de resultados]" >&2
  exit 2
fi
apk="$1"
out="$2"
results="${3:-}"
package="com.raiz.app"
marker="raiz-welcome"
limit=120  # segundos para llegar a la bienvenida: el primer arranque en un emulador es lento
settle=10  # segundos que sigue abierta después: un cierre justo tras pintar la pantalla también cuenta
here="$(cd "$(dirname "$0")" && pwd)"
mkdir -p "$out"

adb wait-for-device
# La pantalla, desbloqueada; y en el registro, solo esta prueba.
adb shell input keyevent 82 > /dev/null 2>&1 || true
adb logcat -b main,system,crash -c || true

# -g concede los permisos que la app pide al usar la cámara o la ubicación: ningún diálogo del
# sistema tapa la pantalla. -r, por si el emulador ya la tenía.
timeout 300 adb install -r -g "$apk" > "$out/instalacion.txt" 2>&1
install_exit=$?
cat "$out/instalacion.txt"

waited=0
: > "$out/interfaz.xml"
if [ "$install_exit" -eq 0 ]; then
  adb shell monkey -p "$package" -c android.intent.category.LAUNCHER 1 > "$out/apertura.txt" 2>&1
  start=$SECONDS
  while :; do
    waited=$((SECONDS - start))
    if timeout 30 adb shell uiautomator dump /data/local/tmp/raiz-ui.xml > /dev/null 2>&1; then
      adb exec-out cat /data/local/tmp/raiz-ui.xml > "$out/interfaz.xml" 2> /dev/null
    fi
    if grep -q "resource-id=\"$marker\"" "$out/interfaz.xml"; then
      echo "Pantalla de bienvenida a los ${waited} s"
      break
    fi
    if adb logcat -b crash -d 2> /dev/null | grep -q "Process: $package, PID"; then
      echo "La app se cerró a los ${waited} s"
      break
    fi
    if [ "$waited" -ge "$limit" ]; then
      echo "Sin pantalla de bienvenida a los ${limit} s"
      break
    fi
    sleep 2
  done
  sleep "$settle"
fi

adb exec-out screencap -p > "$out/pantalla.png" 2> /dev/null || true
adb shell pidof "$package" > "$out/pid.txt" 2> /dev/null || true
adb logcat -b crash -d > "$out/logcat-crash.txt" 2>&1 || true
adb logcat -b main,system,crash -d -v threadtime > "$out/logcat.txt" 2>&1 || true

save=()
if [ -n "$results" ]; then save=(--out "$results"); fi
python3 -I "$here/verify_release.py" smoke --install-exit "$install_exit" --install-log "$out/instalacion.txt" \
  --ui "$out/interfaz.xml" --crash-log "$out/logcat-crash.txt" --log "$out/logcat.txt" --pid "$out/pid.txt" \
  --package "$package" --marker "$marker" --waited "$waited" --settle "$settle" "${save[@]}"
