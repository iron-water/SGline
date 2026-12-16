// SGline calculation sandbox: one fresh QuickJS runtime per call.
//
// The engine is QuickJS-ng core only. quickjs-libc (std/os modules, files,
// timers, workers) is not compiled in, so a script can reach nothing but the
// language itself and the JSON it is given. Every call gets its own runtime
// with a memory cap, a stack cap and a wall-clock deadline, and returns one
// UTF-8 JSON envelope:
//   {"ok":true,"value":<json>}
//   {"ok":false,"kind":"timeout|memory|stack|output|error","message":"..."}
// The caller frees the returned string with sg_js_free.

#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#ifdef _WIN32
#include <windows.h>
#define SG_EXPORT __declspec(dllexport)
#else
#include <time.h>
#define SG_EXPORT __attribute__((visibility("default")))
#endif

#include "quickjs/quickjs.h"

typedef struct {
  int64_t deadline_ns;
  int timed_out;
} Budget;

static int64_t now_ns(void) {
#ifdef _WIN32
  static LARGE_INTEGER freq;
  LARGE_INTEGER t;
  if (freq.QuadPart == 0) QueryPerformanceFrequency(&freq);
  QueryPerformanceCounter(&t);
  return (int64_t)((double)t.QuadPart * 1e9 / (double)freq.QuadPart);
#else
  struct timespec ts;
  clock_gettime(CLOCK_MONOTONIC, &ts);
  return (int64_t)ts.tv_sec * 1000000000 + ts.tv_nsec;
#endif
}

// Called by the interpreter loop and by regex backtracking.
static int on_interrupt(JSContext *ctx, void *opaque) {
  (void)ctx;
  Budget *budget = (Budget *)opaque;
  if (now_ns() >= budget->deadline_ns) budget->timed_out = 1;
  return budget->timed_out;
}

// Builds the error envelope; the message is JSON-escaped and truncated.
static char *error_json(const char *kind, const char *message) {
  if (message == NULL) message = "";
  size_t n = strlen(message);
  if (n > 400) {
    n = 400;
    // Back off from UTF-8 continuation bytes (10xxxxxx) so truncation never
    // splits a multi-byte character.
    while (n > 0 && ((unsigned char)message[n] & 0xC0) == 0x80) {
      n--;
    }
  }
  char *out = (char *)malloc(64 + strlen(kind) + n * 6);
  if (out == NULL) return NULL;
  char *p = out;
  p += sprintf(p, "{\"ok\":false,\"kind\":\"%s\",\"message\":\"", kind);
  for (size_t i = 0; i < n; i++) {
    unsigned char c = (unsigned char)message[i];
    if (c == '"' || c == '\\') {
      *p++ = '\\';
      *p++ = (char)c;
    } else if (c < 0x20) {
      p += sprintf(p, "\\u%04x", c);
    } else {
      *p++ = (char)c;
    }
  }
  strcpy(p, "\"}");
  return out;
}

static char *exception_json(JSContext *ctx, const Budget *budget) {
  JSValue exception = JS_GetException(ctx);
  const char *text = JS_ToCString(ctx, exception);
  const char *kind = "error";
  if (budget->timed_out) {
    kind = "timeout";
  } else if (text != NULL && strstr(text, "out of memory") != NULL) {
    kind = "memory";
  } else if (text != NULL &&
             strstr(text, "Maximum call stack size exceeded") != NULL) {
    kind = "stack";
  } else if (text == NULL) {
    // Converting the exception itself failed: the heap is exhausted.
    kind = "memory";
  }
  char *out = error_json(kind, text != NULL ? text : "script failed");
  if (text != NULL) JS_FreeCString(ctx, text);
  JS_FreeValue(ctx, exception);
  return out;
}

// Drops the shared-memory globals the typed-array intrinsic adds, then
// compiles the body with the Function constructor so a body can never close
// the wrapper early; inputs arrive as named, strict-mode parameters.
static const char kBootstrap[] =
    "delete globalThis.Atomics;\n"
    "delete globalThis.SharedArrayBuffer;\n"
    "(function (names, body, args) {\n"
    "  var f = Function.apply(null, names.concat(['\"use strict\";\\n' + body]));\n"
    "  return f.apply(undefined, args);\n"
    "})";

SG_EXPORT void *sg_js_alloc(size_t size) { return malloc(size); }

