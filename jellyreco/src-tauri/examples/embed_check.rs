//! Developer check: embeds texts with the app's AI engine and prints tokens + vectors as JSON,
//! so they can be compared with the reference Python pipeline.
//! cargo run --example embed_check -- <resources dir> <data dir> <texts.json>

use jellyreco_lib::ai::{tokenizer::WordPiece, Engine, Hardware, Paths, SEQ_LEN};

fn main() {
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
    // Idle: the model leaves the memory, and the next use starts it again with the same vector.
    engine.set_idle(std::time::Duration::from_secs(2));
    engine.set_hardware(Hardware::Auto);
    let before = memory_mb();
    engine.vectors(&[(2000, texts[0].clone())]).expect("embedding");
    let running = memory_mb();
    std::thread::sleep(std::time::Duration::from_secs(5));
    let (let_go, idle) = (!engine.running(), memory_mb());
    let again = engine.vectors(&[(2001, texts[0].clone())]).expect("embedding after the model was let go");
    let idle_check = serde_json::json!({ "before": before, "running": running, "idle": idle, "let_go": let_go,
        "back": engine.running(), "vector": again[&2001] });
    println!("{}", serde_json::json!({ "backend": status.backend, "detail": status.detail, "out": out,
        "available": { "npu": available.npu, "gpu": available.gpu, "error": available.error }, "switched": switched, "idle": idle_check }));
    // Second call: everything comes from the saved vector file (no model run).
    let again = Engine::new(Paths { resources: res.into(), data: data.into() });
    let cached = again.cached(&(0..texts.len() as i64).collect::<Vec<_>>());
    eprintln!("cached after restart: {}", cached.len());
}

/// This process's memory in MB (what the system counts as its own).
fn memory_mb() -> f64 {
    #[cfg(windows)]
    unsafe {
        use windows_sys::Win32::System::{ProcessStatus::*, Threading::GetCurrentProcess};
        let mut c: PROCESS_MEMORY_COUNTERS_EX = std::mem::zeroed();
        let size = std::mem::size_of_val(&c) as u32;
        K32GetProcessMemoryInfo(GetCurrentProcess(), &mut c as *mut _ as *mut PROCESS_MEMORY_COUNTERS, size);
        c.PrivateUsage as f64 / 1e6
    }
    #[cfg(not(windows))]
    {
        let s = std::fs::read_to_string("/proc/self/status").unwrap_or_default();
        s.lines().find_map(|l| l.strip_prefix("VmRSS:")).and_then(|v| v.trim().trim_end_matches(" kB").parse::<f64>().ok()).unwrap_or(0.0) / 1000.0
    }
}
