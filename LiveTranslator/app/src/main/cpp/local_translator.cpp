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
    int firstResult = 0;  // Where the wanted results of the last batch begin.
    ggml_threadpool_t pool = nullptr;
    void (*freePool)(ggml_threadpool_t) = nullptr;
    std::atomic<bool> cancelled{false};

    ~Engine() {
        if (sampler) llama_sampler_free(sampler);
        if (context) llama_free(context);
        if (pool) freePool(pool);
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

// Computes the tokens and keeps the results from [wanted] on, for llama_sampler_sample.
bool decode(Engine &engine, const std::vector<llama_token> &tokens, size_t wanted) {
    size_t from = 0;
    while (from < tokens.size()) {
        // All wanted results must come from one batch, because the next one replaces them.
        size_t end = std::min(from + kBatch, tokens.size());
        if (end < tokens.size() && end > wanted) end = std::max(wanted, from + 1);
        llama_batch batch = llama_batch_init(static_cast<int>(end - from), 0, 1);
        for (size_t i = from; i < end; i++) {
            const int at = batch.n_tokens++;
            batch.token[at] = tokens[i];
            batch.pos[at] = static_cast<llama_pos>(engine.cached.size() + at);
            batch.n_seq_id[at] = 1;
            batch.seq_id[at][0] = 0;
            batch.logits[at] = i >= wanted;
        }
        const bool ok = llama_decode(engine.context, batch) == 0;
        llama_batch_free(batch);
        if (!ok) return false;
        engine.cached.insert(engine.cached.end(), tokens.begin() + static_cast<long>(from), tokens.begin() + static_cast<long>(end));
        engine.firstResult = static_cast<int>(wanted > from ? wanted - from : 0);
        from = end;
    }
    return true;
}

bool forgetFrom(Engine &engine, size_t length) {
    if (engine.cached.size() == length) return true;
    if (!llama_memory_seq_rm(llama_get_memory(engine.context), 0, static_cast<llama_pos>(length), -1)) return false;
    engine.cached.resize(length);
    return true;
}

void forgetAll(Engine &engine) {
    llama_memory_clear(llama_get_memory(engine.context), true);
    engine.cached.clear();
}

// Keeps the calculation on the given cores: one slow core would hold up all the others.
void useCores(Engine &engine, const std::vector<int> &cores, int threads) {
    ggml_backend_reg_t cpu = ggml_backend_dev_backend_reg(ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU));
    const auto create = reinterpret_cast<ggml_threadpool_t (*)(ggml_threadpool_params *)>(
        ggml_backend_reg_get_proc_address(cpu, "ggml_threadpool_new"));
    engine.freePool = reinterpret_cast<void (*)(ggml_threadpool_t)>(
        ggml_backend_reg_get_proc_address(cpu, "ggml_threadpool_free"));
    if (!create || !engine.freePool) return;
    ggml_threadpool_params params = ggml_threadpool_params_default(threads);
    for (const int core : cores) {
        if (core >= 0 && core < GGML_MAX_N_THREADS) params.cpumask[core] = true;
    }
    params.poll = 0;  // Sleep between sentences instead of heating the phone.
    engine.pool = create(&params);
    if (engine.pool) llama_attach_threadpool(engine.context, engine.pool, nullptr);
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_livetranslator_app_LocalModel_open(JNIEnv *env, jobject, jbyteArray path, jobjectArray libraries, jintArray cores, jint threads) {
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
    std::vector<jint> coreList(env->GetArrayLength(cores));
    env->GetIntArrayRegion(cores, 0, static_cast<jsize>(coreList.size()), coreList.data());
    useCores(*engine, coreList, threads);
    engine->sampler = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(engine->sampler, llama_sampler_init_penalties(
        llama_vocab_n_tokens(llama_model_get_vocab(engine->model)), 64, 1.05f, 0, 0));
    llama_sampler_chain_add(engine->sampler, llama_sampler_init_greedy());
    return reinterpret_cast<jlong>(engine);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_livetranslator_app_LocalModel_run(JNIEnv *env, jobject self, jlong handle, jobjectArray turns, jbyteArray guess) {
    auto &engine = *reinterpret_cast<Engine *>(handle);
    const llama_vocab *vocab = llama_model_get_vocab(engine.model);
    std::vector<llama_token> tokens;
    append(tokens, vocab, "<｜hy_begin▁of▁sentence｜>", true);
    for (jsize i = 0; i < env->GetArrayLength(turns); i++) {
        auto turn = static_cast<jbyteArray>(env->GetObjectArrayElement(turns, i));
        const bool question = i % 2 == 0;
        if (question) append(tokens, vocab, "<｜hy_User｜>", true);
        append(tokens, vocab, text(env, turn), false);  // Captions can never act as control tokens.
        append(tokens, vocab, question ? "<｜hy_Assistant｜>" : "<｜hy_place▁holder▁no▁2｜>", true);
        env->DeleteLocalRef(turn);
    }
    // The earlier translation of a sentence that has grown since is a good guess: checking many
    // words at once is far cheaper than writing them one by one. Wrong guesses are discarded.
    std::vector<llama_token> guessed;
    append(guessed, vocab, text(env, guess), false);
    if (guessed.size() > kMaxOutput) guessed.resize(kMaxOutput);
    if (tokens.size() + 2 * kMaxOutput > kContext) return nullptr;

    // The last token is always computed again, because its result is needed.
    size_t common = 0;
    while (common < engine.cached.size() && common + 1 < tokens.size() && engine.cached[common] == tokens[common]) common++;
    if (!forgetFrom(engine, common)) {
        forgetAll(engine);
        common = 0;
    }
    auto fail = [&]() -> jbyteArray {
        // An interrupted step may have left part of itself behind.
        forgetAll(engine);
        return nullptr;
    };
    const size_t promptSize = tokens.size();
    std::vector<llama_token> pending(tokens.begin() + static_cast<long>(common), tokens.end());
    const size_t wanted = pending.size() - 1;
    pending.insert(pending.end(), guessed.begin(), guessed.end());
    if (!decode(engine, pending, wanted)) return fail();

    jmethodID onText = env->GetMethodID(env->GetObjectClass(self), "onText", "([B)V");
    llama_sampler_reset(engine.sampler);
    std::string output;
    int result = engine.firstResult;
    size_t confirmed = 0;
    for (int i = 0; i < kMaxOutput; i++) {
        if (engine.cancelled) return fail();
        const llama_token token = llama_sampler_sample(engine.sampler, engine.context, result);
        if (llama_vocab_is_eog(vocab, token)) break;
        char piece[256];
        const int length = llama_token_to_piece(vocab, token, piece, sizeof(piece), 0, false);
        if (length > 0) output.append(piece, length);
        if (confirmed < guessed.size() && guessed[confirmed] == token) {
            confirmed++;
            result++;
            continue;
        }
        jbyteArray soFar = bytes(env, output.substr(0, completeLength(output)));
        if (!soFar) return fail();
        env->CallVoidMethod(self, onText, soFar);
        env->DeleteLocalRef(soFar);
        if (env->ExceptionCheck()) return fail();
        if (confirmed < guessed.size() && !forgetFrom(engine, promptSize + confirmed)) return fail();
        guessed.clear();
        confirmed = 0;
        if (!decode(engine, {token}, 0)) return fail();
        result = 0;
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
