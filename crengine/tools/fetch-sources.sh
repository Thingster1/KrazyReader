#!/usr/bin/env bash
set -euo pipefail

MODULE_DIR="$(cd "$(dirname "$0")/.." && pwd)"
PATCH_DIR="$MODULE_DIR/tools/patches"
DEST="$MODULE_DIR/src/main/cpp/third_party"
DOWNLOADS="$DEST/.downloads"

mkdir -p "$DEST" "$DOWNLOADS"

fetch_and_extract() {
  local name="$1"
  local url="$2"
  local archive="$3"
  local sha512="$4"
  local dir="$5"

  if [ -d "$DEST/$dir" ]; then
    echo "Already present: $dir"
    return
  fi

  local file="$DOWNLOADS/$archive"
  if [ ! -f "$file" ]; then
    echo "Downloading $archive"
    env -u LD_LIBRARY_PATH curl -fsSL --retry 3 --retry-delay 2 -o "$file" "$url"
  fi
  echo "$sha512  $file" | sha512sum -c -
  echo "Extracting $archive"
  tar -xf "$file" -C "$DEST" || true
  if [ ! -d "$DEST/$dir" ]; then
    echo "Expected directory missing after extraction: $DEST/$dir" >&2
    exit 1
  fi
}

apply_patch() {
  local dir="$1"
  local patch_file="$2"
  local marker="$DEST/$dir/.krazy-patched-$(basename "$patch_file")"
  if [ -f "$marker" ]; then
    return
  fi
  echo "Applying $(basename "$patch_file") to $dir"
  patch -d "$DEST/$dir" -p1 --forward --batch < "$PATCH_DIR/$patch_file"
  touch "$marker"
}

fetch_and_extract crengine \
  "https://gitlab.com/coolreader-ng/crengine-ng/-/archive/0.9.15/crengine-ng-0.9.15.tar.bz2" \
  "crengine-ng-0.9.15.tar.bz2" \
  "b4a1cfd39d6355e80db5fad77570e71c0f27ae9e90c28fa849c763b659d1ffc9a7b908e80e2254679c3677fc19339360e1a520eb37db698b2d4d9e80f16bc835" \
  "crengine-ng-0.9.15"

fetch_and_extract zlib \
  "https://github.com/madler/zlib/releases/download/v1.3.2/zlib-1.3.2.tar.xz" \
  "zlib-1.3.2.tar.xz" \
  "cf3d49fbabddc57cca99858feeca8f910e9de42a16014cddd406814d2d24ee33fee2af3805d7efbb1b04b05f55818092b000daf82502b675df65f2512c353f73" \
  "zlib-1.3.2"

fetch_and_extract libpng \
  "https://download.sourceforge.net/libpng/libpng-1.6.58.tar.xz" \
  "libpng-1.6.58.tar.xz" \
  "5937d6409d7ad564c9dba7969c5d39eea8bbc01936f433bf5936c872ec290dea353783f89bded91e124b3b3b15518320097de365acd3b0bcc922a0e90c94adc8" \
  "libpng-1.6.58"

fetch_and_extract libjpeg-turbo \
  "https://github.com/libjpeg-turbo/libjpeg-turbo/releases/download/3.1.4.1/libjpeg-turbo-3.1.4.1.tar.gz" \
  "libjpeg-turbo-3.1.4.1.tar.gz" \
  "d82c2c2bd8abb1b88a245cece407a4cf65c378003e105a99a20ae4e7e3a7282b64874c3e7d8c003e83b43c990d43f860066e6ac57c143f8b3b9732d6bca7d94a" \
  "libjpeg-turbo-3.1.4.1"

fetch_and_extract libwebp \
  "https://storage.googleapis.com/downloads.webmproject.org/releases/webp/libwebp-1.6.0.tar.gz" \
  "libwebp-1.6.0.tar.gz" \
  "5c159d9760efcb92749092536daada22c0a73c20926c76097a5f0448ddbf874cf761324ca97925ca5f578b30477564b2b072b47667e504673797128b31cafcbf" \
  "libwebp-1.6.0"

fetch_and_extract freetype \
  "https://download.sourceforge.net/freetype/freetype-2.14.3.tar.xz" \
  "freetype-2.14.3.tar.xz" \
  "43de86ea70b4b47f6efaae67f3440f65a24ffac29dc6d11203a9764e4f1a749ce1ba7645acd23525220b3ba12ddad8687b962b9f1254e2c0a86070854e85d5a0" \
  "freetype-2.14.3"

fetch_and_extract harfbuzz \
  "https://github.com/harfbuzz/harfbuzz/releases/download/14.3.1/harfbuzz-14.3.1.tar.xz" \
  "harfbuzz-14.3.1.tar.xz" \
  "3a01b658c3578a9ab07be4948310c58bffee646b4ce826f7aae78cc647362f50ac5f4f102817aa82cf715ef58bd804274f7520e93ba77258901e686503580eed" \
  "harfbuzz-14.3.1"

fetch_and_extract fribidi \
  "https://github.com/fribidi/fribidi/releases/download/v1.0.16/fribidi-1.0.16.tar.xz" \
  "fribidi-1.0.16.tar.xz" \
  "e3a56f36155f6813e3609473639fc533de742309f561c463012dc90b412a1ac7694b765d92669b2cbfaee973ca0e92fa5e926e68a1a078921f26ef17d82ab651" \
  "fribidi-1.0.16"

fetch_and_extract libunibreak \
  "https://github.com/adah1972/libunibreak/releases/download/libunibreak_7_0/libunibreak-7.0.tar.gz" \
  "libunibreak-7.0.tar.gz" \
  "2dec8aa5788486dcbe1f676d31a103f7a3f253a2bf4af7772b3f3019667b352aa04aae369e0838ce6d554b207a2d555738f3510bb1cfec65adcc8c4164aeb00b" \
  "libunibreak-7.0"

fetch_and_extract utf8proc \
  "https://github.com/JuliaStrings/utf8proc/releases/download/v2.11.3/utf8proc-2.11.3.tar.gz" \
  "utf8proc-2.11.3.tar.gz" \
  "dffca0cd40f451564219b6cdeb90d6f077c989ca2b38c1973dab70c6a4a9c9d55096ec4406ccafab436b0cee3701811cf4e1c1cfda7f07fb359ce4471fad59b4" \
  "utf8proc-2.11.3"

fetch_and_extract zstd \
  "https://github.com/facebook/zstd/releases/download/v1.5.7/zstd-1.5.7.tar.gz" \
  "zstd-1.5.7.tar.gz" \
  "b4de208f179b68d4c6454139ca60d66ed3ef3893a560d6159a056640f83d3ee67cdf6ffb88971cdba35449dba4b597eaa8b4ae908127ef7fd58c89f40bf9a705" \
  "zstd-1.5.7"

apply_patch "crengine-ng-0.9.15" "crengine-0001-fix-css-buffer-overflow.patch"
apply_patch "libwebp-1.6.0" "libwebp-01-cmake-config-path.patch"
apply_patch "fribidi-1.0.16" "fribidi-01-dont-check-native-c.patch"
apply_patch "fribidi-1.0.16" "fribidi-02-no-build-bin.patch"

echo "All sources are ready in $DEST"
