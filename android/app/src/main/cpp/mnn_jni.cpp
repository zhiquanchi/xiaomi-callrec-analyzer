#include <jni.h>
#include <android/log.h>
#include <llm/llm.hpp>
#include <ostream>
#include <string>

using namespace MNN::Transformer;

#define TAG "MnnJni"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

struct MnnEngine {
    std::shared_ptr<Llm> llm;
};

/** 把 MNN 的流式输出转发给 Kotlin 回调；只有凑成完整 UTF-8 才 flush。 */
class JniBuf : public std::streambuf {
public:
    JniBuf(JNIEnv * env, jobject cb) : env_(env), cb_(cb) {
        if (cb_) {
            jclass c = env->GetObjectClass(cb);
            mid_ = env->GetMethodID(c, "onToken", "(Ljava/lang/String;)V");
        }
    }
    std::string text;
protected:
    int_type overflow(int_type c) override {
        if (!traits_type::eq_int_type(c, traits_type::eof())) {
            char ch = static_cast<char>(c);
            text.push_back(ch);
            buf_.push_back(ch);
            if ((ch & 0x80) == 0 || (ch & 0xC0) == 0xC0) {
                // ASCII 结尾或新的多字节起始字节 → 说明之前的字符已完整
                if (!buf_.empty() && (ch & 0xC0) == 0xC0 && buf_.size() > 1) {
                    std::string head = buf_.substr(0, buf_.size() - 1);
                    flushText(head);
                    buf_ = std::string(1, ch);
                } else if ((ch & 0x80) == 0) {
                    flushAll();
                }
            }
        }
        return c;
    }
    int sync() override { flushAll(); return 0; }
private:
    void flushText(const std::string & s) {
        if (s.empty() || !cb_ || !mid_) return;
        jstring js = env_->NewStringUTF(s.c_str());
        env_->CallVoidMethod(cb_, mid_, js);
        env_->DeleteLocalRef(js);
    }
    void flushAll() {
        if (!buf_.empty()) { flushText(buf_); buf_.clear(); }
    }
    JNIEnv * env_;
    jobject cb_;
    jmethodID mid_ = nullptr;
    std::string buf_;
};

extern "C" JNIEXPORT jlong JNICALL
Java_com_zeerd_real_1timetranscriptionapp_callrec_MnnLlm_nativeLoad(
        JNIEnv * env, jobject, jstring jdir, jint threads, jstring jbackend) {
    const char * dir = env->GetStringUTFChars(jdir, nullptr);
    std::string dirStr(dir);
    env->ReleaseStringUTFChars(jdir, dir);
    // MNN 的 createLLM 对目录不会自动读 config.json，需要显式传 config.json 路径
    if (!dirStr.empty() && dirStr.back() != '/') dirStr.push_back('/');
    Llm * llm = Llm::createLLM(dirStr + "config.json");
    if (!llm) { LOGE("createLLM failed: %s", dirStr.c_str()); return 0; }
    const char * backend = jbackend ? env->GetStringUTFChars(jbackend, nullptr) : "cpu";
    std::string backendStr(backend && backend[0] ? backend : "cpu");
    if (jbackend) env->ReleaseStringUTFChars(jbackend, backend);
    std::string cfg = "{\"thread_num\":" + std::to_string(threads) +
                      ",\"backend_type\":\"" + backendStr + "\",\"precision\":\"low\",\"memory\":\"low\"}";
    llm->set_config(cfg);
    if (!llm->load()) {
        LOGE("llm load failed");
        delete llm;
        return 0;
    }
    auto * e = new MnnEngine();
    e->llm.reset(llm);
    LOGI("MNN llm loaded, threads=%d", threads);
    return reinterpret_cast<jlong>(e);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_zeerd_real_1timetranscriptionapp_callrec_MnnLlm_nativeGenerate(
        JNIEnv * env, jobject, jlong handle, jstring jsystem, jstring juser, jint maxTokens, jobject cb) {
    auto * e = reinterpret_cast<MnnEngine *>(handle);
    if (!e || !e->llm) return env->NewStringUTF("");

    const char * sys = jsystem ? env->GetStringUTFChars(jsystem, nullptr) : nullptr;
    const char * usr = env->GetStringUTFChars(juser, nullptr);
    ChatMessages msgs;
    if (sys && sys[0] != '\0') msgs.push_back({"system", std::string(sys)});
    msgs.push_back({"user", std::string(usr)});
    if (sys) env->ReleaseStringUTFChars(jsystem, sys);
    env->ReleaseStringUTFChars(juser, usr);

    JniBuf buf(env, cb);
    std::ostream os(&buf);
    e->llm->reset();
    e->llm->response(msgs, &os, "<eop>", maxTokens);
    os.flush();
    return env->NewStringUTF(buf.text.c_str());
}

extern "C" JNIEXPORT void JNICALL
Java_com_zeerd_real_1timetranscriptionapp_callrec_MnnLlm_nativeFree(JNIEnv *, jobject, jlong handle) {
    auto * e = reinterpret_cast<MnnEngine *>(handle);
    if (!e) return;
    e->llm.reset();
    delete e;
    LOGI("MNN engine freed");
}
