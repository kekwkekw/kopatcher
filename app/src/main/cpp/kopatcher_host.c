#include <jni.h>
#include <android/log.h>
#include <dlfcn.h>
#include <dirent.h>
#include <stdint.h>
#include <stdio.h>
#include <errno.h>
#include <string.h>
#include <stdlib.h>
#include <sys/stat.h>
#include <fcntl.h>
#include <unistd.h>
#include <stdbool.h>
#include <host_runtime_contract.h>

static void* g_crypto = NULL;
static char g_corelib_dir[4096] = {0};
static char g_log_path[4096] = {0};

static size_t get_runtime_property(const char* key, char* buffer, size_t capacity, void* ctx) {
    (void)ctx;
    if (!key || strcmp(key, HOST_PROPERTY_SYSTEM_CORELIB_DIRECTORY) != 0)
        return (size_t)-1;
    size_t required = strlen(g_corelib_dir) + 1;
    if (buffer && capacity >= required)
        memcpy(buffer, g_corelib_dir, required);
    return required;
}

static void log_native_error(const char* msg) {
    if (!msg) return;
    __android_log_write(ANDROID_LOG_ERROR, "KoPatcherHost", msg);
    if (g_log_path[0] == '\0') return;
    int fd = open(g_log_path, O_WRONLY | O_APPEND | O_CREAT | O_CLOEXEC, 0600);
    if (fd >= 0) {
        const char* prefix = "[NativeError] ";
        (void)write(fd, prefix, strlen(prefix));
        (void)write(fd, msg, strlen(msg));
        (void)write(fd, "\n", 1);
        close(fd);
    }
}

static const void* resolve_android_crypto(const char* lib, const char* sym) {
    if (g_crypto && lib && strcmp(lib, "System.Security.Cryptography.Native.Android") == 0)
        return dlsym(g_crypto, sym);
    return NULL;
}

typedef jint (*init_crypto_fn)(JavaVM*, jobject);
typedef int (*coreclr_initialize_fn)(
    const char*, const char*, int, const char**, const char**, void**, unsigned int*);
typedef int (*coreclr_execute_assembly_fn)(
    void*, unsigned int, int, const char**, const char*, unsigned int*);
typedef void (*coreclr_set_error_writer_fn)(void (*)(const char*));

