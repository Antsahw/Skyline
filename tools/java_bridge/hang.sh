#!/bin/bash
# Run while the game is stuck: where the game and each Java runtime (child JVM) are waiting.
#   tools/java_bridge/hang.sh  ->  hang-report.txt
OUT=${1:-hang-report.txt}; : > "$OUT"
for pid in $(pgrep -f 'horizon-client|horizon-game'); do
  echo "=== game process $pid ===" >> "$OUT"
  if command -v gdb >/dev/null; then gdb -p "$pid" -batch -ex "thread apply all bt 25" 2>/dev/null >> "$OUT"
  elif command -v eu-stack >/dev/null; then eu-stack -p "$pid" >> "$OUT" 2>&1
  else echo "no gdb/eu-stack: install gdb" >> "$OUT"; fi
done
for pid in $(pgrep java); do
  echo "=== java $pid: $(tr '\0' ' ' < /proc/$pid/cmdline | cut -c1-200) ===" >> "$OUT"
  JS=$(dirname "$(readlink -f "$(command -v java)")")/jstack
  { [ -x "$JS" ] && "$JS" "$pid" || kill -3 "$pid"; } >> "$OUT" 2>&1
done
echo "wrote $OUT ($(wc -l < "$OUT") lines)"
