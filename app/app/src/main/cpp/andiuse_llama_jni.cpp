#include <jni.h>
#include <android/log.h>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

#include "llama.h"
#include "ggml-backend.h"

#define LOG_TAG "AndiuseLlamaJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

std::once_flag g_backend_init_flag;

struct LlamaHandle {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    int32_t n_ctx = 1536;
    int32_t n_batch = 256;
    std::atomic<bool> cancelled{false};
};

void set_batch_token(llama_batch & batch, int32_t idx, llama_token id, llama_pos pos, bool logits) {
    batch.token[idx] = id;
    batch.pos[idx] = pos;
    batch.n_seq_id[idx] = 1;
    batch.seq_id[idx][0] = 0;
    batch.logits[idx] = logits ? 1 : 0;
}

} // namespace

extern "C" {

JNIEXPORT void JNICALL
Java_agent_brain_LlamaModel_nativeInitBackend(JNIEnv * env, jclass /*clazz*/, jstring nativeLibDir) {
    std::string dir;
    if (nativeLibDir != nullptr) {
        const char * c_dir = env->GetStringUTFChars(nativeLibDir, nullptr);
        if (c_dir != nullptr) {
            dir = c_dir;
            env->ReleaseStringUTFChars(nativeLibDir, c_dir);
        }
    }
    std::call_once(g_backend_init_flag, [&dir]() {
        if (!dir.empty()) {
            LOGI("Loading ggml backends from: %s", dir.c_str());
            ggml_backend_load_all_from_path(dir.c_str());
        } else {
            ggml_backend_load_all();
        }
        llama_backend_init();
        LOGI("llama_backend_init complete");
    });
}

JNIEXPORT jlong JNICALL
Java_agent_brain_LlamaModel_nativeLoadModel(
        JNIEnv * env,
        jclass /*clazz*/,
        jstring modelPath,
        jint nCtx,
        jint nBatch,
        jint nThreads,
        jint nThreadsBatch,
        jboolean useMmap,
        jboolean useMlock,
        jint gpuLayers) {
    const char * c_path = env->GetStringUTFChars(modelPath, nullptr);
    if (c_path == nullptr) return 0;
    std::string path(c_path);
    env->ReleaseStringUTFChars(modelPath, c_path);

    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = gpuLayers;
    (void)useMmap;
    (void)useMlock;

    llama_model * model = llama_model_load_from_file(path.c_str(), mparams);
    if (model == nullptr) {
        LOGE("Failed to load model: %s", path.c_str());
        return 0;
    }

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = static_cast<uint32_t>(nCtx > 0 ? nCtx : 1536);
    cparams.n_batch = static_cast<uint32_t>(nBatch > 0 ? nBatch : 256);
    cparams.n_ubatch = cparams.n_batch;
    cparams.n_threads = nThreads > 0 ? nThreads : 4;
    cparams.n_threads_batch = nThreadsBatch > 0 ? nThreadsBatch : cparams.n_threads;

    llama_context * ctx = llama_init_from_model(model, cparams);
    if (ctx == nullptr) {
        LOGE("Failed to create context for model: %s", path.c_str());
        llama_model_free(model);
        return 0;
    }

    auto * handle = new LlamaHandle();
    handle->model = model;
    handle->ctx = ctx;
    handle->n_ctx = static_cast<int32_t>(cparams.n_ctx);
    handle->n_batch = static_cast<int32_t>(cparams.n_batch);
    LOGI("Loaded model %s (n_ctx=%d, n_batch=%d, threads=%d/%d)",
         path.c_str(), handle->n_ctx, handle->n_batch, cparams.n_threads, cparams.n_threads_batch);
    return reinterpret_cast<jlong>(handle);
}

JNIEXPORT void JNICALL
Java_agent_brain_LlamaModel_nativeFreeModel(JNIEnv * /*env*/, jclass /*clazz*/, jlong handlePtr) {
    auto * handle = reinterpret_cast<LlamaHandle *>(handlePtr);
    if (handle == nullptr) return;
    if (handle->ctx != nullptr) {
        llama_free(handle->ctx);
        handle->ctx = nullptr;
    }
    if (handle->model != nullptr) {
        llama_model_free(handle->model);
        handle->model = nullptr;
    }
    delete handle;
}

JNIEXPORT void JNICALL
Java_agent_brain_LlamaModel_nativeCancel(JNIEnv * /*env*/, jclass /*clazz*/, jlong handlePtr) {
    auto * handle = reinterpret_cast<LlamaHandle *>(handlePtr);
    if (handle != nullptr) {
        handle->cancelled.store(true);
    }
}

JNIEXPORT jintArray JNICALL
Java_agent_brain_LlamaModel_nativeGenerate(
        JNIEnv * env,
        jclass /*clazz*/,
        jlong handlePtr,
        jstring jPrompt,
        jint maxTokens,
        jfloat temp,
        jfloat topP,
        jint topK,
        jfloat repeatPenalty,
        jobjectArray jStopSequences,
        jobject callback) {
    auto * handle = reinterpret_cast<LlamaHandle *>(handlePtr);
    if (handle == nullptr || handle->ctx == nullptr || handle->model == nullptr) {
        return nullptr;
    }
    handle->cancelled.store(false);

    const char * c_prompt = env->GetStringUTFChars(jPrompt, nullptr);
    if (c_prompt == nullptr) return nullptr;
    std::string prompt(c_prompt);
    env->ReleaseStringUTFChars(jPrompt, c_prompt);

    std::vector<std::string> stops;
    if (jStopSequences != nullptr) {
        jsize n_stops = env->GetArrayLength(jStopSequences);
        for (jsize i = 0; i < n_stops; ++i) {
            auto jStop = static_cast<jstring>(env->GetObjectArrayElement(jStopSequences, i));
            if (jStop != nullptr) {
                const char * c_stop = env->GetStringUTFChars(jStop, nullptr);
                if (c_stop != nullptr) {
                    if (c_stop[0] != '\0') stops.emplace_back(c_stop);
                    env->ReleaseStringUTFChars(jStop, c_stop);
                }
                env->DeleteLocalRef(jStop);
            }
        }
    }

    jmethodID onTokenMethod = nullptr;
    if (callback != nullptr) {
        jclass cbClass = env->GetObjectClass(callback);
        onTokenMethod = env->GetMethodID(cbClass, "onToken", "(Ljava/lang/String;)V");
        env->DeleteLocalRef(cbClass);
    }

    const llama_vocab * vocab = llama_model_get_vocab(handle->model);
    int32_t max_prompt_tokens = handle->n_ctx - (maxTokens > 0 ? maxTokens : 64) - 4;
    if (max_prompt_tokens < 64) max_prompt_tokens = handle->n_ctx / 2;

    std::vector<llama_token> tokens(prompt.size() + 8);
    int32_t n_prompt = llama_tokenize(
            vocab,
            prompt.c_str(),
            static_cast<int32_t>(prompt.size()),
            tokens.data(),
            static_cast<int32_t>(tokens.size()),
            true,
            true);
    if (n_prompt < 0) {
        tokens.resize(static_cast<size_t>(-n_prompt));
        n_prompt = llama_tokenize(
                vocab,
                prompt.c_str(),
                static_cast<int32_t>(prompt.size()),
                tokens.data(),
                static_cast<int32_t>(tokens.size()),
                true,
                true);
    }
    if (n_prompt <= 0) {
        LOGE("Tokenization failed");
        return nullptr;
    }
    tokens.resize(static_cast<size_t>(n_prompt));

    if (n_prompt > max_prompt_tokens) {
        int32_t keep_start = max_prompt_tokens / 6;
        int32_t keep_end = max_prompt_tokens - keep_start;
        std::vector<llama_token> truncated;
        truncated.reserve(static_cast<size_t>(max_prompt_tokens));
        truncated.insert(truncated.end(), tokens.begin(), tokens.begin() + keep_start);
        truncated.insert(truncated.end(), tokens.end() - keep_end, tokens.end());
        tokens.swap(truncated);
        n_prompt = static_cast<int32_t>(tokens.size());
    }

    llama_memory_clear(llama_get_memory(handle->ctx), true);

    auto t_prefill_start = std::chrono::steady_clock::now();
    llama_batch batch = llama_batch_init(handle->n_batch, 0, 1);

    for (int32_t offset = 0; offset < n_prompt; offset += handle->n_batch) {
        if (handle->cancelled.load()) {
            llama_batch_free(batch);
            return nullptr;
        }
        int32_t chunk = std::min(handle->n_batch, n_prompt - offset);
        batch.n_tokens = chunk;
        for (int32_t i = 0; i < chunk; ++i) {
            bool is_last = (offset + i == n_prompt - 1);
            set_batch_token(batch, i, tokens[static_cast<size_t>(offset + i)], offset + i, is_last);
        }
        if (llama_decode(handle->ctx, batch) != 0) {
            LOGE("llama_decode failed during prefill at offset %d", offset);
            llama_batch_free(batch);
            return nullptr;
        }
    }
    auto t_prefill_end = std::chrono::steady_clock::now();
    int32_t prefill_ms = static_cast<int32_t>(
            std::chrono::duration_cast<std::chrono::milliseconds>(t_prefill_end - t_prefill_start).count());

    llama_sampler_chain_params sparams = llama_sampler_chain_default_params();
    llama_sampler * smpl = llama_sampler_chain_init(sparams);
    if (repeatPenalty != 1.0f) {
        llama_sampler_chain_add(smpl, llama_sampler_init_penalties(
                llama_vocab_n_tokens(vocab), 64, repeatPenalty, 0.0f, 0.0f));
    }
    if (temp <= 0.0f) {
        llama_sampler_chain_add(smpl, llama_sampler_init_greedy());
    } else {
        if (topK > 0) llama_sampler_chain_add(smpl, llama_sampler_init_top_k(topK));
        if (topP > 0.0f && topP < 1.0f) llama_sampler_chain_add(smpl, llama_sampler_init_top_p(topP, 1));
        llama_sampler_chain_add(smpl, llama_sampler_init_temp(temp));
        llama_sampler_chain_add(smpl, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));
    }

    auto t_gen_start = std::chrono::steady_clock::now();
    int32_t n_gen = 0;
    int32_t cur_pos = n_prompt;
    std::string generated;
    char piece_buf[256];

    for (int32_t step = 0; step < maxTokens; ++step) {
        if (handle->cancelled.load()) break;

        llama_token new_tok = llama_sampler_sample(smpl, handle->ctx, -1);
        if (llama_vocab_is_eog(vocab, new_tok)) break;
        llama_sampler_accept(smpl, new_tok);

        int32_t n_piece = llama_token_to_piece(vocab, new_tok, piece_buf, sizeof(piece_buf) - 1, 0, true);
        if (n_piece > 0) {
            piece_buf[n_piece] = '\0';
            std::string piece(piece_buf, static_cast<size_t>(n_piece));
            generated.append(piece);

            bool hit_stop = false;
            for (const auto & s : stops) {
                if (generated.size() >= s.size() &&
                    generated.compare(generated.size() - s.size(), s.size(), s) == 0) {
                    hit_stop = true;
                    break;
                }
            }

            if (!hit_stop && callback != nullptr && onTokenMethod != nullptr) {
                jstring jPiece = env->NewStringUTF(piece.c_str());
                if (jPiece != nullptr) {
                    env->CallVoidMethod(callback, onTokenMethod, jPiece);
                    env->DeleteLocalRef(jPiece);
                }
            }
            if (hit_stop) break;
        }

        ++n_gen;
        if (cur_pos >= handle->n_ctx - 1) break;

        batch.n_tokens = 1;
        set_batch_token(batch, 0, new_tok, cur_pos, true);
        ++cur_pos;
        if (llama_decode(handle->ctx, batch) != 0) {
            LOGE("llama_decode failed during generation at step %d", step);
            break;
        }
    }

    auto t_gen_end = std::chrono::steady_clock::now();
    int32_t gen_ms = static_cast<int32_t>(
            std::chrono::duration_cast<std::chrono::milliseconds>(t_gen_end - t_gen_start).count());

    llama_sampler_free(smpl);
    llama_batch_free(batch);

    LOGI("Prefill: %d tok in %d ms (%.1f tok/s) | Decode: %d tok in %d ms (%.1f tok/s)",
         n_prompt, prefill_ms, prefill_ms > 0 ? (n_prompt * 1000.0 / prefill_ms) : 0.0,
         n_gen, gen_ms, gen_ms > 0 ? (n_gen * 1000.0 / gen_ms) : 0.0);

    jintArray stats = env->NewIntArray(4);
    if (stats != nullptr) {
        jint vals[4] = { n_prompt, prefill_ms, n_gen, gen_ms };
        env->SetIntArrayRegion(stats, 0, 4, vals);
    }
    return stats;
}

