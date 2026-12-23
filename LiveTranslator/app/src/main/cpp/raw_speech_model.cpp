// Runs speech models that turn sound directly into token numbers. sherpa-onnx does not know them, but the runtime
// it brings along (libonnxruntime.so) does.
#include <dlfcn.h>
#include <jni.h>

#include <string>
#include <vector>

#include "onnxruntime_c_api.h"

namespace {

const OrtApi *api() {
    static const OrtApi *found = []() -> const OrtApi * {
        void *library = dlopen("libonnxruntime.so", RTLD_NOW);
        if (!library) library = dlopen("libonnxruntime.so.1", RTLD_NOW);
        if (!library) return nullptr;
        auto base = reinterpret_cast<const OrtApiBase *(*)()>(dlsym(library, "OrtGetApiBase"));
        return base ? base()->GetApi(ORT_API_VERSION) : nullptr;
    }();
    return found;
}

struct Engine {
    OrtEnv *env = nullptr;
    OrtSession *session = nullptr;
    OrtMemoryInfo *memory = nullptr;

    ~Engine() {
        if (session) api()->ReleaseSession(session);
        if (memory) api()->ReleaseMemoryInfo(memory);
        if (env) api()->ReleaseEnv(env);
    }
};

/** Throws an IOException in Java when [status] is an error. */
bool failed(JNIEnv *env, OrtStatus *status) {
    if (!status) return false;
    std::string message = api()->GetErrorMessage(status);
    api()->ReleaseStatus(status);
    env->ThrowNew(env->FindClass("java/io/IOException"), message.c_str());
    return true;
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_livetranslator_app_RawSpeechModel_open(JNIEnv *env, jobject, jbyteArray path, jint threads) {
    if (!api()) {
        env->ThrowNew(env->FindClass("java/io/IOException"), "No usable ONNX runtime");
        return 0;
    }
    std::string file(env->GetArrayLength(path), '\0');
    env->GetByteArrayRegion(path, 0, static_cast<jsize>(file.size()), reinterpret_cast<jbyte *>(&file[0]));

    auto *engine = new Engine();
    OrtSessionOptions *options = nullptr;
    bool bad = failed(env, api()->CreateEnv(ORT_LOGGING_LEVEL_ERROR, "speech", &engine->env)) ||
               failed(env, api()->CreateCpuMemoryInfo(OrtArenaAllocator, OrtMemTypeDefault, &engine->memory)) ||
               failed(env, api()->CreateSessionOptions(&options)) ||
               failed(env, api()->SetIntraOpNumThreads(options, threads)) ||
               failed(env, api()->SetInterOpNumThreads(options, 1)) ||
               // Waiting threads would only heat the phone between sentences.
               failed(env, api()->AddSessionConfigEntry(options, "session.intra_op.allow_spinning", "0")) ||
               failed(env, api()->CreateSession(engine->env, file.c_str(), options, &engine->session));
    if (options) api()->ReleaseSessionOptions(options);
    if (bad) {
        delete engine;
        return 0;
    }
    return reinterpret_cast<jlong>(engine);
}

/** Returns the token number of every moment, or null after throwing. */
extern "C" JNIEXPORT jlongArray JNICALL
Java_com_livetranslator_app_RawSpeechModel_run(JNIEnv *env, jobject, jlong handle, jfloatArray samples) {
    auto &engine = *reinterpret_cast<Engine *>(handle);
    int64_t count = env->GetArrayLength(samples);
    std::vector<float> audio(count);
    env->GetFloatArrayRegion(samples, 0, static_cast<jsize>(count), audio.data());

    const int64_t audioShape[] = {1, count};
    const int64_t lengthShape[] = {1};
    const char *inputs[] = {"audio", "audio_lens"};
    const char *outputs[] = {"ctc_ids", "enc_lens"};
    OrtValue *in[] = {nullptr, nullptr};
    OrtValue *out[] = {nullptr, nullptr};
    OrtTensorTypeAndShapeInfo *shape = nullptr;
    int64_t *ids = nullptr;
    int64_t *length = nullptr;
    size_t total = 0;
    bool bad =
        failed(env, api()->CreateTensorWithDataAsOrtValue(engine.memory, audio.data(), audio.size() * sizeof(float),
                                                          audioShape, 2, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &in[0])) ||
        failed(env, api()->CreateTensorWithDataAsOrtValue(engine.memory, &count, sizeof(count), lengthShape, 1,
                                                          ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64, &in[1])) ||
        failed(env, api()->Run(engine.session, nullptr, inputs, in, 2, outputs, 2, out)) ||
        failed(env, api()->GetTensorTypeAndShape(out[0], &shape)) ||
        failed(env, api()->GetTensorShapeElementCount(shape, &total)) ||
        failed(env, api()->GetTensorMutableData(out[0], reinterpret_cast<void **>(&ids))) ||
        failed(env, api()->GetTensorMutableData(out[1], reinterpret_cast<void **>(&length)));
    jlongArray result = nullptr;
    if (!bad) {
        auto used = static_cast<jsize>(*length < static_cast<int64_t>(total) ? *length : static_cast<int64_t>(total));
        result = env->NewLongArray(used);
        if (result) env->SetLongArrayRegion(result, 0, used, reinterpret_cast<const jlong *>(ids));
    }
    if (shape) api()->ReleaseTensorTypeAndShapeInfo(shape);
    for (auto *value : in) if (value) api()->ReleaseValue(value);
    for (auto *value : out) if (value) api()->ReleaseValue(value);
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_com_livetranslator_app_RawSpeechModel_close(JNIEnv *, jobject, jlong handle) {
    delete reinterpret_cast<Engine *>(handle);
}
