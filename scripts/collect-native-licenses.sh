#!/usr/bin/env bash
# PocketCube Server: APK に同梱する通信の部品（libdatachannel-java.so）に入っているソフトの
# ライセンス本文を、app/src/main/assets/licenses/ に集める（アプリの「オープンソースライセンス」→「全文を見る」で読める）。
#
# build-libdatachannel-android.sh の最後で自動で呼ばれる。前にビルドしたときの作業フォルダ（.native-build）が
# 残っていれば、これだけ単独で実行しても集められる:
#   bash scripts/collect-native-licenses.sh
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
work="${WORK_DIR:-${root}/.native-build}"
dest="${root}/app/src/main/assets/licenses"
lds="${work}/libdatachannel-java"
ldc="${lds}/jni/libdatachannel"

[ -d "${lds}" ] || { echo "×× ${lds} がありません。先に scripts/build-libdatachannel-android.sh を実行してください" >&2; exit 1; }

first() { for f in "$@"; do [ -f "${f}" ] && { echo "${f}"; return 0; }; done; return 1; }
put() { # 名前 候補...
    local name="$1"; shift
    local f
    if f="$(first "$@")"; then
        cp "${f}" "${dest}/${name}.txt"
        echo "  ${name}: $(basename "${f}")"
    else
        echo "  ※ ${name} のライセンスのファイルが見つかりませんでした" >&2
        missing=1
    fi
}

missing=0
mkdir -p "${dest}"
echo "ライセンスの本文を ${dest} に集めます"
put "libdatachannel-java" "${lds}/LICENSE" "${lds}/LICENSE.md" "${lds}/LICENSE.txt"
put "libdatachannel" "${ldc}/LICENSE" "${ldc}/LICENSE.md"
put "libjuice" "${ldc}/deps/libjuice/LICENSE" "${ldc}/deps/libjuice/LICENSE.md"
put "usrsctp" "${ldc}/deps/usrsctp/LICENSE.md" "${ldc}/deps/usrsctp/LICENSE"
put "libsrtp" "${ldc}/deps/libsrtp/LICENSE" "${ldc}/deps/libsrtp/LICENSE.md"
put "plog" "${ldc}/deps/plog/LICENSE" "${ldc}/deps/plog/LICENSE.md"
put "nlohmann-json" "${ldc}/deps/json/LICENSE.MIT" "${ldc}/deps/json/LICENSE" "${ldc}/deps/json/LICENSE.md"
mbed="$(ls -d "${work}"/mbedtls-* 2>/dev/null | grep -v '\.tar' | sort -V | tail -n 1 || true)"
put "mbedtls" "${mbed}/LICENSE"
if [ "${missing}" -ne 0 ]; then
    echo "見つからなかったものは、THIRD_PARTY_NOTICES.md にあるソースの場所から手で入れてください" >&2
fi
echo "できました（$(ls "${dest}" | wc -l | tr -d ' ') 個）"
