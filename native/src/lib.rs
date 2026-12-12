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
    let release = match &release {
        Value::Array(list) => list.iter().filter(|r| r["draft"] == false)
            .filter(|r| r["published_at"].is_string())
            .max_by_key(|r| r["published_at"].as_str())?,
        single => single,
    };
    let tag = release.get("tag_name")?.as_str()?;
    let abis: Vec<_> = device.split(',').collect();
    let mut files: Vec<_> = release.get("assets")?.as_array()?.iter().filter_map(|asset| {
        let name = asset.get("name")?.as_str()?;
        let id = asset.get("id")?.as_u64().filter(|n| *n > 0 && *n <= i64::MAX as u64)?;
        let size = asset.get("size")?.as_u64().filter(|n| (*n > 0 || asset["url"].is_string()) && *n <= i64::MAX as u64)?;
        Some((rank(name, &abis)?, name, id, size, asset.get("digest").and_then(Value::as_str)))
    }).collect();
    files.sort_unstable();
    let assets: Vec<_> = files.iter().map(|(_, name, id, size, digest)| {
        json!({"name":name, "id":id, "size":size, "digest":digest})
    }).collect();
    Some(json!({"tag":tag, "files":assets, "preview":release["prerelease"] == true,
                "notes": release["body"].as_str().unwrap_or("")} ).to_string())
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
        let names = ["a-universal.apk", "a-x86.apk", "a-arm64-v8a.apk", "a-debug.apk",
                     "a.apk.sha256", "a-armv7.apk"];
        let assets: Vec<_> = names.iter().enumerate().map(|(i, name)|
            json!({"name":name, "id":i+1, "size":1024})).collect();
        let input = json!({"tag_name":"v1", "assets":assets});
        let result = select(&input.to_string(), "arm64-v8a,armeabi-v7a").unwrap();
        let data: Value = serde_json::from_str(&result).unwrap();
        let ids: Vec<_> = data["files"].as_array().unwrap().iter().map(|f| f["id"].as_u64().unwrap()).collect();
        assert_eq!(ids, [3,6,1]);
    }
    #[test]
    fn latest_public_release_keeps_asset_metadata() {
        let input = json!([
            {"draft":true,"published_at":"2026-03-01","tag_name":"draft"},
            {"draft":false,"published_at":"2026-01-01","tag_name":"v1","assets":[]},
            {"draft":false,"published_at":"2026-02-01","tag_name":"v2","prerelease":true,
             "assets":[{"id":42,"name":"app.apk","size":55,"digest":"sha256:abc"},
                       {"name":"bad.apk","size":0}]}
        ]);
        let result = select(&input.to_string(), "x86").unwrap();
        let data: Value = serde_json::from_str(&result).unwrap();
        assert_eq!(data["tag"], "v2");
        assert_eq!(data["preview"], true);
        assert_eq!(data["files"].as_array().unwrap().len(), 1);
        assert_eq!(data["files"][0]["digest"], "sha256:abc");
        assert!(select("[]", "x86").is_none());
    }
    #[test]
    fn x86_is_not_x86_64() {
        assert_eq!(rank("app-x86_64.apk", &["x86"]), None);
        assert_eq!(rank("APP-X86.APK", &["x86"]), Some(0));
    }
    #[test]
    fn external_adapter_can_defer_size_to_http() {
        let input = json!({"tag_name":"v1","assets":[
            {"id":1, "name":"client.apk", "size":0, "url":"https://example.org/app.apk"},
            {"id":2, "name":"missing.apk", "size":0}
        ]});
        let output = select(&input.to_string(), "arm64-v8a").unwrap();
        let data: Value = serde_json::from_str(&output).unwrap();
        assert_eq!(data["files"].as_array().unwrap().len(), 1);
        assert_eq!(data["files"][0]["id"], 1);
    }
    #[test]
    fn malformed_data_is_not_an_empty_release() {
        assert!(select("{}", "arm64-v8a").is_none());
        assert!(select("not json", "arm64-v8a").is_none());
    }
}