JNIEXPORT jfloatArray JNICALL
Java_agent_brain_LlamaModel_nativeScoreOptions(
        JNIEnv * env,
        jclass /*clazz*/,
        jlong handlePtr,
        jstring jPrompt,
        jobjectArray jOptions) {
    auto * handle = reinterpret_cast<LlamaHandle *>(handlePtr);
    if (handle == nullptr || handle->ctx == nullptr || handle->model == nullptr || jOptions == nullptr) {
        return nullptr;
    }
    handle->cancelled.store(false);

    const char * c_prompt = env->GetStringUTFChars(jPrompt, nullptr);
    if (c_prompt == nullptr) return nullptr;
    std::string prompt(c_prompt);
    env->ReleaseStringUTFChars(jPrompt, c_prompt);

    jsize n_opts = env->GetArrayLength(jOptions);
    if (n_opts <= 0) return nullptr;

    const llama_vocab * vocab = llama_model_get_vocab(handle->model);
    std::vector<llama_token> option_tokens(static_cast<size_t>(n_opts), LLAMA_TOKEN_NULL);
    for (jsize i = 0; i < n_opts; ++i) {
        auto jOpt = static_cast<jstring>(env->GetObjectArrayElement(jOptions, i));
        if (jOpt != nullptr) {
            const char * c_opt = env->GetStringUTFChars(jOpt, nullptr);
            if (c_opt != nullptr) {
                std::string opt_str(c_opt);
                env->ReleaseStringUTFChars(jOpt, c_opt);
                std::vector<llama_token> tmp(8);
                int32_t nt = llama_tokenize(
                        vocab,
                        opt_str.c_str(),
                        static_cast<int32_t>(opt_str.size()),
                        tmp.data(),
                        static_cast<int32_t>(tmp.size()),
                        false,
                        false);
                if (nt > 0) {
                    option_tokens[static_cast<size_t>(i)] = tmp[0];
                }
            }
            env->DeleteLocalRef(jOpt);
        }
    }

    int32_t max_prompt_tokens = handle->n_ctx - 4;
    if (max_prompt_tokens < 64) max_prompt_tokens = handle->n_ctx / 2;

    std::vector<llama_token> tokens(prompt.size() + 8);
    int32_t n_prompt = llama_tokenize(
            vocab,
            prompt.c_str(),
            static_cast<int32_t>(prompt.size()),
            tokens.data(),
            static_cast<int32_t>(tokens.size()),
            true,
            true);
    if (n_prompt < 0) {
        tokens.resize(static_cast<size_t>(-n_prompt));
        n_prompt = llama_tokenize(
                vocab,
                prompt.c_str(),
                static_cast<int32_t>(prompt.size()),
                tokens.data(),
                static_cast<int32_t>(tokens.size()),
                true,
                true);
    }
    if (n_prompt <= 0) {
        LOGE("nativeScoreOptions: tokenization failed");
        return nullptr;
    }
    tokens.resize(static_cast<size_t>(n_prompt));

    if (n_prompt > max_prompt_tokens) {
        int32_t keep_start = max_prompt_tokens / 6;
        int32_t keep_end = max_prompt_tokens - keep_start;
        std::vector<llama_token> truncated;
        truncated.reserve(static_cast<size_t>(max_prompt_tokens));
        truncated.insert(truncated.end(), tokens.begin(), tokens.begin() + keep_start);
        truncated.insert(truncated.end(), tokens.end() - keep_end, tokens.end());
        tokens.swap(truncated);
        n_prompt = static_cast<int32_t>(tokens.size());
    }

    llama_memory_clear(llama_get_memory(handle->ctx), true);
    llama_batch batch = llama_batch_init(handle->n_batch, 0, 1);

    for (int32_t offset = 0; offset < n_prompt; offset += handle->n_batch) {
        if (handle->cancelled.load()) {
            llama_batch_free(batch);
            return nullptr;
        }
        int32_t chunk = std::min(handle->n_batch, n_prompt - offset);
        batch.n_tokens = chunk;
        for (int32_t i = 0; i < chunk; ++i) {
            bool is_last = (offset + i == n_prompt - 1);
            set_batch_token(batch, i, tokens[static_cast<size_t>(offset + i)], offset + i, is_last);
        }
        if (llama_decode(handle->ctx, batch) != 0) {
            LOGE("nativeScoreOptions: llama_decode failed at offset %d", offset);
            llama_batch_free(batch);
            return nullptr;
        }
    }
    llama_batch_free(batch);

    const float * logits = llama_get_logits_ith(handle->ctx, -1);
    if (logits == nullptr) {
        LOGE("nativeScoreOptions: null logits");
        return nullptr;
    }

    int32_t n_vocab = llama_vocab_n_tokens(vocab);
    std::vector<float> opt_logits(static_cast<size_t>(n_opts), -1e9f);
    float max_logit = -1e9f;
    for (jsize i = 0; i < n_opts; ++i) {
        llama_token tok = option_tokens[static_cast<size_t>(i)];
        if (tok >= 0 && tok < n_vocab) {
            float l = logits[tok];
            opt_logits[static_cast<size_t>(i)] = l;
            if (l > max_logit) max_logit = l;
        }
    }

    double sum_exp = 0.0;
    std::vector<float> probs(static_cast<size_t>(n_opts), 0.0f);
    for (jsize i = 0; i < n_opts; ++i) {
        double e = std::exp(static_cast<double>(opt_logits[static_cast<size_t>(i)] - max_logit));
        probs[static_cast<size_t>(i)] = static_cast<float>(e);
        sum_exp += e;
    }
    if (sum_exp > 0.0) {
        for (jsize i = 0; i < n_opts; ++i) {
            probs[static_cast<size_t>(i)] = static_cast<float>(probs[static_cast<size_t>(i)] / sum_exp);
        }
    }

    jfloatArray jProbs = env->NewFloatArray(n_opts);
    if (jProbs != nullptr) {
        env->SetFloatArrayRegion(jProbs, 0, n_opts, probs.data());
    }
    return jProbs;
}

} // extern "C"
