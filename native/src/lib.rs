//! Rank file names only. APK manifest and signer checks must happen before installation.
use serde_json::{json, Value};

fn rank(name: &str, abis: &[&str]) -> Option<usize> {
    let lower = name.to_ascii_lowercase();
    let stem = lower.strip_suffix(".apk")?.replace('-', "_");
    let padded = format!("_{stem}_");
    if ["_debug_", "_unsigned_", "_test_"].iter().any(|s| padded.contains(*s)) {
        return None;
    }
    // Check x86_64 before x86, and never offer a known incompatible split.
    for (marker, abi) in [
        ("arm64_v8a", "arm64-v8a"), ("arm64", "arm64-v8a"), ("aarch64", "arm64-v8a"),
        ("armeabi_v7a", "armeabi-v7a"), ("armv7", "armeabi-v7a"),
        ("x86_64", "x86_64"), ("x64", "x86_64"), ("x86", "x86"), ("riscv64", "riscv64"),
    ] {
        if padded.contains(&format!("_{marker}_")) {
            return abis.iter().position(|a| *a == abi);
        }
    }
    Some(abis.len() + if padded.contains("_universal_") { 0 } else { 1 })
}

fn select(input: &str, device: &str) -> Option<String> {
    let release: Value = serde_json::from_str(input).ok()?;
    let tag = release.get("tag_name")?.as_str()?;
    let abis: Vec<_> = device.split(',').collect();
    let mut files: Vec<_> = release.get("assets")?.as_array()?.iter().filter_map(|asset| {
        let name = asset.get("name")?.as_str()?;
        Some((rank(name, &abis)?, name))
    }).collect();
    files.sort_unstable();
    let names: Vec<_> = files.iter().map(|(_, name)| name).collect();
    Some(json!({"tag":tag, "files":names}).to_string())
}

#[cfg(target_os = "android")]
mod android {
    use jni::{objects::{JObject, JString}, sys::jstring, JNIEnv};

    #[no_mangle]
    pub extern "system" fn Java_com_c2cwl_mycstore_Catalog_selectApks(
        mut env: JNIEnv, _: JObject, raw: JString, device: JString,
    ) -> jstring {
        let result = (|| {
            let input: String = env.get_string(&raw).ok()?.into();
            let abis: String = env.get_string(&device).ok()?.into();
            let value = super::select(&input, &abis)?;
            Some(env.new_string(value).ok()?.into_raw())
        })();
        result.unwrap_or(std::ptr::null_mut())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn respects_device_order_and_excludes_debug() {
        let output = select(r#"{"tag_name":"v1","assets":[{"name":"a-universal.apk"},{"name":"a-x86.apk"},{"name":"a-arm64-v8a.apk"},{"name":"a-debug.apk"},{"name":"a.apk.sha256"},{"name":"a-armv7.apk"}]}"#, "arm64-v8a,armeabi-v7a").unwrap();
        assert_eq!(serde_json::from_str::<Value>(&output).unwrap()["files"], json!(["a-arm64-v8a.apk","a-armv7.apk","a-universal.apk"]));
    }
    #[test]
    fn x86_is_not_x86_64() {
        assert_eq!(rank("app-x86_64.apk", &["x86"]), None);
        assert_eq!(rank("APP-X86.APK", &["x86"]), Some(0));
    }
    #[test]
    fn malformed_data_is_not_an_empty_release() {
        assert!(select("{}", "arm64-v8a").is_none());
        assert!(select("not json", "arm64-v8a").is_none());
    }
}
