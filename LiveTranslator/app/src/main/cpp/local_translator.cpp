// Runs the on-device translation model. See LocalModel.kt for the contract.
#include <jni.h>

#include <algorithm>
#include <atomic>
#include <string>
#include <vector>

#include <dlfcn.h>

#include "ggml-backend.h"
#include "llama.h"

namespace {

constexpr int kContext = 1024;
constexpr int kBatch = 512;
constexpr int kMaxOutput = 160;

struct Engine {
    llama_model *model = nullptr;
    llama_context *context = nullptr;
    llama_sampler *sampler = nullptr;
    std::vector<llama_token> cached;  // What the context remembers, to reuse a common beginning.
    std::atomic<bool> cancelled{false};

    ~Engine() {
        if (sampler) llama_sampler_free(sampler);
        if (context) llama_free(context);
        if (model) llama_model_free(model);
    }
};

std::string text(JNIEnv *env, jbyteArray bytes) {
    std::string result(env->GetArrayLength(bytes), '\0');
    env->GetByteArrayRegion(bytes, 0, static_cast<jsize>(result.size()), reinterpret_cast<jbyte *>(result.data()));
    return result;
}

jbyteArray bytes(JNIEnv *env, const std::string &text) {
    const auto size = static_cast<jsize>(text.size());
    jbyteArray result = env->NewByteArray(size);
    if (result) env->SetByteArrayRegion(result, 0, size, reinterpret_cast<const jbyte *>(text.data()));
    return result;
}

// Loads the fastest library this processor can run. Returns false when none fits.
bool loadProcessorSupport(JNIEnv *env, jobjectArray libraries) {
    if (ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU)) return true;
    int bestScore = 0;
    std::string best;
    for (jsize i = 0; i < env->GetArrayLength(libraries); i++) {
        auto item = static_cast<jstring>(env->GetObjectArrayElement(libraries, i));
        const char *chars = env->GetStringUTFChars(item, nullptr);
        const std::string name = chars;
        env->ReleaseStringUTFChars(item, chars);
        env->DeleteLocalRef(item);
        void *handle = dlopen(name.c_str(), RTLD_NOW | RTLD_LOCAL);
        if (!handle) continue;
        const auto score = reinterpret_cast<int (*)()>(dlsym(handle, "ggml_backend_score"));
        const int value = score ? score() : 0;
        if (value > bestScore) {
            bestScore = value;
            best = name;
        }
        dlclose(handle);
    }
    return bestScore > 0 && ggml_backend_load(best.c_str()) != nullptr;
}

void append(std::vector<llama_token> &tokens, const llama_vocab *vocab, const std::string &text, bool special) {
    const int needed = -llama_tokenize(vocab, text.data(), static_cast<int>(text.size()), nullptr, 0, false, special);
    if (needed <= 0) return;
    const size_t old = tokens.size();
    tokens.resize(old + needed);
    llama_tokenize(vocab, text.data(), static_cast<int>(text.size()), tokens.data() + old, needed, false, special);
}

// Length of the text without a character at its end that is not complete yet.
size_t completeLength(const std::string &text) {
    size_t start = text.size();
    while (start > 0 && (static_cast<unsigned char>(text[start - 1]) & 0xC0) == 0x80) start--;
    if (start == 0) return 0;
    const auto lead = static_cast<unsigned char>(text[start - 1]);
    const size_t length = lead < 0x80 ? 1 : lead < 0xE0 ? 2 : lead < 0xF0 ? 3 : 4;
    return text.size() - (start - 1) >= length ? text.size() : start - 1;
}

