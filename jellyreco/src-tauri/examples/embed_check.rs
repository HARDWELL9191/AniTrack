//! Developer check: embeds texts with the app's AI engine and prints tokens + vectors as JSON,
//! so they can be compared with the reference Python pipeline.
//! cargo run --example embed_check -- <resources dir> <data dir> <texts.json>

use jellyreco_lib::ai::{tokenizer::WordPiece, Engine, Hardware, Paths, SEQ_LEN};

#[cfg(all(windows, target_arch = "x86_64"))]
mod diag {
    use std::ffi::c_void;
    #[repr(C)] struct Rec { code: u32, flags: u32, next: *mut Rec, addr: *mut c_void, n: u32, info: [usize; 15] }
    #[repr(C)] struct Ptrs { rec: *mut Rec, ctx: *mut c_void }
    extern "system" {
        fn AddVectoredExceptionHandler(first: u32, h: unsafe extern "system" fn(*mut Ptrs) -> i32) -> *mut c_void;
        fn GetModuleHandleExW(flags: u32, addr: *const c_void, out: *mut *mut c_void) -> i32;
        fn GetModuleFileNameW(m: *mut c_void, buf: *mut u16, n: u32) -> u32;
    }
    unsafe extern "system" fn handler(p: *mut Ptrs) -> i32 {
        let r = &*(*p).rec;
        if r.code == 0xC000001D || r.code == 0xC0000005 || r.code == 0xC0000096 {
            let mut m: *mut c_void = std::ptr::null_mut();
            let mut name = [0u16; 512];
            let mut module = String::from("?");
            if GetModuleHandleExW(0x4 | 0x2, r.addr, &mut m) != 0 {
                let n = GetModuleFileNameW(m, name.as_mut_ptr(), 512);
                module = String::from_utf16_lossy(&name[..n as usize]);
            }
            let bytes = std::slice::from_raw_parts(r.addr as *const u8, 16);
            let hex: Vec<String> = bytes.iter().map(|b| format!("{b:02x}")).collect();
            eprintln!("DIAG-CRASH code=0x{:08X} addr={:?} module={} offset=0x{:X} bytes={}", r.code, r.addr, module, r.addr as usize - m as usize, hex.join(" "));
        }
        0
    }
    pub fn install() {
        unsafe {
            AddVectoredExceptionHandler(1, handler);
            let c7 = core::arch::x86_64::__cpuid_count(7, 0);
            let c71 = core::arch::x86_64::__cpuid_count(7, 1);
            let xcr0: u64 = { let (lo, hi): (u32, u32); std::arch::asm!("xgetbv", in("ecx") 0, out("eax") lo, out("edx") hi); ((hi as u64) << 32) | lo as u64 };
            let b = |v: u32, i: u32| (v >> i) & 1;
            eprintln!("DIAG-CPU amx_tile={} amx_int8={} amx_bf16={} avx512_fp16={} avx512_vnni={} avx512_bf16={} avx_vnni={} xcr0=0x{:x} (tile state enabled={})",
                b(c7.edx, 24), b(c7.edx, 25), b(c7.edx, 22), b(c7.edx, 23), b(c7.ecx, 11), b(c71.eax, 5), b(c71.eax, 4), xcr0, (xcr0 >> 17) & 3 == 3);
        }
    }
}

fn main() {
    #[cfg(all(windows, target_arch = "x86_64"))]
    diag::install();
    let args: Vec<String> = std::env::args().collect();
    let (res, data, texts) = (&args[1], &args[2], &args[3]);
    let texts: Vec<String> = serde_json::from_str(&std::fs::read_to_string(texts).unwrap()).unwrap();
    let tok = WordPiece::from_vocab(&std::fs::read_to_string(format!("{res}/vocab.txt")).unwrap()).unwrap();
    let engine = Engine::new(Paths { resources: res.into(), data: data.into() });
    let items: Vec<(i64, String)> = texts.iter().enumerate().map(|(i, t)| (i as i64, t.clone())).collect();
    let vectors = engine.vectors(&items).expect("embedding failed");
    let mut out = serde_json::Map::new();
    for (i, t) in texts.iter().enumerate() {
        let ids: Vec<i64> = tok.encode(t, SEQ_LEN).input_ids.into_iter().take(40).collect();
        out.insert(i.to_string(), serde_json::json!({ "ids": ids, "full": vectors[&(i as i64)] }));
    }
    let status = engine.status();
    // What the AI hardware menu would offer here.
    let available = engine.available();
    // Switch hardware (Settings › AI hardware): the model restarts on the same ONNX Runtime (one per
    // process) and gives the same vector. The graphics card first, then the processor.
    let mut switched = Vec::new();
    for (n, hw) in [Hardware::Gpu, Hardware::Cpu].into_iter().enumerate() {
        engine.set_hardware(hw);
        let s = engine.start();
        let id = 1000 + n as i64;
        let v = engine.vectors(&[(id, texts[0].clone())]).expect("embedding after a hardware switch failed");
        switched.push(serde_json::json!({ "picked": format!("{hw:?}"), "backend": s.backend, "detail": s.detail, "vector": v[&id] }));
    }
    println!("{}", serde_json::json!({ "backend": status.backend, "detail": status.detail, "out": out,
        "available": { "npu": available.npu, "gpu": available.gpu, "error": available.error }, "switched": switched }));
    // Second call: everything comes from the saved vector file (no model run).
    let again = Engine::new(Paths { resources: res.into(), data: data.into() });
    let cached = again.cached(&(0..texts.len() as i64).collect::<Vec<_>>());
    eprintln!("cached after restart: {}", cached.len());
}