JNIEXPORT jint JNICALL
Java_kr_kopatcher_app_engine_PatchWorkerService_runCoreClrEngine(
    JNIEnv* env,
    jobject thiz,
    jstring managedDirJ,
    jstring nativeDirJ,
    jstring requestPathJ,
    jobject classLoader,
    jint memoryLimitMb,
    jboolean translated_arm
) {
    (void)thiz;
    const char* managed_dir = (*env)->GetStringUTFChars(env, managedDirJ, NULL);
    const char* native_dir = (*env)->GetStringUTFChars(env, nativeDirJ, NULL);
    const char* request_path = (*env)->GetStringUTFChars(env, requestPathJ, NULL);
    if (!managed_dir || !native_dir || !request_path) {
        if (managed_dir) (*env)->ReleaseStringUTFChars(env, managedDirJ, managed_dir);
        if (native_dir) (*env)->ReleaseStringUTFChars(env, nativeDirJ, native_dir);
        if (request_path) (*env)->ReleaseStringUTFChars(env, requestPathJ, request_path);
        return -1;
    }

    int ret = -1;
    char job_dir[4096] = {0};
    char tmp_dir[4096] = {0};
    char path_buf[4096] = {0};
    char entry_assembly[4096] = {0};
    char* tpa = NULL;

    const char* last_slash = strrchr(request_path, '/');
    size_t job_len = last_slash ? (size_t)(last_slash - request_path) : 0;
    if (job_len == 0 || job_len >= sizeof(job_dir)) {
        ret = -2;
        goto cleanup;
    }
    memcpy(job_dir, request_path, job_len);
    job_dir[job_len] = '\0';

    snprintf(g_log_path, sizeof(g_log_path), "%s/native.log", job_dir);
    snprintf(tmp_dir, sizeof(tmp_dir), "%s/tmp", job_dir);
    if (mkdir(tmp_dir, 0700) != 0 && errno != EEXIST) {
        log_native_error("Failed to create engine tmp dir");
        ret = -15;
        goto cleanup;
    }
    setenv("TMPDIR", tmp_dir, 1);

    if (memoryLimitMb >= 512 && memoryLimitMb <= 4096) {
        char hex_limit[32];
        snprintf(hex_limit, sizeof(hex_limit), "%llx",
                 (unsigned long long)memoryLimitMb * 1024ULL * 1024ULL);
        setenv("DOTNET_GCHeapHardLimit", hex_limit, 1);
    } else {
        unsetenv("DOTNET_GCHeapHardLimit");
    }

    JavaVM* vm = NULL;
    if ((*env)->GetJavaVM(env, &vm) != JNI_OK) {
        log_native_error("GetJavaVM failed");
        ret = -11;
        goto cleanup;
    }

    snprintf(path_buf, sizeof(path_buf), "%s/libSystem.Security.Cryptography.Native.Android.so", native_dir);
    g_crypto = dlopen(path_buf, RTLD_NOW | RTLD_LOCAL);
    if (!g_crypto) {
        log_native_error(dlerror());
        ret = -10;
        goto cleanup;
    }
    init_crypto_fn init_crypto = (init_crypto_fn)dlsym(g_crypto, "AndroidCryptoNative_InitWithClassLoader");
    if (!init_crypto || init_crypto(vm, classLoader) != JNI_VERSION_1_6 || (*env)->ExceptionCheck(env)) {
        log_native_error("AndroidCryptoNative_InitWithClassLoader failed");
        ret = -11;
        goto cleanup;
    }

    snprintf(path_buf, sizeof(path_buf), "%s/libcoreclr.so", native_dir);
    void* coreclr = dlopen(path_buf, RTLD_NOW | RTLD_LOCAL);
    if (!coreclr) {
        log_native_error(dlerror());
        ret = -12;
        goto cleanup;
    }
    coreclr_initialize_fn coreclr_initialize =
        (coreclr_initialize_fn)dlsym(coreclr, "coreclr_initialize");
    coreclr_execute_assembly_fn coreclr_execute_assembly =
        (coreclr_execute_assembly_fn)dlsym(coreclr, "coreclr_execute_assembly");
    coreclr_set_error_writer_fn coreclr_set_error_writer =
        (coreclr_set_error_writer_fn)dlsym(coreclr, "coreclr_set_error_writer");
    if (!coreclr_initialize || !coreclr_execute_assembly) {
        log_native_error("Missing CoreCLR hosting exports");
        ret = -13;
        goto cleanup;
    }
    if (coreclr_set_error_writer) coreclr_set_error_writer(log_native_error);

    DIR* dir = opendir(managed_dir);
    if (!dir) {
        log_native_error("Cannot open managed assembly directory");
        ret = -14;
        goto cleanup;
    }
    size_t tpa_cap = 65536;
    size_t tpa_len = 0;
    tpa = (char*)malloc(tpa_cap);
    if (!tpa) {
        closedir(dir);
        ret = -16;
        goto cleanup;
    }
    tpa[0] = '\0';
    size_t mdir_len = strlen(managed_dir);
    struct dirent* entry;
    while ((entry = readdir(dir)) != NULL) {
        const char* name = entry->d_name;
        size_t nlen = strlen(name);
        if (nlen > 4 && strcmp(name + nlen - 4, ".dll") == 0) {
            size_t add = (tpa_len > 0 ? 1 : 0) + mdir_len + 1 + nlen;
            if (tpa_len + add + 1 > tpa_cap) {
                tpa_cap = (tpa_len + add + 1) * 2;
                char* next = (char*)realloc(tpa, tpa_cap);
                if (!next) {
                    closedir(dir);
                    ret = -16;
                    goto cleanup;
                }
                tpa = next;
            }
            if (tpa_len > 0) tpa[tpa_len++] = ':';
            memcpy(tpa + tpa_len, managed_dir, mdir_len);
            tpa_len += mdir_len;
            tpa[tpa_len++] = '/';
            memcpy(tpa + tpa_len, name, nlen);
            tpa_len += nlen;
            tpa[tpa_len] = '\0';
        }
    }
    closedir(dir);

    snprintf(g_corelib_dir, sizeof(g_corelib_dir), "%s", managed_dir);
    static struct host_runtime_contract contract;
    memset(&contract, 0, sizeof(contract));
    contract.size = sizeof(contract);
    contract.get_runtime_property = get_runtime_property;
    contract.pinvoke_override = resolve_android_crypto;

    char contract_addr[32];
    char override_addr[32];
    snprintf(contract_addr, sizeof(contract_addr), "%llu", (unsigned long long)(uintptr_t)&contract);
    snprintf(override_addr, sizeof(override_addr), "%llu", (unsigned long long)(uintptr_t)&resolve_android_crypto);

    const char* keys[] = {
        "TRUSTED_PLATFORM_ASSEMBLIES",
        "APP_PATHS",
        "NATIVE_DLL_SEARCH_DIRECTORIES",
        "APP_CONTEXT_BASE_DIRECTORY",
        "RUNTIME_IDENTIFIER",
        "System.Globalization.Invariant",
        "System.Globalization.PredefinedCulturesOnly",
        "PINVOKE_OVERRIDE",
        "HOST_RUNTIME_CONTRACT",
        "System.GC.Concurrent"
    };
    const char* values[] = {
        tpa,
        managed_dir,
        native_dir,
        managed_dir,
        "android-arm64",
        "true",
        "true",
        override_addr,
        contract_addr,
        "false"
    };

    // Limit the workaround for the observed .NET BGC crash to this isolated
    // worker on native-bridge devices. Leave native ARM64 GC defaults intact.
    _Static_assert(sizeof(keys) == sizeof(values), "CoreCLR property count");
    int property_count = (int)(sizeof(keys) / sizeof(keys[0]));
    if (!translated_arm) {
        --property_count;
    } else {
        __android_log_write(ANDROID_LOG_INFO, "KoPatcherHost", "ARM translation: blocking GC");
    }
    void* handle = NULL;
    unsigned int domain_id = 0;
    snprintf(entry_assembly, sizeof(entry_assembly), "%s/KoPatcher.Engine.dll", managed_dir);
    int status = coreclr_initialize(
        entry_assembly,
        "KoPatcher",
        property_count,
        keys,
        values,
        &handle,
        &domain_id
    );
    if (status < 0) {
        char msg[128];
        snprintf(msg, sizeof(msg), "coreclr_initialize failed: %d", status);
        log_native_error(msg);
        ret = status;
        goto cleanup;
    }

    const char* args[] = { request_path };
    unsigned int exit_code = 1;
    status = coreclr_execute_assembly(handle, domain_id, 1, args, entry_assembly, &exit_code);
    if (status < 0) {
        char msg[128];
        snprintf(msg, sizeof(msg), "coreclr_execute_assembly failed: %d", status);
        log_native_error(msg);
        ret = status;
        goto cleanup;
    }
    ret = (int)exit_code;

cleanup:
    free(tpa);
    (*env)->ReleaseStringUTFChars(env, managedDirJ, managed_dir);
    (*env)->ReleaseStringUTFChars(env, nativeDirJ, native_dir);
    (*env)->ReleaseStringUTFChars(env, requestPathJ, request_path);
    return ret;
}