SG_EXPORT void sg_js_free(void *pointer) { free(pointer); }

SG_EXPORT const char *sg_js_version(void) { return JS_GetVersion(); }

SG_EXPORT char *sg_js_run(const char *names_json, const char *body,
                          const char *args_json, size_t memory_limit,
                          int64_t timeout_ms, size_t stack_limit,
                          size_t max_output) {
  Budget budget = {INT64_MAX, 0};
  JSRuntime *rt = JS_NewRuntime();
  if (rt == NULL) return error_json("memory", "cannot create runtime");
  JS_SetMemoryLimit(rt, memory_limit);
  JS_SetMaxStackSize(rt, stack_limit);
  JS_SetInterruptHandler(rt, on_interrupt, &budget);

  // Only the pure language: no Date (non-deterministic), Promise (no job
  // loop), Proxy, WeakRef or atomics. Eval is required for the Function
  // constructor and only ever reaches this context.
  JSContext *ctx = JS_NewContextRaw(rt);
  if (ctx == NULL || JS_AddIntrinsicBaseObjects(ctx) < 0 ||
      JS_AddIntrinsicEval(ctx) < 0 || JS_AddIntrinsicJSON(ctx) < 0 ||
      JS_AddIntrinsicRegExp(ctx) < 0 || JS_AddIntrinsicMapSet(ctx) < 0 ||
      JS_AddIntrinsicTypedArrays(ctx) < 0 || JS_AddIntrinsicBigInt(ctx) < 0) {
    if (ctx != NULL) JS_FreeContext(ctx);
    JS_FreeRuntime(rt);
    return error_json("memory", "cannot create context");
  }
  JS_AddIntrinsicRegExpCompiler(ctx);

  char *out = NULL;
  JSValue names = JS_UNDEFINED, source = JS_UNDEFINED, args = JS_UNDEFINED;
  JSValue boot = JS_UNDEFINED, result = JS_UNDEFINED, json = JS_UNDEFINED;

  names = JS_ParseJSON(ctx, names_json, strlen(names_json), "<names>");
  args = JS_ParseJSON(ctx, args_json, strlen(args_json), "<inputs>");
  source = JS_NewString(ctx, body);
  if (JS_IsException(names) || JS_IsException(args) ||
      JS_IsException(source)) {
    out = exception_json(ctx, &budget);
    goto done;
  }
  boot = JS_Eval(ctx, kBootstrap, sizeof(kBootstrap) - 1, "<sgline>",
                 JS_EVAL_TYPE_GLOBAL | JS_EVAL_FLAG_STRICT);
  if (JS_IsException(boot)) {
    out = exception_json(ctx, &budget);
    goto done;
  }
  // Start the script execution budget after runtime/bootstrap initialization
  // so cold startup or scheduler jitter does not steal user script time.
  budget.deadline_ns = now_ns() + timeout_ms * 1000000;
  JSValueConst argv[3] = {names, source, args};
  result = JS_Call(ctx, boot, JS_UNDEFINED, 3, argv);
  if (JS_IsException(result)) {
    out = exception_json(ctx, &budget);
    goto done;
  }
  json = JS_JSONStringify(ctx, result, JS_UNDEFINED, JS_UNDEFINED);
  if (JS_IsException(json)) {
    out = exception_json(ctx, &budget);
    goto done;
  }
  if (JS_IsUndefined(json)) {
    out = error_json("error", "script returned no JSON value");
    goto done;
  }
  size_t length = 0;
  const char *text = JS_ToCStringLen(ctx, &length, json);
  if (text == NULL) {
    out = exception_json(ctx, &budget);
    goto done;
  }
  if (length > max_output) {
    out = error_json("output", "result is larger than the output limit");
  } else {
    out = (char *)malloc(length + 24);
    if (out != NULL) {
      memcpy(out, "{\"ok\":true,\"value\":", 19);
      memcpy(out + 19, text, length);
      memcpy(out + 19 + length, "}", 2);
    }
  }
  JS_FreeCString(ctx, text);

done:
  JS_FreeValue(ctx, json);
  JS_FreeValue(ctx, result);
  JS_FreeValue(ctx, boot);
  JS_FreeValue(ctx, source);
  JS_FreeValue(ctx, args);
  JS_FreeValue(ctx, names);
  JS_FreeContext(ctx);
  JS_FreeRuntime(rt);
  return out;
}
