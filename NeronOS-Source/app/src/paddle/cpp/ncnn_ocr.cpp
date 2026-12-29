#include <android/asset_manager_jni.h>
#include <jni.h>
#include <net.h>
#include <algorithm>
#include <cmath>
#include <memory>
#include <vector>

extern "C" JNIEXPORT jlong JNICALL
Java_net_skynes_neronos_NcnnOcr_open(JNIEnv* env, jclass, jobject assets) {
    try {
        auto manager = AAssetManager_fromJava(env, assets);
        if (!manager) return 0;
        auto net = std::make_unique<ncnn::Net>();
        net->opt.num_threads = 3;
        net->opt.use_vulkan_compute = false;
        if (net->load_param(manager, "paddle/rec.ncnn.param") || net->load_model(manager, "paddle/rec.ncnn.bin")) return 0;
        return reinterpret_cast<jlong>(net.release());
    } catch (...) { return 0; }
}

extern "C" JNIEXPORT void JNICALL
Java_net_skynes_neronos_NcnnOcr_close(JNIEnv*, jclass, jlong handle) {
    delete reinterpret_cast<ncnn::Net*>(handle);
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_net_skynes_neronos_NcnnOcr_predict(JNIEnv* env, jclass, jlong handle, jintArray colors, jint width, jint stride, jint classes) {
    if (!handle || !colors || width < 1 || width > stride || stride < 320 || stride > 960 || stride % 32 ||
        env->GetArrayLength(colors) != width * 48) return nullptr;
    try {
        std::vector<jint> pixels(width * 48);
        env->GetIntArrayRegion(colors, 0, pixels.size(), pixels.data());
        if (env->ExceptionCheck()) return nullptr;
        ncnn::Mat input(stride, 48, 3);
        if (input.empty()) return nullptr;
        input.fill(0.f);
        for (int channel = 0; channel < 3; ++channel) {
            auto plane = input.channel(channel);
            for (int row = 0; row < 48; ++row) {
                float* values = plane.row(row);
                for (int col = 0; col < width; ++col)
                    values[col] = ((pixels[row * width + col] >> (channel * 8)) & 255) / 127.5f - 1.f;
            }
        }
        auto extractor = reinterpret_cast<ncnn::Net*>(handle)->create_extractor();
        ncnn::Mat output;
        if (extractor.input("in0", input) || extractor.extract("out0", output) || output.empty() ||
            output.w != classes || output.h != stride / 8 || output.elempack != 1 || output.elemsize != sizeof(float)) return nullptr;
        std::vector<float> pairs(output.h * 2);
        for (int row = 0; row < output.h; ++row) {
            const float* scores = output.row(row);
            auto best = std::max_element(scores, scores + classes);
            if (!std::isfinite(*best) || *best <= 0 || *best > 1.001f) return nullptr;
            pairs[row * 2] = static_cast<float>(best - scores);
            pairs[row * 2 + 1] = *best;
        }
        auto result = env->NewFloatArray(pairs.size());
        if (result) env->SetFloatArrayRegion(result, 0, pairs.size(), pairs.data());
        return result;
    } catch (...) { return nullptr; }
}
