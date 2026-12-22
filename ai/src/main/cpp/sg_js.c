#include <jni.h>
#include <math.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include "quickjs.h"

#define SCRIPT_FILENAME "<sgline-script>"

enum {
  MEMORY_LIMIT = 16 << 20,
  STACK_LIMIT = 256 << 10,
  JSON_LIMIT_CHARS = 1 << 20,
  CURVE_LIMIT_BYTES = 256 << 10,
  ERROR_LIMIT_CHARS = 400,
  CURVE_TIMEOUT_MS = 200,
  QUICKJS_TAKE_ERROR_BACKTRACE = 2,
};

typedef struct {
  JSRuntime *runtime;
  JSContext *ctx;
  JSValue bootstrap;
  int64_t deadline_ns;
  uint32_t random_state;
} Sandbox;

// The vendored QuickJS-ng 0.18 core records the last exception trace even
// for primitive throws. This is the same bridge used by its standard shell.
extern uintptr_t js_std_cmd(int command, ...);

// The getters are retained privately so diagnostic and curve reads don't call
// properties defined by the script. No clock, module loader or job loop is installed.
static const char kBootstrap[] =
    "delete globalThis.Atomics;\n"
    "delete globalThis.SharedArrayBuffer;\n"
    "delete globalThis.queueMicrotask;\n"
    "delete Array.fromAsync;\n"
    "Object.defineProperties(Error, {\n"
    "  prepareStackTrace: {value: undefined, writable: false, configurable: false},\n"
    "  stackTraceLimit: {value: 10, writable: false, configurable: false}\n"
    "});\n"
    "Object.freeze([Object.getOwnPropertyDescriptor(Error.prototype, 'stack').get,\n"
    "  Object.getOwnPropertyDescriptor(Object.getPrototypeOf(Float32Array.prototype), 'length').get]);";

static int64_t now_ns(void) {
  struct timespec now;
  if (clock_gettime(CLOCK_MONOTONIC, &now) != 0) return -1;
  return (int64_t)now.tv_sec * 1000000000 + now.tv_nsec;
}

static bool deadline_reached(const Sandbox *sandbox) {
  int64_t now = now_ns();
  return now < 0 || now >= sandbox->deadline_ns;
}

static int on_interrupt(JSContext *ctx, void *opaque) {
  (void)ctx;
  return deadline_reached(opaque);
}

// Mulberry32 from the script prototype, with a fresh zero seed per evaluation.
static JSValue seeded_random(JSContext *ctx, JSValueConst self, int argc,
                             JSValueConst *argv) {
  (void)self;
  (void)argc;
  (void)argv;
  Sandbox *sandbox = JS_GetContextOpaque(ctx);
  uint32_t state = (sandbox->random_state += UINT32_C(0x6D2B79F5));
  uint32_t value = (state ^ (state >> 15)) * (1u | state);
  value ^= value + (value ^ (value >> 7)) * (61u | value);
  return JS_NewFloat64(ctx, (double)(value ^ (value >> 14)) / 4294967296.0);
}

static int init_sandbox(Sandbox *sandbox) {
  sandbox->bootstrap = JS_UNDEFINED;
  sandbox->runtime = JS_NewRuntime();
  if (sandbox->runtime == NULL) return -1;
  JS_SetMemoryLimit(sandbox->runtime, MEMORY_LIMIT);
  JS_SetMaxStackSize(sandbox->runtime, STACK_LIMIT);

  JSContext *ctx = (sandbox->ctx = JS_NewContextRaw(sandbox->runtime));
  if (ctx == NULL || JS_AddIntrinsicBaseObjects(ctx) < 0 ||
      JS_AddIntrinsicEval(ctx) < 0 || JS_AddIntrinsicJSON(ctx) < 0 ||
      JS_AddIntrinsicRegExp(ctx) < 0 || JS_AddIntrinsicMapSet(ctx) < 0 ||
      JS_AddIntrinsicTypedArrays(ctx) < 0) {
    return -1;
  }
  // The vendored revision installs BigInt with the base objects.
  JS_AddIntrinsicRegExpCompiler(ctx);
  JS_SetContextOpaque(ctx, sandbox);

  JSValue global = JS_GetGlobalObject(ctx);
  JSValue math = JS_GetPropertyStr(ctx, global, "Math");
  JS_FreeValue(ctx, global);
  if (JS_IsException(math)) return -1;
  JSValue random = JS_NewCFunction(ctx, seeded_random, "random", 0);
  int installed = JS_IsException(random) ? -1 : JS_DefinePropertyValueStr(
      ctx, math, "random", random, JS_PROP_WRITABLE | JS_PROP_CONFIGURABLE);
  JS_FreeValue(ctx, math);
  if (installed <= 0) return -1;

  sandbox->bootstrap = JS_Eval(ctx, kBootstrap, sizeof(kBootstrap) - 1,
                              "<sgline-bootstrap>", JS_EVAL_FLAG_STRICT);
  return JS_IsException(sandbox->bootstrap) ? -1 : 0;
}

