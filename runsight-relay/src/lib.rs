//! RunSight 雲端中繼：Console 與手機各自連進同一個房間，text frame 原封不動互轉。
//! 規則見 docs/websocket_protocol_v1.md §2.3。中繼不懂業務訊息，只處理 `relay.*`。

use axum::{
    Router,
    extract::{
        Path, State,
        ws::{CloseFrame, Message, Utf8Bytes, WebSocket, WebSocketUpgrade},
    },
    http::StatusCode,
    response::{IntoResponse, Response},
    routing::get,
};
use futures_util::{SinkExt, StreamExt};
use std::{
    collections::HashMap,
    sync::{
        Arc, Mutex,
        atomic::{AtomicU64, Ordering},
    },
    time::{Duration, SystemTime, UNIX_EPOCH},
};
use tokio::sync::mpsc;

pub const MAX_MESSAGE: usize = 16 * 1024;
/// 每條連線的待送佇列；滿了就丟（gait.metrics 是最新值覆蓋，丟舊的無妨）。
const QUEUE: usize = 256;
const PING_EVERY: Duration = Duration::from_secs(15);

const ROOM_NOT_OPEN: u16 = 4004;
const SUPERSEDED: u16 = 4008;
const AUTH_FAILED: u16 = 4001;

#[derive(Clone, Copy, PartialEq, Eq)]
enum Role {
    Console,
    Phone,
}

struct Peer {
    id: u64,
    tx: mpsc::Sender<Message>,
}

#[derive(Default)]
struct Room {
    console: Option<Peer>,
    phone: Option<Peer>,
}

impl Room {
    fn slot(&mut self, role: Role) -> &mut Option<Peer> {
        match role {
            Role::Console => &mut self.console,
            Role::Phone => &mut self.phone,
        }
    }
}

// ponytail: 單一行程、記憶體內房間表、全域鎖；同時上千台跑步機以前都夠用，再多就依房間分片或換 Redis。
#[derive(Default)]
struct Relay {
    rooms: Mutex<HashMap<String, Room>>,
    next_id: AtomicU64,
}

pub fn app() -> Router {
    Router::new()
        .route("/runsight/health", get(|| async { "ok" }))
        .route("/runsight/v1/rooms/{room}/{role}", get(upgrade))
        .with_state(Arc::new(Relay::default()))
}

async fn upgrade(
    ws: WebSocketUpgrade,
    Path((room, role)): Path<(String, String)>,
    State(relay): State<Arc<Relay>>,
) -> Response {
    let role = match role.as_str() {
        "console" => Role::Console,
        "phone" => Role::Phone,
        _ => return StatusCode::NOT_FOUND.into_response(),
    };
    if !valid_room(&room) {
        return StatusCode::NOT_FOUND.into_response();
    }
    ws.max_message_size(MAX_MESSAGE)
        .max_frame_size(MAX_MESSAGE)
        .on_upgrade(move |socket| serve(relay, room, role, socket))
}

/// 128-bit base64url 無 padding = 22 字元。
fn valid_room(r: &str) -> bool {
    r.len() == 22 && r.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_')
}

async fn serve(relay: Arc<Relay>, room: String, role: Role, socket: WebSocket) {
    let (mut sink, mut stream) = socket.split();
    let (tx, mut rx) = mpsc::channel::<Message>(QUEUE);
    let id = relay.next_id.fetch_add(1, Ordering::Relaxed);

    if !join(&relay, &room, role, id, &tx) {
        let _ = sink.send(close(ROOM_NOT_OPEN, "room not open")).await;
        return;
    }

    // 寫出端：轉送佇列 + 定時 Ping。送出 Close 後結束。
    let writer = tokio::spawn(async move {
        let mut ping = tokio::time::interval(PING_EVERY);
        ping.tick().await;
        loop {
            tokio::select! {
                m = rx.recv() => {
                    let Some(m) = m else { break };
                    let closing = matches!(m, Message::Close(_));
                    if sink.send(m).await.is_err() || closing { break; }
                }
                _ = ping.tick() => {
                    if sink.send(Message::Ping(Default::default())).await.is_err() { break; }
                }
            }
        }
    });

    while let Some(Ok(msg)) = stream.next().await {
        match msg {
            Message::Text(text) => {
                if role == Role::Console && is_kick(&text) {
                    kick_phone(&relay, &room);
                } else {
                    forward(&relay, &room, role, text);
                }
            }
            Message::Close(_) => break,
            _ => {}
        }
    }

    // 寫出端可能還在送 Close（被搶占時），等它送完再收尾。
    let _ = tokio::time::timeout(Duration::from_secs(2), writer).await;
    leave(&relay, &room, role, id);
}

