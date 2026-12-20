//! 假手機：拿 Console QR 的配對 URI 連進中繼，送 hello 與 10 Hz 步態，數值跟著收到的 treadmill.state 走。
//! 手機 App 完成前用來做端對端測試與展示。
//!   cargo run --example fake_phone -- 'runsight://pair?relay=…&room=…&token=…'
//! 在本機連模擬器時，QR 內的 10.0.2.2 會自動換成 127.0.0.1。

use futures_util::{SinkExt, StreamExt};
use serde_json::{Value, json};
use std::time::{Duration, SystemTime, UNIX_EPOCH};
use tokio_tungstenite::{connect_async, tungstenite::Message};

fn now() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).unwrap().as_millis() as u64
}

fn param<'a>(uri: &'a str, key: &str) -> &'a str {
    let query = uri.split_once('?').expect("not a pair URI").1;
    query.split('&').find_map(|kv| kv.strip_prefix(key)?.strip_prefix('=')).unwrap_or_else(|| panic!("missing {key}"))
}

fn unescape(s: &str) -> String {
    let mut out = Vec::new();
    let b = s.as_bytes();
    let mut i = 0;
    while i < b.len() {
        if b[i] == b'%' && i + 2 < b.len() {
            out.push(u8::from_str_radix(&s[i + 1..i + 3], 16).unwrap());
            i += 3;
        } else {
            out.push(b[i]);
            i += 1;
        }
    }
    String::from_utf8(out).unwrap()
}

#[tokio::main]
async fn main() {
    let uri = std::env::args().nth(1).expect("usage: fake_phone '<pair uri>'");
    let relay = unescape(param(&uri, "relay")).replace("10.0.2.2", "127.0.0.1");
    let url = format!("{relay}/rooms/{}/phone", param(&uri, "room"));
    let (ws, _) = connect_async(&url).await.expect("connect relay");
    let (mut tx, mut rx) = ws.split();
    println!("connected {url}");

    let mut seq = 0u64;
    let mut envelope = |t: &str, p: Value| {
        seq += 1;
        Message::text(json!({"type": t, "seq": seq - 1, "ts": now(), "payload": p}).to_string())
    };
    tx.send(envelope("hello", json!({
        "token": param(&uri, "token"), "device_id": "fake-phone-0001", "platform": "android",
        "device_model": "Fake Phone", "app_version": "0.1.0", "camera_fps": 30, "mock": true
    }))).await.unwrap();

    let (mut speed, mut incline, mut steps, mut left) = (0.0f64, 0.0f64, 0u64, true);
    let mut tick = tokio::time::interval(Duration::from_millis(100));
    let mut next_step = now();
    loop {
        tokio::select! {
            msg = rx.next() => match msg {
                Some(Ok(Message::Text(t))) => {
                    let v: Value = serde_json::from_str(&t).unwrap_or_default();
                    match v["type"].as_str() {
                        Some("treadmill.state") => {
                            let p = &v["payload"];
                            speed = if p["status"] == "running" { p["speed_kmh"].as_f64().unwrap_or(0.0) } else { 0.0 };
                            incline = p["incline_pct"].as_f64().unwrap_or(0.0);
                        }
                        Some(t) => println!("<- {t}"),
                        None => {}
                    }
                }
                Some(Ok(Message::Close(f))) => { println!("closed {f:?}"); return; }
                None | Some(Err(_)) => { println!("disconnected"); return; }
                _ => {}
            },
            _ = tick.tick() => {
                if speed <= 0.0 { continue; }
                // 與 Console 的 MockGaitRepository 相同的簡化模型。
                let cadence = 140.0 + speed * 4.0;
                let step_ms = 60_000.0 / cadence;
                if now() >= next_step {
                    steps += 1;
                    left = !left;
                    next_step += step_ms as u64;
                    let m = envelope("gait.step", json!({"foot": if left {"left"} else {"right"}, "strike_ts": now(), "lateral_offset_cm": 4.0, "strike_pattern": null}));
                    tx.send(m).await.unwrap();
                }
                let tilt = ((now() as f64) / (step_ms * 2.0) * std::f64::consts::TAU).sin() * 3.2;
                let m = envelope("gait.metrics", json!({
                    "window_ms": 4000, "step_count": steps, "cadence_spm": cadence,
                    "vertical_oscillation_cm": 5.5 + speed * 0.4 - incline * 0.3,
                    "pelvic_tilt_deg": tilt, "pelvic_drop_max_deg": {"left": 4.0, "right": 4.3},
                    "ground_contact_ms": null, "step_time_ms": {"left": step_ms, "right": step_ms},
                    "trunk_lean_deg": 5.0, "belt_position_cm": 40.0, "confidence": 0.92
                }));
                tx.send(m).await.unwrap();
            }
        }
    }
}