static void destroy_sandbox(Sandbox *sandbox, JSValue result) {
  if (sandbox->ctx != NULL) {
    JS_FreeValue(sandbox->ctx, result);
    JS_FreeValue(sandbox->ctx, sandbox->bootstrap);
    JS_FreeContext(sandbox->ctx);
  }
  if (sandbox->runtime != NULL) JS_FreeRuntime(sandbox->runtime);
}

static void throw_argument(JNIEnv *env, const char *ascii_message) {
  jclass type = (*env)->FindClass(env, "java/lang/IllegalArgumentException");
  if (type != NULL) (*env)->ThrowNew(env, type, ascii_message);
}

static void throw_message(JNIEnv *env, jstring message) {
  jclass type = (*env)->FindClass(env, "java/lang/IllegalArgumentException");
  if (type == NULL) return;
  jmethodID init = (*env)->GetMethodID(env, type, "<init>", "(Ljava/lang/String;)V");
  if (init == NULL) return;
  jthrowable error = (*env)->NewObject(env, type, init, message);
  if (error != NULL) (*env)->Throw(env, error);
}

static JSValue take_backtrace(JSContext *ctx) {
  JSValue trace = JS_UNDEFINED;
  js_std_cmd(QUICKJS_TAKE_ERROR_BACKTRACE, ctx, &trace);
  return trace;
}

static jint trace_line(JSContext *ctx, JSValueConst trace) {
  if (!JS_IsString(trace)) return 0;
  const char *text = JS_ToCString(ctx, trace);
  if (text == NULL) return 0;
  const char *location = strstr(text, SCRIPT_FILENAME ":");
  jint line = 0;
  if (location != NULL) {
    const char *begin = location + sizeof(SCRIPT_FILENAME);
    char *end;
    long number = strtol(begin, &end, 10);
    if (end != begin && *end == ':' && number > 0 && number <= INT32_MAX) {
      line = (jint)number;
    }
  }
  JS_FreeCString(ctx, text);
  return line;
}

static JSValue own_error_message(JSContext *ctx, JSValueConst error) {
  JSAtom name = JS_NewAtom(ctx, "message");
  if (name == JS_ATOM_NULL) return JS_UNDEFINED;
  JSPropertyDescriptor property;
  int found = JS_GetOwnProperty(ctx, &property, error, name);
  JS_FreeAtom(ctx, name);
  if (found <= 0) return JS_UNDEFINED;
  JS_FreeValue(ctx, property.getter);
  JS_FreeValue(ctx, property.setter);
  return property.value;
}

static void report_script_error(JNIEnv *env, Sandbox *sandbox, jintArray error_line) {
  JSContext *ctx = sandbox->ctx;
  bool timed_out = deadline_reached(sandbox);
  JSValue error = JS_GetException(ctx);
  JSValue trace = take_backtrace(ctx);
  JSValue message = JS_UNDEFINED;
  jint line = 0;
  if (JS_IsError(error)) {
    if (!timed_out) {
      JSValue getter = JS_GetPropertyUint32(ctx, sandbox->bootstrap, 0);
      JSValue stack = JS_Call(ctx, getter, error, 0, NULL);
      line = trace_line(ctx, stack);
      JS_FreeValue(ctx, stack);
      JS_FreeValue(ctx, getter);
      message = own_error_message(ctx, error);
    }
  } else if (JS_IsString(error)) {
    message = JS_DupValue(ctx, error);
  }
  if (line == 0) line = trace_line(ctx, trace);
  if (line != 0) (*env)->SetIntArrayRegion(env, error_line, 0, 1, &line);

  if (!(*env)->ExceptionCheck(env)) {
    if (timed_out) {
      throw_argument(env, "JavaScript execution timed out");
    } else {
      size_t length;
      const uint16_t *chars = JS_IsString(message) ?
          JS_ToCStringLenUTF16(ctx, &length, message) : NULL;
      if (chars == NULL) {
        throw_argument(env, "JavaScript evaluation failed");
      } else {
        if (length > ERROR_LIMIT_CHARS) {
          length = ERROR_LIMIT_CHARS;
          if (chars[length - 1] >= 0xd800 && chars[length - 1] <= 0xdbff) length--;
        }
        jstring text = (*env)->NewString(env, chars, (jsize)length);
        JS_FreeCStringUTF16(ctx, chars);
        if (text != NULL) throw_message(env, text);
      }
    }
  }
  JS_FreeValue(ctx, message);
  JS_FreeValue(ctx, trace);
  JS_FreeValue(ctx, error);
}

