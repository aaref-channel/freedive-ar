#!/usr/bin/env bash
# Fetch the Arabic speech and recognition engines into the build tree.
# Everything here is Apache-2.0 / MIT, offline, and needs no account. Pinned by sha256.
# sherpa-onnx 1.13.8 is deliberate: 2.x dropped the espeak-ng data dir the Piper Arabic voice needs.
set -euo pipefail

AAR_URL=https://github.com/k2-fsa/sherpa-onnx/releases/download/v1.13.8/sherpa-onnx-1.13.8.aar
AAR_SHA=633c24321e06b1fe79feafa03ea16cbc0f8a286641e2da3559bac91bdb13bd96
TTS_URL=https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-ar_JO-kareem-medium-int8.tar.bz2
TTS_SHA=215910431bbe8236b77242b19d869a4eda6073e9cd424bec45b6d4a59a790d82
ASR_SIZE="${ASR_SIZE:-tiny}"
case "$ASR_SIZE" in
  tiny) ASR_URL=https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-whisper-tiny.tar.bz2
        ASR_SHA=c46116994e539aa165266d96b325252728429c12535eb9d8b6a2b10f129e66b1 ;;
  base) ASR_URL=https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-whisper-base.tar.bz2
        ASR_SHA=911b2083efd7c0dca2ac3b358b75222660dc09fb716d64fbfc417ba6c99ff3de ;;
  *) echo "ASR_SIZE must be tiny or base" >&2; exit 1 ;;
esac

work="${RUNNER_TEMP:-/tmp}/freedive-models"
mkdir -p "$work" libs "src/control/assets/arabic-asr" "src/control/assets/arabic-voice"

fetch() {
  local url="$1" sha="$2" out="$3"
  [ -f "$out" ] || curl -sSL --retry 3 -o "$out" "$url"
  echo "$sha  $out" | sha256sum -c - >/dev/null
  echo "ok $(basename "$out") $(stat -c%s "$out") bytes"
}

fetch "$AAR_URL" "$AAR_SHA" libs/sherpa-onnx.aar
fetch "$TTS_URL" "$TTS_SHA" "$work/tts.tar.bz2"
fetch "$ASR_URL" "$ASR_SHA" "$work/asr.tar.bz2"

tar xjf "$work/asr.tar.bz2" -C "$work"
tar xjf "$work/tts.tar.bz2" -C "$work"

asr_dir=$(find "$work" -maxdepth 1 -type d -name "sherpa-onnx-whisper-*" | head -1)
cp "$asr_dir"/*-encoder.int8.onnx "src/control/assets/arabic-asr/encoder.int8.onnx"
cp "$asr_dir"/*-decoder.int8.onnx "src/control/assets/arabic-asr/decoder.int8.onnx"
cp "$asr_dir"/*-tokens.txt "src/control/assets/arabic-asr/tokens.txt"

tts_dir=$(find "$work" -maxdepth 1 -type d -name "vits-piper-ar_JO-*" | head -1)
cp "$tts_dir"/*.onnx "src/control/assets/arabic-voice/voice.onnx"
cp "$tts_dir"/tokens.txt "src/control/assets/arabic-voice/tokens.txt"
rm -rf "src/control/assets/arabic-voice/espeak-ng-data"
cp -r "$tts_dir"/espeak-ng-data "src/control/assets/arabic-voice/espeak-ng-data"

du -sh libs/sherpa-onnx.aar src/control/assets/arabic-asr src/control/assets/arabic-voice
