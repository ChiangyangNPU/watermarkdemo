/**
 * RMBG-1.4 人像抠图 JNI 实现
 *
 * 使用 ONNX Runtime 加载 RMBG-1.4 模型进行图像抠图。
 * 输入：任意尺寸 RGBA Bitmap
 * 输出：与输入同尺寸的 alpha mask (byte[], 0=背景, 255=主体)
 *
 * 模型输入：NCHW float32（RMBG-1.4: [1,3,1024,1024]，u2netp: [1,3,320,320]），
 *          像素值缩放到 0~1（RMBG）或 ImageNet 归一化（u2netp）
 * 模型输出：[1, 1, S, S] float32 (0~1)，需 min-max 归一化后取阈值
 *
 * @author chiangyang
 */

#include <jni.h>
#include <string>
#include <vector>
#include <algorithm>
#include <android/log.h>
#include <android/bitmap.h>
#include <android/asset_manager.h>
#include <android/asset_manager_jni.h>
#include <chrono>
#include <cstring>
#include <cmath>

#include "onnxruntime_cxx_api.h"

#define TAG "RmbgEngine"
#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

// 注意：RMBG-1.4 的输入预处理是"仅缩放到 0~1"，不要套用 ImageNet
// mean/std 归一化。经实测（onnxruntime 本机复跑验证），套 ImageNet
// 归一化会破坏模型输入分布，导致大片天空/背景被判成前景（alpha≈255）。
// u2netp 相反，需要 ImageNet 归一化——参数由 Kotlin 侧按模型传入，
// 输入边长也不再是常量（1024 / 320），随模型切换。

// ONNX Runtime 全局状态
static Ort::Env* g_env = nullptr;
static Ort::Session* g_session = nullptr;
static Ort::SessionOptions* g_session_options = nullptr;

// 模型输入输出名称
static std::string g_input_name;
static std::string g_output_name;

/**
 * 从 assets 读取文件到内存缓冲区
 */
static std::vector<uint8_t> readAssetToBuffer(AAssetManager* mgr, const char* assetPath) {
    AAsset* asset = AAssetManager_open(mgr, assetPath, AASSET_MODE_BUFFER);
    if (!asset) {
        LOGE("Failed to open asset: %s", assetPath);
        return {};
    }
    size_t size = AAsset_getLength(asset);
    const void* buffer = AAsset_getBuffer(asset);
    std::vector<uint8_t> data(size);
    memcpy(data.data(), buffer, size);
    AAsset_close(asset);
    return data;
}

/**
 * Bitmap 预处理：RGBA -> RGB NCHW
 *
 * [inputSize]    模型输入边长（RMBG-1.4=1024，u2netp=320）
 * [letterbox]    true=保持宽高比、黑边填充（RMBG-1.4）；false=直接压扁（u2netp）
 * [imagenetNorm] true=套 ImageNet mean/std（u2netp）；false=仅 /255（RMBG-1.4）。
 *                两套模型的预处理不同，参数由 Kotlin 侧按模型传入，切勿混用。
 */