bool decode(Engine &engine, std::vector<llama_token> tokens) {
    for (size_t from = 0; from < tokens.size(); from += kBatch) {
        const int count = static_cast<int>(std::min<size_t>(kBatch, tokens.size() - from));
        if (llama_decode(engine.context, llama_batch_get_one(tokens.data() + from, count)) != 0) return false;
        engine.cached.insert(engine.cached.end(), tokens.begin() + from, tokens.begin() + from + count);
    }
    return true;
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_livetranslator_app_LocalModel_open(JNIEnv *env, jobject, jbyteArray path, jobjectArray libraries, jint threads) {
    llama_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
    if (!loadProcessorSupport(env, libraries)) return 0;
    auto *engine = new Engine;
    llama_model_params modelParams = llama_model_default_params();
    modelParams.n_gpu_layers = 0;
    engine->model = llama_model_load_from_file(text(env, path).c_str(), modelParams);
    if (engine->model) {
        llama_context_params params = llama_context_default_params();
        params.n_ctx = kContext;
        params.n_batch = kBatch;
        params.n_ubatch = kBatch;
        params.n_threads = threads;
        params.n_threads_batch = threads;
        params.abort_callback = [](void *data) { return static_cast<Engine *>(data)->cancelled.load(); };
        params.abort_callback_data = engine;
        engine->context = llama_init_from_model(engine->model, params);
    }
    if (!engine->context) {
        delete engine;
        return 0;
    }
    engine->sampler = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(engine->sampler, llama_sampler_init_penalties(
        llama_vocab_n_tokens(llama_model_get_vocab(engine->model)), 64, 1.05f, 0, 0));
    llama_sampler_chain_add(engine->sampler, llama_sampler_init_greedy());
    return reinterpret_cast<jlong>(engine);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_livetranslator_app_LocalModel_run(JNIEnv *env, jobject self, jlong handle, jbyteArray prompt) {
    auto &engine = *reinterpret_cast<Engine *>(handle);
    const llama_vocab *vocab = llama_model_get_vocab(engine.model);
    std::vector<llama_token> tokens;
    append(tokens, vocab, "<｜hy_begin▁of▁sentence｜><｜hy_User｜>", true);
    append(tokens, vocab, text(env, prompt), false);  // Captions can never act as control tokens.
    append(tokens, vocab, "<｜hy_Assistant｜>", true);
    if (tokens.size() + kMaxOutput > kContext) return nullptr;

    // The last token is always computed again, because its result is needed.
    size_t common = 0;
    while (common < engine.cached.size() && common + 1 < tokens.size() && engine.cached[common] == tokens[common]) common++;
    llama_memory_t memory = llama_get_memory(engine.context);
    if (!llama_memory_seq_rm(memory, 0, static_cast<llama_pos>(common), -1)) {
        llama_memory_clear(memory, true);
        common = 0;
    }
    engine.cached.resize(common);
    auto fail = [&]() -> jbyteArray {
        // An interrupted step may have left part of itself behind.
        llama_memory_clear(memory, true);
        engine.cached.clear();
        return nullptr;
    };
    if (!decode(engine, std::vector<llama_token>(tokens.begin() + static_cast<long>(common), tokens.end()))) return fail();

    jmethodID onText = env->GetMethodID(env->GetObjectClass(self), "onText", "([B)V");
    llama_sampler_reset(engine.sampler);
    std::string output;
    for (int i = 0; i < kMaxOutput; i++) {
        if (engine.cancelled) return fail();
        const llama_token token = llama_sampler_sample(engine.sampler, engine.context, -1);
        if (llama_vocab_is_eog(vocab, token)) break;
        char piece[256];
        const int length = llama_token_to_piece(vocab, token, piece, sizeof(piece), 0, false);
        if (length > 0) output.append(piece, length);
        jbyteArray soFar = bytes(env, output.substr(0, completeLength(output)));
        if (!soFar) return fail();
        env->CallVoidMethod(self, onText, soFar);
        env->DeleteLocalRef(soFar);
        if (env->ExceptionCheck()) return fail();
        if (!decode(engine, {token})) return fail();
    }
    return bytes(env, output.substr(0, completeLength(output)));
}

extern "C" JNIEXPORT void JNICALL
Java_com_livetranslator_app_LocalModel_setCancelled(JNIEnv *, jobject, jlong handle, jboolean cancelled) {
    reinterpret_cast<Engine *>(handle)->cancelled = cancelled;
}

extern "C" JNIEXPORT void JNICALL
Java_com_livetranslator_app_LocalModel_close(JNIEnv *, jobject, jlong handle) {
    delete reinterpret_cast<Engine *>(handle);
}
