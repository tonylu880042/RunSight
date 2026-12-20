use futures_util::{SinkExt, StreamExt};
use std::time::Duration;
use tokio::net::TcpStream;
use tokio_tungstenite::{MaybeTlsStream, WebSocketStream, connect_async, tungstenite::Message};

type Ws = WebSocketStream<MaybeTlsStream<TcpStream>>;
const ROOM: &str = "Zp4mQ0x7Ns2Kd9LwYt3BvA";

async fn start() -> String {
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();
    tokio::spawn(async move { axum::serve(listener, runsight_relay::app()).await.unwrap() });
    format!("ws://{addr}/runsight/v1/rooms")
}

async fn connect(base: &str, role: &str) -> Ws {
    connect_async(format!("{base}/{ROOM}/{role}")).await.unwrap().0
}

/// 下一個非控制幀：文字內容，或 close code。
async fn next(ws: &mut Ws) -> Result<String, u16> {
    loop {
        let msg = tokio::time::timeout(Duration::from_secs(3), ws.next()).await.expect("timeout");
        match msg {
            Some(Ok(Message::Text(t))) => return Ok(t.to_string()),
            Some(Ok(Message::Close(f))) => return Err(f.map(|f| u16::from(f.code)).unwrap_or(0)),
            Some(Ok(_)) => continue,
            _ => return Err(0),
        }
    }
}

#[tokio::test]
async fn phone_without_console_is_refused() {
    let base = start().await;
    let mut phone = connect(&base, "phone").await;
    assert_eq!(next(&mut phone).await, Err(4004));
}

#[tokio::test]
async fn relays_both_ways_and_reports_peer() {
    let base = start().await;
    let mut console = connect(&base, "console").await;
    let mut phone = connect(&base, "phone").await;
    assert!(next(&mut console).await.unwrap().contains(r#""connected":true"#));

    let hello = r#"{"type":"hello","seq":0,"ts":1,"payload":{"token":"x"}}"#;
    phone.send(Message::text(hello)).await.unwrap();
    assert_eq!(next(&mut console).await.unwrap(), hello); // 原封不動

    let state = r#"{"type":"treadmill.state","seq":3,"ts":2,"payload":{}}"#;
    console.send(Message::text(state)).await.unwrap();
    assert_eq!(next(&mut phone).await.unwrap(), state);

    phone.close(None).await.unwrap();
    assert!(next(&mut console).await.unwrap().contains(r#""connected":false"#));
}

#[tokio::test]
async fn newer_phone_supersedes_older() {
    let base = start().await;
    let mut console = connect(&base, "console").await;
    let mut first = connect(&base, "phone").await;
    next(&mut console).await.unwrap();
    let mut second = connect(&base, "phone").await;
    assert_eq!(next(&mut first).await, Err(4008));
    assert!(next(&mut console).await.unwrap().contains(r#""connected":true"#));

    second.send(Message::text(r#"{"type":"hello"}"#)).await.unwrap();
    assert_eq!(next(&mut console).await.unwrap(), r#"{"type":"hello"}"#);
}

#[tokio::test]
async fn console_kick_closes_phone_with_4001() {
    let base = start().await;
    let mut console = connect(&base, "console").await;
    let mut phone = connect(&base, "phone").await;
    next(&mut console).await.unwrap();
    console
        .send(Message::text(r#"{"type":"relay.kick","seq":1,"ts":1,"payload":{"code":4001,"reason":"token"}}"#))
        .await
        .unwrap();
    assert_eq!(next(&mut phone).await, Err(4001));
}

#[tokio::test]
async fn console_leaving_closes_phone_with_4004() {
    let base = start().await;
    let mut console = connect(&base, "console").await;
    let mut phone = connect(&base, "phone").await;
    next(&mut console).await.unwrap();
    console.close(None).await.unwrap();
    assert_eq!(next(&mut phone).await, Err(4004));
}

#[tokio::test]
async fn malformed_room_is_404() {
    let base = start().await;
    assert!(connect_async(format!("{base}/short/phone")).await.is_err());
    assert!(connect_async(format!("{base}/{ROOM}/admin")).await.is_err());
}
