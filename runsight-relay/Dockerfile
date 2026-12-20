FROM rust:1-bookworm AS build
WORKDIR /src
COPY Cargo.toml Cargo.lock ./
COPY src src
RUN cargo build --release --bin runsight_relay

FROM gcr.io/distroless/cc-debian12
COPY --from=build /src/target/release/runsight_relay /runsight_relay
CMD ["/runsight_relay"]
