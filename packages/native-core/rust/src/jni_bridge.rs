//! JNI entry points for `me.rxresu.core.nativecore.NativeCore` (Kotlin signatures in the package README). As thin
//! as the C ABI: a handle, a method, JSON bytes and blobs in; JSON bytes, blobs or an error out.

use crate::Core;
use jni::{
    errors::ThrowRuntimeExAndDefault,
    objects::{JByteArray, JClass, JObject, JObjectArray, JString},
    sys::jlong,
    EnvUnowned,
};

/// `external fun nativeNew(): Long`: 0 when the engine fails to start.
#[no_mangle]
pub extern "system" fn Java_me_rxresu_core_nativecore_NativeCore_nativeNew<'caller>(
    mut env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
) -> jlong {
    env.with_env(|_| -> jni::errors::Result<jlong> {
        Ok(Core::new().map(|core| Box::into_raw(Box::new(core)) as jlong).unwrap_or(0))
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

/// `external fun nativeCall(handle: Long, method: String, json: ByteArray, blobNames: Array<String>,
/// blobData: Array<ByteArray>): Array<Any?>`, returning `[json: ByteArray?, error: String?, name0, data0, …]`.
#[no_mangle]
pub extern "system" fn Java_me_rxresu_core_nativecore_NativeCore_nativeCall<'caller>(
    mut env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    handle: jlong,
    method: JString<'caller>,
    json: JByteArray<'caller>,
    names: JObjectArray<'caller, JString<'caller>>,
    data: JObjectArray<'caller, JByteArray<'caller>>,
) -> JObjectArray<'caller> {
    env.with_env(|env| -> jni::errors::Result<JObjectArray<'caller>> {
        let method = method.try_to_string(env)?;
        let json = env.convert_byte_array(&json)?;
        let count = names.len(env)?;
        let mut blobs = Vec::with_capacity(count);
        for index in 0..count {
            let name = names.get_element(env, index)?.try_to_string(env)?;
            let array = data.get_element(env, index)?;
            let bytes = env.convert_byte_array(array)?;
            blobs.push((name, bytes));
        }
        let borrowed: Vec<(&str, &[u8])> = blobs.iter().map(|(name, bytes)| (name.as_str(), bytes.as_slice())).collect();
        // SAFETY: the handle comes from nativeNew, is not freed, and the Kotlin class serializes calls.
        let outcome = match unsafe { (handle as *mut Core).as_mut() } {
            Some(core) => std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| core.call(&method, &json, &borrowed)))
                .unwrap_or_else(|_| Err("Native core panicked".into())),
            None => Err("Null core".into()),
        };
        let (json, out, error) = match outcome {
            Ok((json, out)) => (Some(json), out, None),
            Err(error) => (None, Vec::new(), Some(error)),
        };
        let result = JObjectArray::<JObject>::new(env, 2 + out.len() * 2, JObject::null())?;
        if let Some(json) = json {
            let value = JObject::from(env.byte_array_from_slice(&json)?);
            result.set_element(env, 0, value)?;
        }
        if let Some(error) = error {
            let value = JObject::from(env.new_string(error)?);
            result.set_element(env, 1, value)?;
        }
        for (index, (name, bytes)) in out.into_iter().enumerate() {
            let name = JObject::from(env.new_string(name)?);
            result.set_element(env, 2 + index * 2, name)?;
            let bytes = JObject::from(env.byte_array_from_slice(&bytes)?);
            result.set_element(env, 3 + index * 2, bytes)?;
        }
        Ok(result)
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

/// `external fun nativeFree(handle: Long)`.
#[no_mangle]
pub extern "system" fn Java_me_rxresu_core_nativecore_NativeCore_nativeFree<'caller>(
    mut env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    handle: jlong,
) {
    env.with_env(|_| -> jni::errors::Result<()> {
        if handle != 0 {
            // SAFETY: the handle comes from nativeNew and is freed once, after its last call.
            drop(unsafe { Box::from_raw(handle as *mut Core) });
        }
        Ok(())
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}
