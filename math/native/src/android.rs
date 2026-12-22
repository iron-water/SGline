use std::panic::{catch_unwind, AssertUnwindSafe};
use std::ptr;

use jni::errors::Result as JniResult;
use jni::objects::{JByteBuffer, JFloatArray, JObject, JString, JValue};
use jni::sys::jobject;
use jni::JNIEnv;
use ratex_layout::FallbackGlyphMetrics;

use crate::encode_formula;

#[no_mangle]
pub extern "system" fn Java_sgline_math_FormulaEngine_layoutNative<'local>(
    mut env: JNIEnv<'local>,
    engine: JObject<'local>,
    latex: JString<'local>,
) -> jobject {
    let result = catch_unwind(AssertUnwindSafe(|| -> Result<jobject, String> {
        let input: String = env
            .get_string(&latex)
            .map_err(|error| error.to_string())?
            .into();
        let mut callback_error = None;
        let encoded = encode_formula(&input, |ch| {
            if callback_error.is_some() {
                return None;
            }
            match fallback_metrics(&mut env, &engine, ch) {
                Ok(metrics) => Some(metrics),
                Err(error) => {
                    callback_error = Some(error);
                    None
                }
            }
        });
        if let Some(error) = callback_error {
            return Err(error.to_string());
        }
        let mut bytes = encoded?.into_boxed_slice();
        // SAFETY: The Kotlin caller releases the original buffer exactly once,
        // after consuming it synchronously. No Java heap references are retained.
        let buffer = unsafe { env.new_direct_byte_buffer(bytes.as_mut_ptr(), bytes.len()) }
            .map_err(|error| error.to_string())?;
        let _ = Box::into_raw(bytes);
        Ok(buffer.into_raw())
    }));

    let message = match result {
        Ok(Ok(buffer)) => return buffer,
        Ok(Err(message)) => message,
        Err(_) => "Formula layout failed".into(),
    };
    if matches!(env.exception_check(), Ok(false)) {
        let _ = env.throw_new("java/lang/IllegalArgumentException", message);
    }
    ptr::null_mut()
}

fn fallback_metrics(
    env: &mut JNIEnv<'_>,
    engine: &JObject<'_>,
    ch: char,
) -> JniResult<FallbackGlyphMetrics> {
    env.with_local_frame(4, |frame| {
        let array = frame
            .call_method(
                engine,
                "fallbackMetrics",
                "(I)[F",
                &[JValue::Int(ch as i32)],
            )?
            .l()?;
        let array = JFloatArray::from(array);
        let mut values = [0.0; 3];
        frame.get_float_array_region(&array, 0, &mut values)?;
        let [width, height, depth] = values.map(f64::from);
        Ok(FallbackGlyphMetrics {
            width,
            height,
            depth,
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_sgline_math_FormulaEngine_releaseNative(
    env: JNIEnv<'_>,
    _engine: JObject<'_>,
    buffer: JByteBuffer<'_>,
) {
    if let (Ok(address), Ok(len)) = (
        env.get_direct_buffer_address(&buffer),
        env.get_direct_buffer_capacity(&buffer),
    ) {
        // SAFETY: This pointer and capacity come from the original Box<[u8]>
        // exported by layoutNative. The caller never passes a slice or duplicate.
        unsafe { drop(Box::from_raw(ptr::slice_from_raw_parts_mut(address, len))) };
    }
}