static void preprocessBitmap(JNIEnv* env, jobject bitmap, float* output,
                             int inputSize, jboolean letterbox, jboolean imagenetNorm,
                             int* outOrigW, int* outOrigH,
                             int* outPadX, int* outPadY) {
    AndroidBitmapInfo info;
    void* pixels;

    AndroidBitmap_getInfo(env, bitmap, &info);
    AndroidBitmap_lockPixels(env, bitmap, &pixels);

    int srcW = info.width;
    int srcH = info.height;
    *outOrigW = srcW;
    *outOrigH = srcH;
    const uint8_t* src = (const uint8_t*)pixels;

    // 计算缩放方式：letterbox 保持宽高比留黑边；squash 直接拉伸铺满
    int newW, newH, padX, padY;
    if (letterbox) {
        float scale = std::min((float)inputSize / srcW, (float)inputSize / srcH);
        newW = (int)(srcW * scale);
        newH = (int)(srcH * scale);
        padX = (inputSize - newW) / 2;
        padY = (inputSize - newH) / 2;
    } else {
        newW = inputSize;
        newH = inputSize;
        padX = 0;
        padY = 0;
    }

    *outPadX = padX;
    *outPadY = padY;

    float* chR = output;
    float* chG = output + inputSize * inputSize;
    float* chB = output + 2 * inputSize * inputSize;

    // letterbox 边缘填充为 0（黑色），模型将其视为背景；squash 时无边缘
    memset(output, 0, inputSize * inputSize * 3 * sizeof(float));

    // ImageNet 归一化参数（仅 imagenetNorm=true 时使用）
    const float MEAN[] = {0.485f, 0.456f, 0.406f};
    const float STD[]  = {0.229f, 0.224f, 0.225f};

    for (int y = 0; y < newH; y++) {
        for (int x = 0; x < newW; x++) {
            // 最近邻插值（letterbox/squash 统一按 newW:newH 反向映射到原图）
            int srcX = std::min((int)((float)x * srcW / newW), srcW - 1);
            int srcY = std::min((int)((float)y * srcH / newH), srcH - 1);

            int srcIdx = (srcY * srcW + srcX) * 4;  // RGBA
            int dstIdx = (padY + y) * inputSize + (padX + x);

            float r = src[srcIdx] / 255.0f;
            float g = src[srcIdx + 1] / 255.0f;
            float b = src[srcIdx + 2] / 255.0f;
            if (imagenetNorm) {
                r = (r - MEAN[0]) / STD[0];
                g = (g - MEAN[1]) / STD[1];
                b = (b - MEAN[2]) / STD[2];
            }
            chR[dstIdx] = r;
            chG[dstIdx] = g;
            chB[dstIdx] = b;
        }
    }

    AndroidBitmap_unlockPixels(env, bitmap);
}

