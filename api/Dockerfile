FROM rust:1.99-slim AS build
# Keeps the build to two CPU cores so other software on the same server stays responsive.
ENV CARGO_BUILD_JOBS=2
WORKDIR /src
COPY Cargo.toml Cargo.lock ./
COPY src ./src
RUN cargo build --release --locked

FROM debian:trixie-slim
COPY --from=build /src/target/release/api /usr/local/bin/api
ENV BIND_ADDR=0.0.0.0:3000 HLS_ROOT=/hls
CMD ["api"]
