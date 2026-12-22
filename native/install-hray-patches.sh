#!/usr/bin/env bash
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
printf '%s\n' 'Hray — установка патчей Xray-core' \
  '1. Подготовить исходники с патчами (Xray-core, libXray, x/net)' \
  '2. Собрать Xray для Linux amd64 (Intel/AMD)' \
  '3. Собрать Xray для Linux arm64' \
  '4. Собрать Android-библиотеку libXray.aar' \
  '0. Выход'

while true; do
  printf 'Вариант [1]: '
  IFS= read -r choice || exit 1
  case "$choice" in
    1|'') target=sources; artifact=; break ;;
    2) target=linux-amd64; artifact=xray-chimera; break ;;
    3) target=linux-arm64; artifact=xray-chimera; break ;;
    4) target=android; artifact=libXray.aar; break ;;
    0) exit 0 ;;
    *) printf 'Введите число от 0 до 4.\n' ;;
  esac
done

if [[ "$target" = android ]]; then
  for variable in JAVA_HOME ANDROID_HOME ANDROID_NDK_HOME; do
    if [[ -z "${!variable:-}" || ! -d "${!variable}" ]]; then
      printf 'Для сборки Android задайте %s. См. native/README.md.\n' "$variable" >&2
      exit 1
    fi
  done
fi

default="$PWD/hray-patched"
while true; do
  printf 'Новый каталог для результата [%s]: ' "$default"
  IFS= read -r dest || exit 1
  dest="${dest:-$default}"
  case "$dest" in
    /*) ;;
    '~/'*) dest="$HOME/${dest:2}" ;;
    *) dest="$PWD/$dest" ;;
  esac
  if [[ ! -e "$dest" && ! -L "$dest" ]]; then
    break
  fi
  printf 'Этот путь уже занят. Укажите другой каталог.\n'
done

printf 'Скачать закреплённые версии и применить патчи? [д/N]: '
IFS= read -r confirm || exit 1
case "$confirm" in
  д|Д|да|Да|ДА|y|Y|yes|Yes|YES) ;;
  *) printf 'Отменено.\n'; exit 0 ;;
esac

export HRAY_BUILD_TARGET="$target" HRAY_BUILD_SAME_STACK=0
if [[ "$target" = sources ]]; then
  exec bash "$root/build-hray-libxray.sh" "$dest"
fi

mkdir -- "$dest"
dest="$(cd "$dest" && pwd -P)"
TMPDIR="$dest" bash "$root/build-hray-libxray.sh" "$dest/$artifact"
printf 'Готово: %s/%s\n' "$dest" "$artifact"