static JSValue evaluate(JNIEnv *env, Sandbox *sandbox, jbyteArray source,
                        jint timeout_ms, jintArray error_line) {
  jsize length = (*env)->GetArrayLength(env, source);
  char *bytes = malloc((size_t)length + 1);
  if (bytes == NULL) {
    throw_argument(env, "Cannot allocate JavaScript source buffer");
    return JS_EXCEPTION;
  }
  (*env)->GetByteArrayRegion(env, source, 0, length, (jbyte *)bytes);
  if ((*env)->ExceptionCheck(env)) {
    free(bytes);
    return JS_EXCEPTION;
  }
  bytes[length] = '\0';
  if (init_sandbox(sandbox) < 0) {
    free(bytes);
    throw_argument(env, "Cannot initialize JavaScript sandbox");
    return JS_EXCEPTION;
  }

  // Cold engine setup is outside the user script's budget.
  int64_t start = now_ns();
  if (start < 0) {
    free(bytes);
    throw_argument(env, "Cannot start JavaScript execution timer");
    return JS_EXCEPTION;
  }
  sandbox->deadline_ns = start + (int64_t)timeout_ms * 1000000;
  JS_SetInterruptHandler(sandbox->runtime, on_interrupt, sandbox);
  JSValue result = JS_Eval(sandbox->ctx, bytes, (size_t)length, SCRIPT_FILENAME,
                           JS_EVAL_TYPE_GLOBAL | JS_EVAL_FLAG_STRICT);
  free(bytes);
  if (JS_IsException(result)) {
    report_script_error(env, sandbox, error_line);
  } else if (deadline_reached(sandbox)) {
    JS_FreeValue(sandbox->ctx, result);
    throw_argument(env, "JavaScript execution timed out");
    return JS_EXCEPTION;
  }
  return result;
}

static JSValue json_replacer(JSContext *ctx, JSValueConst self, int argc,
                             JSValueConst *argv) {
  (void)self;
  (void)argc;
  if (deadline_reached(JS_GetContextOpaque(ctx))) {
    return JS_ThrowInternalError(ctx, "JavaScript execution timed out");
  }
  JSValueConst value = argv[1];
  const char *key;
  if (JS_IsBigInt(value)) {
    key = "$int";
  } else if (JS_IsNumber(value)) {
    double number;
    if (JS_ToFloat64(ctx, &number, value) < 0) return JS_EXCEPTION;
    if (isfinite(number)) return JS_DupValue(ctx, value);
    key = "$num";
  } else {
    return JS_DupValue(ctx, value);
  }

  JSValue marker = JS_NewObjectProto(ctx, JS_NULL);
  if (JS_IsException(marker)) return marker;
  JSValue text = JS_ToString(ctx, value);
  if (JS_IsException(text) ||
      JS_DefinePropertyValueStr(ctx, marker, key, text, JS_PROP_C_W_E) < 0) {
    JS_FreeValue(ctx, marker);
    return JS_EXCEPTION;
  }
  return marker;
}

static jstring encode_result(JNIEnv *env, Sandbox *sandbox, JSValueConst result,
                             jintArray error_line) {
  JSContext *ctx = sandbox->ctx;
  JS_FreeValue(ctx, take_backtrace(ctx));
  JSValue replacer = JS_NewCFunction(ctx, json_replacer, "encodeResult", 2);
  JSValue json = JS_IsException(replacer) ? JS_EXCEPTION :
      JS_JSONStringify(ctx, result, replacer, JS_UNDEFINED);
  JS_FreeValue(ctx, replacer);
  jstring output = NULL;
  if (JS_IsException(json)) {
    report_script_error(env, sandbox, error_line);
  } else if (deadline_reached(sandbox)) {
    throw_argument(env, "JavaScript execution timed out");
  } else if (JS_IsUndefined(json)) {
    throw_argument(env, "Script returned no JSON value");
  } else {
    size_t length;
    const uint16_t *chars = JS_ToCStringLenUTF16(ctx, &length, json);
    if (chars == NULL) {
      report_script_error(env, sandbox, error_line);
    } else {
      if (length <= JSON_LIMIT_CHARS) {
        output = (*env)->NewString(env, chars, (jsize)length);
      } else {
        throw_argument(env, "JavaScript result exceeds the JSON output limit");
      }
      JS_FreeCStringUTF16(ctx, chars);
    }
  }
  JS_FreeValue(ctx, json);
  return output;
}

