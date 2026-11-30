#!/bin/sh
# Builds the GIF codec and resizer for this machine and checks them, including against ffmpeg
# when it is installed.
set -eu
cd "$(dirname "$0")/.."
out=$(mktemp -d)
src=app/src/main/cpp
c++ -std=c++17 -O2 -Wall -o "$out/host_test" app/src/test/cpp/host_test.cpp \
    "$src/gif_decoder.cpp" "$src/gif_encoder.cpp" "$src/resize.cpp"
"$out/host_test" selftest

command -v ffmpeg >/dev/null || { echo "ffmpeg not installed, skipping cross-checks"; exit 0; }
ff() { ffmpeg -v error -y "$@"; }

# Decoder against ffmpeg's: a GIF with cropped, transparent difference frames.
ff -f lavfi -i "testsrc2=size=160x120:rate=10:duration=2" "$out/a.gif"
ff -i "$out/a.gif" -f rawvideo -pix_fmt rgba "$out/a.ff.rgba"
"$out/host_test" decode "$out/a.gif" "$out/a.mine.rgba" >/dev/null
cmp "$out/a.ff.rgba" "$out/a.mine.rgba" && echo "ok    decoder matches ffmpeg"

# Encoder: ffmpeg must read back exactly what our own decoder reads, and it must stay close to
# the source.
ff -f lavfi -i "testsrc2=size=160x120:rate=10:duration=2" -f rawvideo -pix_fmt rgba "$out/src.rgba"
"$out/host_test" encode 160 120 100 12 1 "$out/src.rgba" "$out/b.gif"
ff -i "$out/b.gif" -f rawvideo -pix_fmt rgba "$out/b.ff.rgba"
"$out/host_test" decode "$out/b.gif" "$out/b.mine.rgba" >/dev/null
cmp "$out/b.ff.rgba" "$out/b.mine.rgba" && echo "ok    encoder output reads the same in ffmpeg"
psnr=$(ffmpeg -v info -f rawvideo -pix_fmt rgba -s 160x120 -i "$out/src.rgba" \
    -f rawvideo -pix_fmt rgba -s 160x120 -i "$out/b.ff.rgba" -lavfi psnr -f null - 2>&1 |
    sed -n 's/.*average:\([0-9.]*\).*/\1/p')
echo "      encoder PSNR against source: $psnr dB"
awk "BEGIN { exit !($psnr > 30) }" && echo "ok    encoder quality"
rm -rf "$out"