/// 登記到房間。手機連到沒有 Console 的房間 → false。
fn join(relay: &Relay, room: &str, role: Role, id: u64, tx: &mpsc::Sender<Message>) -> bool {
    let mut rooms = relay.rooms.lock().unwrap();
    if role == Role::Phone && !rooms.get(room).is_some_and(|r| r.console.is_some()) {
        return false;
    }
    let r = rooms.entry(room.to_string()).or_default();
    if let Some(old) = r.slot(role).replace(Peer { id, tx: tx.clone() }) {
        let _ = old.tx.try_send(close(SUPERSEDED, "superseded"));
    }
    match role {
        Role::Phone => {
            if let Some(c) = &r.console {
                let _ = c.tx.try_send(peer_msg(true));
            }
        }
        // Console（重新）連上：手機必須重新 hello，才會被新的 Console 驗證。
        Role::Console => {
            if let Some(p) = r.phone.take() {
                let _ = p.tx.try_send(close(ROOM_NOT_OPEN, "console reconnected"));
            }
        }
    }
    true
}

fn leave(relay: &Relay, room: &str, role: Role, id: u64) {
    let mut rooms = relay.rooms.lock().unwrap();
    let Some(r) = rooms.get_mut(room) else { return };
    if !r.slot(role).as_ref().is_some_and(|p| p.id == id) {
        return; // 已被搶占，房間現在屬於新連線
    }
    *r.slot(role) = None;
    match role {
        Role::Phone => {
            if let Some(c) = &r.console {
                let _ = c.tx.try_send(peer_msg(false));
            }
        }
        Role::Console => {
            if let Some(p) = r.phone.take() {
                let _ = p.tx.try_send(close(ROOM_NOT_OPEN, "console left"));
            }
        }
    }
    if r.console.is_none() && r.phone.is_none() {
        rooms.remove(room);
    }
}

fn forward(relay: &Relay, room: &str, from: Role, text: Utf8Bytes) {
    let to = {
        let mut rooms = relay.rooms.lock().unwrap();
        let Some(r) = rooms.get_mut(room) else { return };
        let other = if from == Role::Console { Role::Phone } else { Role::Console };
        r.slot(other).as_ref().map(|p| p.tx.clone())
    };
    if let Some(tx) = to {
        let _ = tx.try_send(Message::Text(text));
    }
}

fn is_kick(text: &str) -> bool {
    text.contains("relay.kick")
        && serde_json::from_str::<serde_json::Value>(text).is_ok_and(|v| {
            v["type"] == "relay.kick" && v["payload"]["code"].as_u64() == Some(AUTH_FAILED as u64)
        })
}

fn kick_phone(relay: &Relay, room: &str) {
    let mut rooms = relay.rooms.lock().unwrap();
    if let Some(p) = rooms.get_mut(room).and_then(|r| r.phone.take()) {
        let _ = p.tx.try_send(close(AUTH_FAILED, "auth failed"));
    }
}

fn close(code: u16, reason: &'static str) -> Message {
    Message::Close(Some(CloseFrame { code, reason: Utf8Bytes::from_static(reason) }))
}

fn peer_msg(connected: bool) -> Message {
    let ts = SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_millis()).unwrap_or(0);
    Message::Text(
        format!(r#"{{"type":"relay.peer","seq":0,"ts":{ts},"payload":{{"connected":{connected}}}}}"#).into(),
    )
}
