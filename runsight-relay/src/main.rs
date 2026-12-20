/// Cloud Run 以 PORT 指定埠號（預設 8080）；本機開發預設 8787。
#[tokio::main]
async fn main() {
    let port: u16 = std::env::var("PORT").ok().and_then(|p| p.parse().ok()).unwrap_or(8787);
    let listener = tokio::net::TcpListener::bind(("0.0.0.0", port)).await.expect("bind relay port");
    println!("runsight-relay listening on {}", listener.local_addr().unwrap());
    axum::serve(listener, runsight_relay::app()).await.expect("relay server");
}
