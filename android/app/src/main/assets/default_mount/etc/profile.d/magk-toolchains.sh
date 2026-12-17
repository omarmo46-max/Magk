# Pre-built toolchains installed with `magk-toolchain` live in /opt/magk/bin.
case ":$PATH:" in
  *:/opt/magk/bin:*) ;;
  *) [ -d /opt/magk/bin ] && PATH="$PATH:/opt/magk/bin" ;;
esac
if [ -d /opt/magk/rust/cargo ]; then
  export RUSTUP_HOME=/opt/magk/rust/rustup CARGO_HOME=/opt/magk/rust/cargo
fi
export PATH
