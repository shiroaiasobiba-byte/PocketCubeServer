#!/usr/bin/env bash
#
# PocketCube Server: 統合版（PowerNukkitX）の通信の部品 libdatachannel-java.so を Android 用にビルドする。
#
# なぜ要るか:
#   統合版 26.60 以降は NetherNet（WebRTC）でしかつなげない。PowerNukkitX はその部品
#   dev.opencollab:libdatachannel-java（opencollab-incubator の改造版）を使うが、
#   配布されているのはパソコン用（Linux / macOS / Windows）だけで、Android 用が無い。
#   JNI の関数表は Java 側のクラスから作られるので、PowerNukkitX に入っている版と
#   同じコミットからビルドしないと、起動時に UnsatisfiedLinkError で止まる（1.1.0-dev3 で起きた）。
#
# やること:
#   1. PowerNukkitX のリリースが使う libdatachannel の版（例 0.24.6.0-20261023.142230-9）を読む
#   2. その日時（UTC）より前の、改造版リポジトリの最後のコミットを選ぶ
#   3. TLS に mbedTLS を使って、NDK で arm64-v8a 向けにビルドする（OpenSSL より手順が少ない）
#   4. PowerNukkitX の jar の native メソッドが、できた .so に全部あるか確かめる
#   5. app/src/main/jniLibs/arm64-v8a/libdatachannel-java.so に置く（APK に入る）
#
# 使い方（Mac、PocketCubeServer のフォルダで）:
#   bash scripts/build-libdatachannel-android.sh
#   PNX_TAG=3.0.8 / LDS_COMMIT=<コミット> / ANDROID_NDK_ROOT=... などで上書きできる
#
# 要るもの: Android Studio の SDK Manager で入れる「NDK (Side by side)」と「CMake」、git、
#           Android Studio に付いている Java（JBR）、ネット接続。詳しくは docs/BUILD_NATIVE_ANDROID.md

set -euo pipefail

PNX_TAG="${PNX_TAG:-3.0.8}"
MBEDTLS_VERSION="${MBEDTLS_VERSION:-3.6.8}"
ABI="arm64-v8a"
API_LEVEL="21"

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
work="${WORK_DIR:-${root}/.native-build}"
out="${root}/app/src/main/jniLibs/${ABI}/libdatachannel-java.so"
sdk="${ANDROID_HOME:-${HOME}/Library/Android/sdk}"

say() { printf '\n==> %s\n' "$*"; }
die() { printf '\n×× %s\n' "$*" >&2; exit 1; }
newest() { ls -d "$1"/* 2>/dev/null | sort -V | tail -n 1 || true; }

# ---- 道具を探す ----
ndk="${ANDROID_NDK_ROOT:-${ANDROID_NDK_HOME:-}}"
[ -n "${ndk}" ] || ndk="$(newest "${sdk}/ndk")"
[ -n "${ndk}" ] && [ -f "${ndk}/build/cmake/android.toolchain.cmake" ] \
    || die "NDK が見つかりません。Android Studio → Settings → Languages & Frameworks → Android SDK → SDK Tools で「NDK (Side by side)」を入れてください"

cmake_dir="$(newest "${sdk}/cmake")"
CMAKE="${CMAKE:-${cmake_dir:+${cmake_dir}/bin/}cmake}"
NINJA="${NINJA:-${cmake_dir:+${cmake_dir}/bin/}ninja}"
command -v "${CMAKE}" >/dev/null 2>&1 || die "CMake が見つかりません。SDK Tools で「CMake」を入れてください"
command -v "${NINJA}" >/dev/null 2>&1 || die "ninja が見つかりません（SDK Tools の CMake に入っています）"
command -v git >/dev/null 2>&1 || die "git が見つかりません。ターミナルで xcode-select --install を実行してください"

if [ -z "${JAVA_HOME:-}" ]; then
    for j in "/Applications/Android Studio.app/Contents/jbr/Contents/Home" "/Applications/Android Studio.app/Contents/jre/Contents/Home"; do
        [ -x "${j}/bin/java" ] && export JAVA_HOME="${j}" && break
    done
fi
[ -n "${JAVA_HOME:-}" ] && [ -x "${JAVA_HOME}/bin/javap" ] || die "Java が見つかりません。JAVA_HOME を Android Studio の jbr にしてください"

jobs="$(sysctl -n hw.ncpu 2>/dev/null || nproc 2>/dev/null || echo 4)"
nm="$(ls "${ndk}"/toolchains/llvm/prebuilt/*/bin/llvm-nm | head -n 1)"

