#!/bin/sh
# Type-checks the client with the 1.21.1 feature on a machine without the audio and HID system
# libraries (a build container): pkg-config stubs for them and a C compiler that skips hidapi's
# one C file are enough for `cargo check`, which links nothing. Not for a real build.
set -e
STUB=$(mktemp -d)
for n in alsa:1.2.9 libudev:255 wayland-client:1.22.0 xkbcommon:1.5.0; do
  printf 'prefix=/usr\nName: %s\nDescription: stub\nVersion: %s\nLibs: -l%s\nCflags:\n' "${n%%:*}" "${n##*:}" "${n%%:*}" > "$STUB/${n%%:*}.pc"
done
printf 'int hidapi_stub;\n' > "$STUB/empty.c"
cat > "$STUB/cc" <<SH
#!/bin/sh
args=""
for a in "\$@"; do
  case "\$a" in *linux/hid.c) a="$STUB/empty.c";; esac
  args="\$args \"\$a\""
done
eval exec gcc \$args
SH
chmod +x "$STUB/cc"
CC="$STUB/cc" PKG_CONFIG_PATH="$STUB" cargo check -p horizon-client --features java-mods-121 "$@"