static jfloatArray copy_curve(JNIEnv *env, Sandbox *sandbox, JSValueConst result,
                               jintArray error_line) {
  JSContext *ctx = sandbox->ctx;
  int type = JS_GetTypedArrayType(result);
  if (type != JS_TYPED_ARRAY_FLOAT32 && type != JS_TYPED_ARRAY_FLOAT64) {
    throw_argument(env, "Curve must return a Float32Array or Float64Array");
    return NULL;
  }

  JS_FreeValue(ctx, take_backtrace(ctx));
  // This intrinsic getter gives the current length, including length-tracking
  // views on resized buffers. JS_GetTypedArrayBuffer checks for detached views.
  JSValue getter = JS_GetPropertyUint32(ctx, sandbox->bootstrap, 1);
  JSValue length_value = JS_Call(ctx, getter, result, 0, NULL);
  JS_FreeValue(ctx, getter);
  int64_t length;
  int converted = JS_IsException(length_value) ? -1 : JS_ToInt64(ctx, &length, length_value);
  JS_FreeValue(ctx, length_value);
  if (converted < 0) {
    report_script_error(env, sandbox, error_line);
    return NULL;
  }
  if (length < 0 || length > CURVE_LIMIT_BYTES / (int64_t)sizeof(jfloat)) {
    throw_argument(env, "Curve exceeds the binary output limit");
    return NULL;
  }

  size_t offset, element_size;
  JSValue buffer = JS_GetTypedArrayBuffer(ctx, result, &offset, NULL, &element_size);
  if (JS_IsException(buffer)) {
    report_script_error(env, sandbox, error_line);
    return NULL;
  }
  size_t size;
  const uint8_t *data = JS_GetArrayBuffer(ctx, &size, buffer);
  jsize count = (jsize)length;
  jfloatArray output = NULL;
  if (data == NULL && JS_HasException(ctx)) {
    report_script_error(env, sandbox, error_line);
  } else if (offset > size || (size_t)count > (size - offset) / element_size ||
             (count != 0 && data == NULL)) {
    throw_argument(env, "Invalid curve buffer view");
  } else {
    output = (*env)->NewFloatArray(env, count);
    if (output != NULL && count != 0) {
      const uint8_t *samples = data + offset;
      if (type == JS_TYPED_ARRAY_FLOAT32) {
        (*env)->SetFloatArrayRegion(env, output, 0, count, (const jfloat *)samples);
      } else {
        jfloat chunk[256];
        for (jsize start = 0; start < count; start += 256) {
          jsize length_left = count - start;
          jsize chunk_size = length_left < 256 ? length_left : 256;
          for (jsize i = 0; i < chunk_size; i++) {
            double sample;
            memcpy(&sample, samples + (size_t)(start + i) * sizeof(sample), sizeof(sample));
            chunk[i] = (jfloat)sample;
          }
          (*env)->SetFloatArrayRegion(env, output, start, chunk_size, chunk);
          if ((*env)->ExceptionCheck(env)) break;
        }
      }
    }
  }
  JS_FreeValue(ctx, buffer);
  return output;
}

JNIEXPORT jstring JNICALL Java_sgline_ai_QuickJs_nativeEval(
    JNIEnv *env, jobject self, jbyteArray source, jint timeout_ms, jintArray error_line) {
  (void)self;
  Sandbox sandbox = {0};
  JSValue result = evaluate(env, &sandbox, source, timeout_ms, error_line);
  jstring output = JS_IsException(result) ? NULL : encode_result(env, &sandbox, result, error_line);
  destroy_sandbox(&sandbox, result);
  return output;
}

JNIEXPORT jfloatArray JNICALL Java_sgline_ai_QuickJs_nativeCurve(
    JNIEnv *env, jobject self, jbyteArray source, jintArray error_line) {
  (void)self;
  Sandbox sandbox = {0};
  JSValue result = evaluate(env, &sandbox, source, CURVE_TIMEOUT_MS, error_line);
  jfloatArray output = JS_IsException(result) ? NULL : copy_curve(env, &sandbox, result, error_line);
  destroy_sandbox(&sandbox, result);
  return output;
}