extern "C" {

/**
 * 加载 RMBG 模型
 */
JNIEXPORT jboolean JNICALL
Java_com_android_watermarkdemo_segmentation_RmbgSegmenter_loadNativeModel(
    JNIEnv *env,
    jobject thiz,
    jobject assetManager,
    jstring modelFileName
) {
    try {
        AAssetManager* mgr = AAssetManager_fromJava(env, assetManager);
        if (!mgr) {
            LOGE("Failed to get AAssetManager");
            return JNI_FALSE;
        }

        const char* modelName = env->GetStringUTFChars(modelFileName, nullptr);
        std::string assetPath = std::string("models/") + modelName;
        LOGD("Loading RMBG model: %s", assetPath.c_str());

        auto modelData = readAssetToBuffer(mgr, assetPath.c_str());
        env->ReleaseStringUTFChars(modelFileName, modelName);

        if (modelData.empty()) {
            LOGE("Failed to read model file");
            return JNI_FALSE;
        }

        LOGD("Model file size: %zu bytes", modelData.size());

        if (!g_env) {
            g_env = new Ort::Env(ORT_LOGGING_LEVEL_WARNING, "RmbgEngine");
        }

        if (g_session_options) delete g_session_options;
        g_session_options = new Ort::SessionOptions();
        g_session_options->SetIntraOpNumThreads(4);
        g_session_options->SetGraphOptimizationLevel(GraphOptimizationLevel::ORT_ENABLE_ALL);

        // 内存优化：RMBG-1.4 单次推理的激活内存即达 ~800MB（1024 输入）。
        // 默认开启的 memory arena / mem pattern 会缓存并按 2 的幂扩展，
        // 导致多次推理峰值持续累计（实测 889MB -> 1305MB）。
        // 两者都关闭后峰值稳定在 ~950MB 左右，不再随推理次数增长。
        g_session_options->DisableCpuMemArena();
        g_session_options->DisableMemPattern();

        if (g_session) delete g_session;
        g_session = new Ort::Session(*g_env, modelData.data(), modelData.size(), *g_session_options);

        // 获取输入输出名称
        Ort::AllocatorWithDefaultOptions allocator;

        auto inputNamePtr = g_session->GetInputNameAllocated(0, allocator);
        g_input_name = inputNamePtr.get();
        LOGD("Input name: %s", g_input_name.c_str());

        auto outputNamePtr = g_session->GetOutputNameAllocated(0, allocator);
        g_output_name = outputNamePtr.get();
        LOGD("Output name: %s", g_output_name.c_str());

        // 验证形状
        auto inputTypeInfo = g_session->GetInputTypeInfo(0);
        auto inputTensorInfo = inputTypeInfo.GetTensorTypeAndShapeInfo();
        auto inputShape = inputTensorInfo.GetShape();
        LOGD("Input shape: [%lld, %lld, %lld, %lld]",
             inputShape[0], inputShape[1], inputShape[2], inputShape[3]);

        auto outputTypeInfo = g_session->GetOutputTypeInfo(0);
        auto outputTensorInfo = outputTypeInfo.GetTensorTypeAndShapeInfo();
        auto outputShape = outputTensorInfo.GetShape();
        LOGD("Output shape: [%lld, %lld, %lld, %lld]",
             outputShape[0], outputShape[1], outputShape[2], outputShape[3]);

        LOGD("RMBG model loaded successfully!");
        return JNI_TRUE;

    } catch (const Ort::Exception& e) {
        LOGE("ONNX Runtime error: %s", e.what());
        return JNI_FALSE;
    } catch (const std::exception& e) {
        LOGE("Error: %s", e.what());
        return JNI_FALSE;
    }
}

/**
 * 执行抠图推理
 *
 * @param inputBitmap 输入图片 (RGBA_8888)
 * @param maskThreshold 遮罩阈值 (0~1，默认 0.5)
 * @param inputSize 模型输入边长（RMBG-1.4=1024，u2netp=320）
 * @param letterbox 是否保持宽高比加黑边（RMBG-1.4=true，u2netp=false）
 * @param imagenetNorm 是否套 ImageNet mean/std（u2netp=true，RMBG-1.4=false）
 * @return byte[] alpha mask，与输入同尺寸，0=背景, 255=主体
 */
JNIEXPORT jbyteArray JNICALL
Java_com_android_watermarkdemo_segmentation_RmbgSegmenter_segmentNative(
    JNIEnv *env,
    jobject thiz,
    jobject inputBitmap,
    jfloat maskThreshold,
    jint inputSize,
    jboolean letterbox,
    jboolean imagenetNorm
) {
    if (!g_session) {
        LOGE("Model not loaded!");
        return env->NewByteArray(0);
    }

    auto startTime = std::chrono::high_resolution_clock::now();

    try {
        // 1. 预处理
        int origW, origH, padX, padY;
        std::vector<float> inputData(inputSize * inputSize * 3);
        preprocessBitmap(env, inputBitmap, inputData.data(),
                        inputSize, letterbox, imagenetNorm,
                        &origW, &origH, &padX, &padY);

        // 2. 创建输入 tensor
        std::vector<int64_t> inputShape = {1, 3, (int64_t)inputSize, (int64_t)inputSize};
        Ort::MemoryInfo memoryInfo = Ort::MemoryInfo::CreateCpu(
            OrtArenaAllocator, OrtMemTypeDefault);
        Ort::Value inputTensor = Ort::Value::CreateTensor<float>(
            memoryInfo, inputData.data(), inputData.size(),
            inputShape.data(), inputShape.size());

        // 3. 推理
        const char* inputNames[] = {g_input_name.c_str()};
        const char* outputNames[] = {g_output_name.c_str()};

        auto inferStart = std::chrono::high_resolution_clock::now();
        auto outputTensors = g_session->Run(
            Ort::RunOptions{nullptr},
            inputNames, &inputTensor, 1,
            outputNames, 1);
        auto inferEnd = std::chrono::high_resolution_clock::now();

        // 4. 后处理：从 1024x1024 mask 裁剪 padding 区域，resize 回原尺寸
        const float* maskData = outputTensors[0].GetTensorData<float>();

        // 裁剪出有效区域（letterbox 时去掉黑边 padding；squash 时全图有效）

        // 4.1 min-max 归一化（RMBG 官方后处理的标准步骤）
        // 模型原始输出是 sigmoid 值，但动态范围往往不满 0~1（背景停在
        // 0.4~0.6 附近），直接拿 0.5 当阈值会把大片背景判成"半透明主体"，
        // 叠在相框上造成边框发虚。归一化后背景被拉回 0 附近。
        float mn = 1e9f, mx = -1e9f;
        for (int i = 0; i < inputSize * inputSize; i++) {
            float v = maskData[i];
            mn = std::min(mn, v);
            mx = std::max(mx, v);
        }
        float range = std::max(mx - mn, 1e-6f);

        // 输出 alpha mask（原图尺寸）
        int totalPixels = origW * origH;
        std::vector<uint8_t> alphaMask(totalPixels);

        for (int y = 0; y < origH; y++) {
            for (int x = 0; x < origW; x++) {
                // 映射回模型输入坐标
                int srcX, srcY;
                if (letterbox) {
                    float scale = std::min((float)inputSize / origW, (float)inputSize / origH);
                    srcX = (int)(x * scale) + padX;
                    srcY = (int)(y * scale) + padY;
                } else {
                    srcX = (int)((float)x * inputSize / origW);
                    srcY = (int)((float)y * inputSize / origH);
                }
                srcX = std::min(srcX, inputSize - 1);
                srcY = std::min(srcY, inputSize - 1);

                float val = (maskData[srcY * inputSize + srcX] - mn) / range;
                if (val <= maskThreshold) {
                    // 阈值以下：透明。背景雾状区域在此被清零，
                    // 不再以半透明形式糊到相框上
                    alphaMask[y * origW + x] = 0;
                } else {
                    // 阈值以上：smoothstep 增益。刚好过阈值的像素
                    // 压向透明，接近 1.0 的像素压向不透明，
                    // 中间保留平滑过渡，边缘不产生硬锯齿
                    float t = (val - maskThreshold) / (1.0f - maskThreshold);
                    t = t * t * (3.0f - 2.0f * t);
                    alphaMask[y * origW + x] =
                        (uint8_t)(std::min(t, 1.0f) * 255.0f);
                }
            }
        }

        auto endTime = std::chrono::high_resolution_clock::now();
        double inferMs = std::chrono::duration<double, std::milli>(inferEnd - inferStart).count();
        double totalMs = std::chrono::duration<double, std::milli>(endTime - startTime).count();
        LOGD("RMBG segment: %dx%d -> %dx%d, inference=%.1fms, total=%.1fms",
             origW, origH, inputSize, inputSize, inferMs, totalMs);

        // 5. 返回 byte[]
        jbyteArray result = env->NewByteArray(totalPixels);
        env->SetByteArrayRegion(result, 0, totalPixels, (const jbyte*)alphaMask.data());
        return result;

    } catch (const Ort::Exception& e) {
        LOGE("ONNX Runtime inference error: %s", e.what());
        return env->NewByteArray(0);
    } catch (const std::exception& e) {
        LOGE("Segmentation error: %s", e.what());
        return env->NewByteArray(0);
    }
}

/**
 * 释放模型资源
 */
JNIEXPORT void JNICALL
Java_com_android_watermarkdemo_segmentation_RmbgSegmenter_releaseNativeModel(
    JNIEnv *env,
    jobject thiz
) {
    if (g_session) {
        delete g_session;
        g_session = nullptr;
    }
    if (g_session_options) {
        delete g_session_options;
        g_session_options = nullptr;
    }
    LOGD("RMBG model released");
}

} // extern "C"
