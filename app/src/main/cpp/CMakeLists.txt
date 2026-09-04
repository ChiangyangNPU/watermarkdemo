cmake_minimum_required(VERSION 3.22.1)
project("rmbg_engine")

# ── RMBG 抠图引擎库 ──
# 仅编译 RMBG 抠图所需的 C++ 代码，不引入滤镜/超分/YOLO/OCR 等其它 native 库。
#
# 依赖：
#   - ONNX Runtime C++ API（头文件在 cpp/onnxruntime/include/，libonnxruntime.so 由
#     Maven 依赖 com.microsoft.onnxruntime:onnxruntime-android 提供，会自动打包到 APK
#     的 jniLibs/<abi>/ 下；CMake 编译时通过 find_library 在 NDK 的 sysroot 与
#     jniLibs 路径中查找它）。
#   - jnigraphics（AndroidBitmap_xxx）
#   - android、log（__android_log_print）
#   - android/asset_manager（AAssetManager_xxx）

set(ONNXRUNTIME_DIR "${CMAKE_CURRENT_SOURCE_DIR}/onnxruntime")

# 头文件搜索路径在下面 rmbg_engine target 里通过 target_include_directories 声明

# ONNX Runtime 预编译库：libonnxruntime.so
# Maven 依赖 onnxruntime-android 会把 .so 放到 build/intermediates/merged_native_libs/...
# 在 AGP 8+ 中 find_library 通常能在合并后的 native lib 路径找到它；
# 若找不到，可手动从 AAR 解压 libonnxruntime.so 到 cpp/onnxruntime/lib/${ANDROID_ABI}/。
add_library(onnxruntime SHARED IMPORTED)
set_target_properties(onnxruntime PROPERTIES
    IMPORTED_LOCATION ${ONNXRUNTIME_DIR}/lib/${ANDROID_ABI}/libonnxruntime.so
)

# RMBG JNI 源文件
add_library(rmbg_engine SHARED
    rmbg/rmbg_engine_jni.cpp
)

target_include_directories(rmbg_engine PRIVATE
    ${ONNXRUNTIME_DIR}/include
    ${CMAKE_CURRENT_SOURCE_DIR}/rmbg
)

target_link_libraries(rmbg_engine
    onnxruntime
    jnigraphics
    android
    log
)

target_compile_options(rmbg_engine PRIVATE
    -std=c++17
    -O2
    -ffast-math
    -fvisibility=hidden
)
