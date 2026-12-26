// P2.4 帧基准的 JVMTI 代理：只观察生产的 Bridge.frame / Bridge.renderFrame（都是 (long,int,int)byte[]），不改任何字节码或参数。
//
// 作用：JVMTI 的 NativeMethodBind 把这两个本地方法的实现指针换成钩子；钩子先调用原实现，再记录
// 本次调用的 op、返回的序列化字节数、原生耗时，以及引擎帧是否与上一帧逐字节相同，最后把四个数交给
// org.higurashi.aplus.lab.P24Bench.onFrame。这样帧字节数与原生耗时不必经过任何自写的模拟路径。
// P2.3 只有 frame；当前源码的 Bridge.step() 走 renderFrame（frame 只剩 op 10），所以两个都挂。
// 由 tests/frame_bench.py 用与被测 JNI 库同一编译器编译，经 -agentpath 载入；不进入 APK。
// 本文件按 C++ 编译：JDK 头在 C++ 下把 jvmtiEnv 定义成带 functions 成员的结构，所以一律写成
// jvmti->functions->Xxx(jvmti, ...)（C 写法 (*jvmti)->Xxx 在这里不能编译）。
#include <jvmti.h>
#include <jni.h>
#include <chrono>
#include <cstdio>
#include <cstring>
#include <vector>

namespace {

typedef jbyteArray (JNICALL *FrameFunction)(JNIEnv *, jobject, jlong, jint, jint);

const char* const kMethods[2] = {"frame", "renderFrame"};

bool verbose = false;  // -agentpath:<dll>=verbose 时向 stderr 报告绑定与最初几次调用，仅用于排查
FrameFunction real_impl[2] = {nullptr, nullptr};  // 与 kMethods 一一对应的原实现
jclass report_class = nullptr;
jmethodID report_method = nullptr;
bool report_failed = false;
std::vector<signed char> previous;
bool has_previous = false;

void disable(JNIEnv *env) {
    // 只清理代理自己造成的异常；生产调用本身的异常在进入报告前就已排除。
    if (verbose) {
        std::fprintf(stderr, "bench_agent: report disabled");
        if (env->ExceptionCheck()) env->ExceptionDescribe();
        std::fprintf(stderr, "\n");
    }
    if (env->ExceptionCheck()) env->ExceptionClear();
    report_failed = true;
    report_method = nullptr;
    if (report_class) { env->DeleteGlobalRef(report_class); report_class = nullptr; }
}

void resolve(JNIEnv *env) {
    // 在生产本地方法的调用上下文里 FindClass：使用声明该方法的类（Bridge）的类加载器。
    jclass local = env->FindClass("org/higurashi/aplus/lab/P24Bench");
    if (!local) { disable(env); return; }
    report_method = env->GetStaticMethodID(local, "onFrame", "(IIIJZ)V");  // op, value, bytes, nanos, same
    if (report_method) report_class = static_cast<jclass>(env->NewGlobalRef(local));
    env->DeleteLocalRef(local);
    if (!report_method || !report_class) disable(env);
}

long long hook_calls = 0;

/** 两个本地方法共用的观察逻辑：先跑原实现并计时，再记录字节数、逐字节相同与否，最后回调驱动。 */
jbyteArray observe(JNIEnv *env, jobject self, jlong pointer, jint op, jint value, int which) {
    const std::chrono::steady_clock::time_point begin = std::chrono::steady_clock::now();
    jbyteArray result = real_impl[which](env, self, pointer, op, value);
    const long long nanos =
        std::chrono::duration_cast<std::chrono::nanoseconds>(std::chrono::steady_clock::now() - begin).count();
    if (verbose && ++hook_calls <= 3)
        std::fprintf(stderr, "bench_agent: hook %s call %lld op=%d result=%p exception=%d\n", kMethods[which], hook_calls, op,
                     result, env->ExceptionCheck() ? 1 : 0);
    if (env->ExceptionCheck()) return result;  // 生产异常原样交还，不再做任何 JNI 调用
    const jint length = result ? env->GetArrayLength(result) : -1;
    jboolean same = JNI_FALSE;
    if (result && (op == 0 || op == 22 || op == 23)) {
        std::vector<signed char> bytes(static_cast<size_t>(length));
        env->GetByteArrayRegion(result, 0, length, bytes.data());
        same = has_previous && previous.size() == bytes.size() &&
                       std::memcmp(previous.data(), bytes.data(), bytes.size()) == 0 ? JNI_TRUE : JNI_FALSE;
        previous.swap(bytes);
        has_previous = true;
    }
    if (!report_failed) {
        if (!report_class) resolve(env);
        if (!report_failed) {
            env->CallStaticVoidMethod(report_class, report_method, op, value, length, static_cast<jlong>(nanos), same);
            if (env->ExceptionCheck()) { env->ExceptionDescribe(); disable(env); }
        }
    }
    return result;
}

jbyteArray JNICALL hooked_frame(JNIEnv *env, jobject self, jlong pointer, jint op, jint value) {
    return observe(env, self, pointer, op, value, 0);
}

jbyteArray JNICALL hooked_render_frame(JNIEnv *env, jobject self, jlong pointer, jint op, jint value) {
    return observe(env, self, pointer, op, value, 1);
}

void JNICALL on_native_method_bind(jvmtiEnv *jvmti, JNIEnv *jni, jthread thread, jmethodID method,
                                   void *address, void **replacement) {
    (void) thread;
    if (!address || !replacement || !jni) return;
    char *name = nullptr, *signature = nullptr, *generic = nullptr, *owner = nullptr;
    jclass declaring = nullptr;
    int which = -1;  // 命中 kMethods 的哪一个；-1 表示不是要观察的方法
    bool hooked = false;
    jvmtiError nameError = jvmti->functions->GetMethodName(jvmti, method, &name, &signature, &generic);
    if (nameError == JVMTI_ERROR_NONE && name && signature && std::strcmp(signature, "(JII)[B") == 0) {
        for (int i = 0; i < 2 && which < 0; i++)
            if (std::strcmp(name, kMethods[i]) == 0) which = i;
    }
    if (which >= 0 &&
        jvmti->functions->GetMethodDeclaringClass(jvmti, method, &declaring) == JVMTI_ERROR_NONE &&
        jvmti->functions->GetClassSignature(jvmti, declaring, &owner, nullptr) == JVMTI_ERROR_NONE &&
        !(owner && std::strcmp(owner, "Lorg/higurashi/aplus/lab/Bridge;") == 0))
        which = -1;  // 同名同签名但不在 Bridge 上：不碰
    if (which >= 0 && real_impl[which] == nullptr) {
        real_impl[which] = reinterpret_cast<FrameFunction>(address);
        *replacement = reinterpret_cast<void *>(which == 0 ? hooked_frame : hooked_render_frame);
        hooked = true;
    }
    if (verbose)
        std::fprintf(stderr, "bench_agent: bind %s%s owner=%s error=%d which=%d hooked=%d\n",
                     name ? name : "?", signature ? signature : "?", owner ? owner : "?", nameError, which,
                     hooked ? 1 : 0);
    if (name) jvmti->functions->Deallocate(jvmti, reinterpret_cast<unsigned char *>(name));
    if (signature) jvmti->functions->Deallocate(jvmti, reinterpret_cast<unsigned char *>(signature));
    if (generic) jvmti->functions->Deallocate(jvmti, reinterpret_cast<unsigned char *>(generic));
    if (owner) jvmti->functions->Deallocate(jvmti, reinterpret_cast<unsigned char *>(owner));
    if (declaring) jni->DeleteLocalRef(declaring);
}

}  // namespace

