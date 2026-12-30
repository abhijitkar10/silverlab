#!/bin/bash
# Builds the website into web/site/engine.wasm, from the same engine as the iPhone app. "build.sh check" builds and runs the engine's own
# checks instead. Needs Swift 6.4.4, wasm-ld, Node, and WASM_SDK: the wasm32-unknown-wasip1 folder of Swift's Wasm SDK. See web/README.md.
set -eo pipefail
web=$(cd "$(dirname "$0")" && pwd); core=$web/../ios/Core; out=${OUT:-$web/build}; mkdir -p "$out"; cd "$out"
lib=$WASM_SDK/swift.xctoolchain/usr/lib/swift_static
flags=(-target wasm32-unknown-wasip1 -sdk "$WASM_SDK/WASI.sdk" -resource-dir "$lib" -static-stdlib -O -wmo -swift-version 5 -suppress-warnings -Xcc -msimd128 -I "$out" -I "$web/engine/SilverJxl")
sys=$WASM_SDK/WASI.sdk/lib/wasm32-wasip1
if [ jxl/libsilverjxl.a -ot "$web/engine/jxl.cpp" ]; then          # slow, so only when needed
  how="--target=wasm32-wasip1 -msimd128 -fno-exceptions -D_WASI_EMULATED_PROCESS_CLOCKS -D_WASI_EMULATED_SIGNAL"
  cmake -S "$web/engine" -B jxl -G Ninja -DCMAKE_SYSTEM_NAME=Generic -DCMAKE_SYSTEM_PROCESSOR=wasm32 -DCMAKE_TRY_COMPILE_TARGET_TYPE=STATIC_LIBRARY -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_SYSROOT="$WASM_SDK/WASI.sdk" -DCMAKE_C_COMPILER="${WASM_CLANG:-clang}" -DCMAKE_CXX_COMPILER="${WASM_CLANG:-clang}++" -DCMAKE_C_FLAGS="$how" -DCMAKE_CXX_FLAGS="$how" $JXL_SOURCE > jxl.log
  cmake --build jxl --target silverjxl >> jxl.log
fi
module() { swiftc "${flags[@]}" -parse-as-library -module-name "$1" -enable-testing -emit-module -emit-module-path "$1.swiftmodule" -c "${@:2}" -o "$1.o"; }
link() { wasm-ld "$sys/$1" "$lib/wasi/wasm32/swiftrt.o" "${@:2}" jxl/libsilverjxl.a $(find jxl/_deps -name "*.a") -L "$sys" -L "$lib/wasi" -lswiftCore -lswiftWASILibc -lswift_Builtin_float -lswift_StringProcessing -lswift_RegexParser -lswift_Concurrency -lswiftSwiftOnoneSupport \
  -ldl -lc++ -lc++abi -lm -lwasi-emulated-mman -lwasi-emulated-signal -lwasi-emulated-process-clocks -lc "$lib/clang/lib/wasip1/libclang_rt.builtins-wasm32.a" \
  --gc-sections --stack-first -z stack-size=4194304 --max-memory=4294967296; }

if [ "$1" = check ]; then
  module Foundation "$web"/engine/Foundation.swift "$web"/engine/ForTests.swift
  module SilverCore "$core"/*.swift
  swiftc "${flags[@]}" -module-name Check -c "$core"/Tests/*.swift -o Check.o
  link crt1-command.o Check.o SilverCore.o Foundation.o -o check.wasm
  exec node --no-warnings "$web/check.mjs" "$out/check.wasm" "${@:2}"
fi

module Foundation "$web/engine/Foundation.swift"
module SilverPage "$core"/*.swift "$web/../ios/App/Lens.swift" "$web/engine/Page.swift"
exports=(malloc free allLooks openRaw openPicture details addLut grades develop pictureWidth pictureHeight pictureAbout)
link crt1-reactor.o SilverPage.o Foundation.o --entry=_initialize --strip-all "${exports[@]/#/--export=}" -o "$web/site/engine.wasm"
ls -l "$web/site/engine.wasm"