echo "NDK:   ${ndk}"
echo "CMake: ${CMAKE}"
echo "Java:  ${JAVA_HOME}"
mkdir -p "${work}"
cd "${work}"

# できた .so に、ビルドした人のフォルダ名（ユーザー名）が残らないようにする（公開するため）。
# 下の cmake の2回に CMAKE_C_FLAGS / CMAKE_CXX_FLAGS で渡す（NDK の指定はこれに足される）。
map="-ffile-prefix-map=${HOME}=/build -ffile-prefix-map=${work}=/build/native"

# ---- 1. PowerNukkitX が使う版を読む ----
say "PowerNukkitX ${PNX_TAG} が使う libdatachannel の版を調べます"
toml="$(curl -fsSL "https://raw.githubusercontent.com/PowerNukkitX/PowerNukkitX/${PNX_TAG}/gradle/libs.versions.toml")" \
    || die "PowerNukkitX ${PNX_TAG} の libs.versions.toml を取れませんでした"
lds_version="$(printf '%s\n' "${toml}" | sed -n 's/^dev-opencollab-libdatachannel *= *"\([^"]*\)".*/\1/p' | head -n 1)"
[ -n "${lds_version}" ] || die "libdatachannel の版が見つかりませんでした"
echo "版: ${lds_version}"

# ---- 2. コミットを選ぶ ----
if [ ! -d libdatachannel-java/.git ]; then
    say "改造版 libdatachannel-java を取ってきます"
    git clone https://github.com/opencollab-incubator/libdatachannel-java.git
fi
cd libdatachannel-java
git fetch -q origin
if [ -z "${LDS_COMMIT:-}" ]; then
    # 0.24.6.0-20261023.142230-9 → 2026-10-23 14:22:30 UTC（スナップショットを公開した時刻）
    stamp="$(printf '%s\n' "${lds_version}" | sed -n 's/.*-\([0-9]\{8\}\)\.\([0-9]\{6\}\)-[0-9]*$/\1\2/p')"
    [ -n "${stamp}" ] || die "版に日時が入っていません（${lds_version}）。LDS_COMMIT=<コミット> を指定してください"
    when="${stamp:0:4}-${stamp:4:2}-${stamp:6:2}T${stamp:8:2}:${stamp:10:2}:${stamp:12:2}Z"
    LDS_COMMIT="$(git rev-list -1 --first-parent --before="${when}" origin/main)"
    [ -n "${LDS_COMMIT}" ] || die "${when} より前のコミットが見つかりませんでした"
    echo "選んだコミット: ${LDS_COMMIT}（${when} より前の最後のもの）"
fi
git checkout -q --force "${LDS_COMMIT}"
git submodule sync -q --recursive
git submodule update -q --init --recursive
git log -1 --format='  %h %ci %s'

# ---- 3a. JNI の表を Java のクラスから作る ----
say "JNI の表を作ります（Gradle で Java をコンパイル）"
rm -rf jni/generated
./gradlew --no-daemon -q compileJava || die "compileJava に失敗しました"
[ -f jni/generated/jni-c-to-java.c ] || die "jni/generated ができませんでした"

# ---- 3b. mbedTLS ----
cd "${work}"
if [ ! -f "prefix/lib/libmbedtls.a" ]; then
    say "mbedTLS ${MBEDTLS_VERSION} をビルドします"
    if [ ! -d "mbedtls-${MBEDTLS_VERSION}" ]; then
        curl -fL --retry 3 -o "mbedtls-${MBEDTLS_VERSION}.tar.bz2" \
            "https://github.com/Mbed-TLS/mbedtls/releases/download/mbedtls-${MBEDTLS_VERSION}/mbedtls-${MBEDTLS_VERSION}.tar.bz2" \
            || die "mbedTLS を取れませんでした。MBEDTLS_VERSION=3.6.x の別の版を指定してください"
        tar xjf "mbedtls-${MBEDTLS_VERSION}.tar.bz2"
    fi
    # WebRTC のメディアの鍵交換（DTLS-SRTP）は既定で切られているので入れる
    cfg="mbedtls-${MBEDTLS_VERSION}/include/mbedtls/mbedtls_config.h"
    grep -q '^#define MBEDTLS_SSL_DTLS_SRTP' "${cfg}" || sed -i.orig 's|^//#define MBEDTLS_SSL_DTLS_SRTP|#define MBEDTLS_SSL_DTLS_SRTP|' "${cfg}"
    grep -q '^#define MBEDTLS_SSL_DTLS_SRTP' "${cfg}" || die "mbedTLS の設定（DTLS-SRTP）を書き換えられませんでした"
    "${CMAKE}" -S "mbedtls-${MBEDTLS_VERSION}" -B build/mbedtls -G Ninja -DCMAKE_MAKE_PROGRAM="${NINJA}" \
        -DCMAKE_TOOLCHAIN_FILE="${ndk}/build/cmake/android.toolchain.cmake" \
        -DANDROID_ABI="${ABI}" -DANDROID_PLATFORM="android-${API_LEVEL}" \
        -DCMAKE_C_FLAGS="${map}" -DCMAKE_CXX_FLAGS="${map}" \
        -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX="${work}/prefix" \
        -DENABLE_TESTING=OFF -DENABLE_PROGRAMS=OFF \
        -DUSE_SHARED_MBEDTLS_LIBRARY=OFF -DUSE_STATIC_MBEDTLS_LIBRARY=ON
    "${CMAKE}" --build build/mbedtls --target install --parallel "${jobs}"
fi

# ---- 3c. libdatachannel-java ----
# Android(bionic) は glibc ではないので musl 用の分岐に入るが、pthread_*_default_np が無くてコンパイルできない。
# bionic の既定スタックは 1MiB あり、この対策は要らないので、条件から外す。
initcpp="libdatachannel-java/jni/src/init.cpp"
if grep -q 'defined(__linux__) && !defined(__GLIBC__)' "${initcpp}"; then
    sed -i.orig 's/defined(__linux__) && !defined(__GLIBC__)/defined(__linux__) \&\& !defined(__GLIBC__) \&\& !defined(__ANDROID__)/' "${initcpp}"
fi
say "libdatachannel-java を Android（${ABI}）向けにビルドします（数分〜十数分）"
bdir="${work}/build/ldc-${ABI}"
rm -rf "${bdir}"
"${CMAKE}" -S libdatachannel-java/jni -B "${bdir}" -G Ninja -DCMAKE_MAKE_PROGRAM="${NINJA}" \
    -DCMAKE_POLICY_VERSION_MINIMUM=3.5 \
    -DCMAKE_TOOLCHAIN_FILE="${ndk}/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI="${ABI}" -DANDROID_PLATFORM="android-${API_LEVEL}" -DANDROID_STL=c++_static \
    -DCMAKE_C_FLAGS="${map}" -DCMAKE_CXX_FLAGS="${map}" \
        -DCMAKE_BUILD_TYPE=Release -DPROJECT_VERSION="${lds_version}" \
    -DUSE_MBEDTLS=ON -DCMAKE_PREFIX_PATH="${work}/prefix" \
    -DMbedTLS_INCLUDE_DIR="${work}/prefix/include" \
    -DMbedTLS_LIBRARY="${work}/prefix/lib/libmbedtls.a" \
    -DMbedCrypto_LIBRARY="${work}/prefix/lib/libmbedcrypto.a" \
    -DMbedX509_LIBRARY="${work}/prefix/lib/libmbedx509.a"
"${CMAKE}" --build "${bdir}" --target datachannel-java --parallel "${jobs}"
so="${bdir}/libdatachannel-java.so"
[ -f "${so}" ] || die "libdatachannel-java.so ができませんでした"

# ---- 4. PowerNukkitX の jar と見比べる ----
say "PowerNukkitX ${PNX_TAG} の jar と、関数がそろっているか見比べます"
jar="${work}/powernukkitx-${PNX_TAG}.jar"
if [ ! -f "${jar}" ]; then
    url="$(curl -fsSL "https://api.github.com/repos/PowerNukkitX/PowerNukkitX/releases/tags/${PNX_TAG}" \
        | grep -o '"browser_download_url": *"[^"]*\.jar"' | grep -v -e sources -e javadoc | head -n 1 | sed 's/.*"\(http[^"]*\)"/\1/' || true)"
    [ -n "${url}" ] || die "PowerNukkitX ${PNX_TAG} の jar の場所が分かりませんでした"
    curl -fL --retry 3 -o "${jar}" "${url}"
fi
classes="$(unzip -Z1 "${jar}" 'tel/schich/libdatachannel/*.class' 2>/dev/null | sed 's/\.class$//' | tr '/' '.' || true)"
[ -n "${classes}" ] || die "jar の中に tel.schich.libdatachannel のクラスがありません"
exports="$("${nm}" -D --defined-only "${so}" | awk '{print $NF}' | grep '^Java_' || true)"
missing=0; total=0
for c in ${classes}; do
    natives="$("${JAVA_HOME}/bin/javap" -p -cp "${jar}" "${c}" 2>/dev/null | grep ' native ' | sed 's/(.*//' | awk '{print $NF}' | sort -u || true)"
    for m in ${natives}; do
        total=$((total + 1))
        mc="$(printf '%s' "${c}" | sed 's/_/_1/g; s/\$/_00024/g; s/\./_/g')"
        mm="$(printf '%s' "${m}" | sed 's/_/_1/g')"
        if ! printf '%s\n' "${exports}" | grep -Eq "^Java_${mc}_${mm}(__|\$)"; then
            echo "  足りない: ${c}.${m}"
            missing=$((missing + 1))
        fi
    done
done
echo "native メソッド ${total} 個中、足りないもの ${missing} 個"
if [ "${missing}" -ne 0 ]; then
    die "版が合っていません。上の「足りない」を送ってください（LDS_COMMIT=<別のコミット> で試すこともできます）"
fi

# ---- 5. アプリに入れる ----
mkdir -p "$(dirname "${out}")"
cp "${so}" "${out}"
cat > "$(dirname "${out}")/libdatachannel-java.BUILD-INFO.txt" <<INFO
PowerNukkitX ${PNX_TAG} / libdatachannel-java ${lds_version}
opencollab-incubator/libdatachannel-java @ ${LDS_COMMIT}
mbedTLS ${MBEDTLS_VERSION} / NDK $(basename "${ndk}") / ${ABI} / android-${API_LEVEL}
built $(date -u +%Y-%m-%dT%H:%M:%SZ)
INFO
# 同梱する部品のライセンスの本文をアプリに入れる
WORK_DIR="${work}" bash "${root}/scripts/collect-native-licenses.sh" || echo "※ ライセンスの本文を集められませんでした"
say "できました: ${out}（$(du -h "${out}" | cut -f1)）"
echo "Android Studio でアプリをビルドし直すと、APK に入ります。"