extern "C" JNIEXPORT jint JNICALL Agent_OnLoad(JavaVM *vm, char *options, void *reserved) {
    (void) reserved;
    verbose = options && std::strstr(options, "verbose") != nullptr;
    jvmtiEnv *jvmti = nullptr;
    if (vm->GetEnv(reinterpret_cast<void **>(&jvmti), JVMTI_VERSION_1_2) != JNI_OK || !jvmti) return JNI_ERR;
    jvmtiCapabilities capabilities;
    std::memset(&capabilities, 0, sizeof capabilities);
    capabilities.can_generate_native_method_bind_events = 1;
    jvmtiError cap = jvmti->functions->AddCapabilities(jvmti, &capabilities);
    if (verbose) std::fprintf(stderr, "bench_agent: onload AddCapabilities=%d\n", cap);
    if (cap != JVMTI_ERROR_NONE) return JNI_ERR;
    jvmtiEventCallbacks callbacks;
    std::memset(&callbacks, 0, sizeof callbacks);
    callbacks.NativeMethodBind = &on_native_method_bind;
    if (jvmti->functions->SetEventCallbacks(jvmti, &callbacks, sizeof callbacks) != JVMTI_ERROR_NONE) return JNI_ERR;
    jvmtiError mode = jvmti->functions->SetEventNotificationMode(jvmti, JVMTI_ENABLE, JVMTI_EVENT_NATIVE_METHOD_BIND, nullptr);
    if (verbose) std::fprintf(stderr, "bench_agent: onload SetEventNotificationMode=%d\n", mode);
    if (mode != JVMTI_ERROR_NONE) return JNI_ERR;
    return JNI_OK;
}
